#!/usr/bin/env python3
"""Keep the nested compositor's X11 window the size of the X root.

Termux:X11 (Xlorie) has no window manager, so nothing sizes top-level windows.
wlroots' x11 backend (cage) opens a fixed 1024x768 window and takes any later
ConfigureNotify as the new output mode, so one XMoveResizeWindow per window is
all it takes to make the compositor fill the screen.

Parity: the X root may be odd (the host does not round anything), so cage's
window is the root size with each dimension rounded DOWN to even. At scale 2
the logical size is then integral and the spare pixel row stays black.

usage: fit-x11.py [--wait [max-seconds]] [display] [poll-seconds]
  --wait   one-shot for session start: resize, confirm the geometry, exit 0.
           Gives up after max-seconds (default 10) with exit 1 and one line.
  default  follow the root for ever (the poller start.sh starts).
"""
import ctypes
import os
import select
import sys
import time

VERBOSE = bool(os.environ.get("FIT_X11_VERBOSE"))
FIT_OUT = os.environ.get("FIT_X11_OUT", "/tmp/omarchy-fit")
XEVENTS = os.environ.get("FIT_X11_XEVENTS", "1") != "0"

STRUCTURE_NOTIFY_MASK = 1 << 17       # ConfigureNotify on the root window itself
SUBSTRUCTURE_NOTIFY_MASK = 1 << 19    # Create/Configure/MapNotify for the root's children
# Omnihome: the shortest time between two fits while events keep arriving (see main).
MIN_FIT_GAP = 0.1
RR_SCREEN_CHANGE_NOTIFY_MASK = 1 << 0  # RandR RRScreenChangeNotify on root

x11 = ctypes.CDLL("libX11.so.6")
Window = ctypes.c_ulong
x11.XOpenDisplay.restype = ctypes.c_void_p
x11.XOpenDisplay.argtypes = [ctypes.c_char_p]
x11.XDefaultRootWindow.restype = Window
x11.XDefaultRootWindow.argtypes = [ctypes.c_void_p]
x11.XQueryTree.argtypes = [
    ctypes.c_void_p, Window,
    ctypes.POINTER(Window), ctypes.POINTER(Window),
    ctypes.POINTER(ctypes.POINTER(Window)), ctypes.POINTER(ctypes.c_uint),
]
x11.XGetGeometry.argtypes = [
    ctypes.c_void_p, Window, ctypes.POINTER(Window),
    ctypes.POINTER(ctypes.c_int), ctypes.POINTER(ctypes.c_int),
    ctypes.POINTER(ctypes.c_uint), ctypes.POINTER(ctypes.c_uint),
    ctypes.POINTER(ctypes.c_uint), ctypes.POINTER(ctypes.c_uint),
]
x11.XMoveResizeWindow.argtypes = [
    ctypes.c_void_p, Window, ctypes.c_int, ctypes.c_int, ctypes.c_uint, ctypes.c_uint,
]
x11.XFetchName.argtypes = [ctypes.c_void_p, Window, ctypes.POINTER(ctypes.c_char_p)]
x11.XFree.argtypes = [ctypes.c_void_p]
x11.XSync.argtypes = [ctypes.c_void_p, ctypes.c_int]
x11.XConnectionNumber.argtypes = [ctypes.c_void_p]
x11.XConnectionNumber.restype = ctypes.c_int
x11.XSelectInput.argtypes = [ctypes.c_void_p, Window, ctypes.c_long]
x11.XSelectInput.restype = ctypes.c_int
x11.XPending.argtypes = [ctypes.c_void_p]
x11.XPending.restype = ctypes.c_int
x11.XNextEvent.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
x11.XNextEvent.restype = ctypes.c_int
x11.XFlush.argtypes = [ctypes.c_void_p]
x11.XFlush.restype = ctypes.c_int
x11.XSetErrorHandler.restype = ctypes.c_void_p

# A window can vanish between XQueryTree and the resize; that is not fatal.
_HANDLER = ctypes.CFUNCTYPE(ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p)(lambda d, e: 0)
x11.XSetErrorHandler(_HANDLER)

_XRANDR = None
try:
    _XRANDR = ctypes.CDLL("libXrandr.so.2")
    _XRANDR.XRRQueryExtension.argtypes = [
        ctypes.c_void_p, ctypes.POINTER(ctypes.c_int), ctypes.POINTER(ctypes.c_int),
    ]
    _XRANDR.XRRQueryExtension.restype = ctypes.c_int
    _XRANDR.XRRSelectInput.argtypes = [ctypes.c_void_p, Window, ctypes.c_int]
    _XRANDR.XRRSelectInput.restype = None
except OSError:
    _XRANDR = None


def parse_args(argv):
    args = list(argv)
    wait = None
    if args and args[0] == "--wait":
        wait = 10.0
        args = args[1:]
        if args and args[0].replace(".", "", 1).isdigit():
            wait = float(args[0])
            args = args[1:]
    display = args[0] if len(args) > 0 else os.environ.get("DISPLAY", ":0")
    poll = float(args[1]) if len(args) > 1 else 1.0
    return wait, display, poll


def subscribe_root_events(dpy):
    """Ask X for resize events so select() wakes at once.

    Returns the X11 socket fd on success, or None to stay on plain polling.
    Omnihome: SubstructureNotifyMask too, so a new or resized cage window wakes this as the
    root does, and the poll is only a safety net (it was a 250 ms poll; issue #10). Our own
    XMoveResizeWindow on cage's window wakes it once more, to find the window fits and go
    back to sleep; MIN_FIT_GAP bounds a window that keeps changing.
    """
    if not XEVENTS:
        return None
    try:
        fd = x11.XConnectionNumber(dpy)
        if fd < 0:
            return None
        root = x11.XDefaultRootWindow(dpy)
        x11.XSelectInput(dpy, root, STRUCTURE_NOTIFY_MASK | SUBSTRUCTURE_NOTIFY_MASK)
        if _XRANDR is not None:
            ev_base = ctypes.c_int()
            err_base = ctypes.c_int()
            if _XRANDR.XRRQueryExtension(dpy, ctypes.byref(ev_base), ctypes.byref(err_base)):
                _XRANDR.XRRSelectInput(dpy, root, RR_SCREEN_CHANGE_NOTIFY_MASK)
        x11.XFlush(dpy)
        return fd
    except (OSError, AttributeError):
        return None


def drain_events(dpy, limit=256):
    """Consume all queued X11 events without blocking. Returns count drained."""
    ev = (ctypes.c_long * 24)()
    count = 0
    while count < limit and x11.XPending(dpy) > 0:
        x11.XNextEvent(dpy, ctypes.byref(ev))
        count += 1
    return count


def wait_next(dpy, fd, timeout):
    """Wait up to `timeout` seconds, waking at once on a root resize event."""
    if timeout <= 0:
        return False
    if fd is None or not XEVENTS:
        time.sleep(timeout)
        return False
    if drain_events(dpy) > 0:
        return True
    try:
        ready, _, _ = select.select([fd], [], [], timeout)
    except (OSError, ValueError):
        time.sleep(timeout)
        return False
    if not ready:
        return False
    if drain_events(dpy) > 0:
        return True
    time.sleep(min(timeout, 0.05))
    return False


def even(n):
    """A root dimension rounded DOWN to even (contract section 1)."""
    return n & ~1


def geometry(dpy, win):
    root, x, y = Window(), ctypes.c_int(), ctypes.c_int()
    w, h, bw, depth = (ctypes.c_uint() for _ in range(4))
    ok = x11.XGetGeometry(dpy, win, ctypes.byref(root), ctypes.byref(x), ctypes.byref(y),
                          ctypes.byref(w), ctypes.byref(h), ctypes.byref(bw), ctypes.byref(depth))
    return (x.value, y.value, w.value, h.value) if ok else None


def name(dpy, win):
    p = ctypes.c_char_p()
    if x11.XFetchName(dpy, win, ctypes.byref(p)) and p.value:
        s = p.value.decode("utf-8", "replace")
        x11.XFree(p)
        return s
    return ""


def target(dpy):
    """The size cage's window must have: the X root, each side rounded down to even."""
    rg = geometry(dpy, x11.XDefaultRootWindow(dpy))
    if not rg:
        return None
    return even(rg[2]), even(rg[3])


def windows(dpy):
    """(window, geometry, name) for every child of the root big enough to be a surface."""
    root = x11.XDefaultRootWindow(dpy)
    r, parent = Window(), Window()
    kids = ctypes.POINTER(Window)()
    n = ctypes.c_uint()
    out = []
    if not x11.XQueryTree(dpy, root, ctypes.byref(r), ctypes.byref(parent),
                          ctypes.byref(kids), ctypes.byref(n)):
        return out
    for i in range(n.value):
        win = kids[i]
        g = geometry(dpy, win)
        # Only surfaces: 1x1 helper windows are left alone.
        if not g or g[2] < 64 or g[3] < 64:
            continue
        out.append((win, g, name(dpy, win)))
    if kids:
        x11.XFree(kids)
    return out


def fit_once(dpy):
    """Resize every surface that is not already exactly the target. Returns count moved."""
    t = target(dpy)
    if not t:
        return 0
    tw, th = t
    moved = 0
    for win, g, nm in windows(dpy):
        gx, gy, gw, gh = g
        if VERBOSE:
            print(f"win 0x{win:x} {gx},{gy} {gw}x{gh} name={nm!r}", flush=True)
        if (gx, gy, gw, gh) != (0, 0, tw, th):
            x11.XMoveResizeWindow(dpy, win, 0, 0, tw, th)
            moved += 1
            print(f"fit-x11: 0x{win:x} {gw}x{gh}@{gx},{gy} -> {tw}x{th}@0,0", flush=True)
    x11.XSync(dpy, 0)
    return moved


def fits(dpy, tw, th):
    """True when a surface exists and every surface is exactly tw x th at 0,0."""
    wins = windows(dpy)
    if not wins:
        return False
    return all(g == (0, 0, tw, th) for _, g, _ in wins)


def open_display(display, tries=300, delay=0.2):
    for _ in range(tries):
        dpy = x11.XOpenDisplay(display.encode())
        if dpy:
            return dpy
        time.sleep(delay)
    print(f"fit-x11: cannot open {display}", file=sys.stderr, flush=True)
    return None


def write_fit_out(tw, th):
    """Atomically publish the confirmed `<w> <h>` geometry to FIT_OUT."""
    tmp = f"{FIT_OUT}.tmp.{os.getpid()}"
    try:
        with open(tmp, "w") as fh:
            fh.write(f"{tw} {th}\n")
        os.replace(tmp, FIT_OUT)
    except OSError as e:
        print(f"fit-x11: cannot write {FIT_OUT}: {e}", flush=True)
        try:
            os.unlink(tmp)
        except OSError:
            pass


def wait_mode(dpy, wait):
    """One-shot: resize and confirm. Exit 0 on confirmed geometry, 1 on the cap.

    On success the confirmed size is written to FIT_OUT (`<w> <h>`), so the
    session can hand Hyprland the size cage really has instead of the host's
    prediction (which is only a hint and may be odd).
    """
    start = time.monotonic()
    announced = None
    while True:
        t = target(dpy)
        if t:
            fit_once(dpy)
            if fits(dpy, *t):
                write_fit_out(t[0], t[1])
                print(f"fit-x11: confirmed {t[0]}x{t[1]} after "
                      f"{time.monotonic() - start:.2f}s", flush=True)
                return 0
            if announced != t:
                print(f"fit-x11: waiting for a surface at {t[0]}x{t[1]}", flush=True)
                announced = t
        if time.monotonic() - start >= wait:
            print(f"fit-x11: not confirmed after {wait:.0f}s; starting Hyprland anyway",
                  flush=True)
            return 1
        time.sleep(0.05)


def main(argv=None):
    wait, display, poll = parse_args(sys.argv[1:] if argv is None else argv)
    dpy = open_display(display, tries=40 if wait is not None else 300,
                       delay=0.05 if wait is not None else 0.2)
    if not dpy:
        return 1
    if wait is not None:
        return wait_mode(dpy, wait)
    fd = subscribe_root_events(dpy)
    last_published = None
    while True:
        t = target(dpy)
        moved = fit_once(dpy)
        fitted = bool(t and fits(dpy, *t))
        if fitted and (last_published != t or not os.path.exists(FIT_OUT)):
            write_fit_out(t[0], t[1])
            last_published = t
        # Poll quickly until cage's initial window maps and fits, then rest on
        # root X11 events (StructureNotify/XRandR) with a 5 s safety heartbeat.
        if not fitted or moved:
            delay = min(poll, 0.05)
        elif fd is not None and XEVENTS:
            delay = max(poll, 5.0)
        else:
            delay = poll
        # Omnihome: after an X event, at least MIN_FIT_GAP before the next fit, so a window that
        # keeps changing cannot spin this loop.
        last_fit = time.monotonic()
        if wait_next(dpy, fd, delay):
            gap = MIN_FIT_GAP - (time.monotonic() - last_fit)
            if gap > 0:
                time.sleep(gap)


if __name__ == "__main__":
    sys.exit(main())
