#!/usr/bin/env python3
"""omnihome_events and omarchy-watch's event wake-ups (issue #10): real inotify, a fake
Hyprland event socket, no X display.

  1. Inotify sees a file renamed into a watched directory, and one created later in a
     directory that did not exist when the watch was first asked for.
  2. HyprEvents reports only the relevant events, and a closed socket as "closed".
  3. omarchy-watch.wait_for_tick wakes at once on a relevant Hyprland event and on a watched
     file, sets FORCE_QUERY, and sleeps through irrelevant events and unwatched files.
  4. poll_interval waits IDLE_POLL only when settled and every source is live; otherwise POLL.
  5. layers_exact accepts the mobile bottom layers inside the space kept for Android's bars.
  6. bottom_state does not call a missing dock a fault while a window is on screen.
"""
import importlib.util
import os
import socket
import sys
import tempfile
import threading
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
PHOSHDROID = os.path.join(ROOT, "rootfs", "overlay", "etc", "phoshdroid")
sys.path.insert(0, PHOSHDROID)
import omnihome_events  # noqa: E402

FAILS = []


def check(ok, what):
    print(("PASS  " if ok else "FAIL  ") + what)
    if not ok:
        FAILS.append(what)


def fake_hyprland(runtime, sig):
    path = os.path.join(runtime, "hypr", sig)
    os.makedirs(path, exist_ok=True)
    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    server.bind(os.path.join(path, ".socket2.sock"))
    server.listen(1)
    return server


def main():
    tmp = tempfile.mkdtemp(prefix="watch-events-")

    # 1. inotify
    ino = omnihome_events.Inotify.create()
    check(ino is not None, "1a. inotify is available")
    watched = os.path.join(tmp, "conf")
    later = os.path.join(tmp, "later")
    os.makedirs(watched)
    check(ino.watch(watched) and not ino.watch(later), "1b. a missing directory is not watched yet")
    with open(os.path.join(watched, ".ui.tmp"), "w") as f:
        f.write("mobile\n")
    os.replace(os.path.join(watched, ".ui.tmp"), os.path.join(watched, "ui"))
    names = {n for d, n in ino.read()}
    check("ui" in names, "1c. a file renamed into place is seen (%s)" % sorted(names))
    os.makedirs(later)
    check(ino.watch(later), "1d. the directory is watched once it exists")
    open(os.path.join(later, "x"), "w").close()
    check(("x" in {n for d, n in ino.read()}), "1e. a file created there is seen")

    # 2. Hyprland's event socket
    runtime = os.path.join(tmp, "run")
    server = fake_hyprland(runtime, "SIG1")
    hev = omnihome_events.HyprEvents(runtime)
    accepted = []
    t = threading.Thread(target=lambda: accepted.append(server.accept()[0]))
    t.start()
    check(hev.connect("SIG1"), "2a. connects to the instance's .socket2.sock")
    t.join(2)
    conn = accepted[0]
    conn.sendall(b"activewindow>>foot,~\nopenlayer>>omarchy-menu\nworkspace>>2\n")
    time.sleep(0.1)
    check(hev.read() == {"openlayer"}, "2b. only relevant events are reported")
    conn.sendall(b"monitorremov")
    time.sleep(0.05)
    first = hev.read()
    conn.sendall(b"ed>>X11-1\n")
    time.sleep(0.05)
    check(first == set() and hev.read() == {"monitorremoved"}, "2c. a line split across reads is joined")
    conn.close()
    time.sleep(0.05)
    check(hev.read() == {"closed"} and hev.sock is None, "2d. a closed socket is reported and dropped")
    server.close()

    # 3. the watcher's wait
    os.environ["XDG_RUNTIME_DIR"] = runtime
    os.environ["HOME"] = os.path.join(tmp, "home")
    os.makedirs(os.path.join(tmp, "home", ".config", "omdroid"))
    os.makedirs(os.path.join(tmp, "home", ".config", "hypr"))
    os.environ["OMARCHY_WATCH_LOG"] = os.path.join(tmp, "watch.log")
    spec = importlib.util.spec_from_file_location("omarchy_watch", os.path.join(PHOSHDROID, "omarchy-watch.py"))
    w = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(w)
    os.unlink(os.path.join(runtime, "hypr", "SIG1", ".socket2.sock"))
    server = fake_hyprland(runtime, "SIG2")
    accepted = []
    t = threading.Thread(target=lambda: accepted.append(server.accept()[0]))
    t.start()
    w._ensure_events("SIG2")
    t.join(2)
    conn = accepted[0]

    def timed(fn, delay):
        threading.Timer(0.15, fn).start()
        t0 = time.monotonic()
        woke = w.wait_for_tick(delay)
        return woke, time.monotonic() - t0

    w.FORCE_QUERY[0] = False
    woke, took = timed(lambda: conn.sendall(b"closelayer>>omamobile-dock\n"), 5)
    check(woke and took < 1 and w.FORCE_QUERY[0], "3a. a relevant Hyprland event wakes at once (%.2fs)" % took)
    w.FORCE_QUERY[0] = False
    woke, took = timed(lambda: conn.sendall(b"activewindow>>foot,~\n"), 0.6)
    check(not woke and took >= 0.5 and not w.FORCE_QUERY[0], "3b. an irrelevant event does not (%.2fs)" % took)
    scale = os.path.join(tmp, "home", ".config", "omdroid", "ui-scale")
    woke, took = timed(lambda: open(scale, "w").write("2\n"), 5)
    check(woke and took < 1 and w.FORCE_QUERY[0], "3c. a watched file wakes at once (%.2fs)" % took)
    time.sleep(0.1)
    w._INOTIFY[0].read()  # the write in 3c also closes the file: that event may come later
    w.FORCE_QUERY[0] = False
    other = os.path.join(runtime, "some-other-state")
    woke, took = timed(lambda: open(other, "w").write("0\n"), 0.6)
    check(not woke and took >= 0.5, "3d. an unwatched file in the runtime dir does not (%.2fs)" % took)

    # 4. poll_interval
    st = {"missing": None, "mon_is_root": True}
    check(w.poll_interval(100.0, 0.0, 0.0, st) == w.POLL, "4a. not settled: POLL")
    live = w.events_live
    w.events_live = lambda: False
    check(w.poll_interval(100.0, 0.0, 0.0, st, settled=True) == w.POLL,
          "4b. settled but an event source is down: POLL")
    w.events_live = lambda: True
    check(w.poll_interval(100.0, 0.0, 0.0, st, settled=True) == w.IDLE_POLL == 30.0, "4c. settled, all live: IDLE_POLL")
    check(w.poll_interval(100.0, 0.0, 105.0, st, settled=True) == w.POLL, "4d. inside the hot window: POLL")
    check(w.poll_interval(100.0, 101.0, 0.0, st, settled=True) == w.HOT_POLL, "4e. inside the fast window: HOT_POLL")
    w.events_live = live

    # 5. layers_exact with Android's bars reserved (top 45, bottom 68 logical)
    bg = {"w": 540, "h": 1170}
    res = (45, 0, 68, 0)
    dock = lambda y, h, wd=540: {"omamobile-dock": {"w": wd, "h": h, "x": 0, "y": y}}
    check(w.layers_exact(bg, None, dock(1170 - 68 - 80, 80), 540, 1170, res), "5a. a dock ending at the reserved edge fits")
    check(w.layers_exact(bg, None, dock(1170 - 80, 80), 540, 1170, res), "5b. a dock at the screen's bottom still fits")
    check(not w.layers_exact(bg, None, dock(1170 - 68 - 80, 80), 540, 1170, None),
          "5c. without a reservation, a dock above the bottom is stale")
    check(not w.layers_exact(bg, None, dock(1170 - 30 - 80, 80), 540, 1170, res), "5d. a dock at another edge is stale")
    check(not w.layers_exact(bg, None, dock(1170 - 68 - 80, 80, 500), 540, 1170, res), "5e. a narrower dock is stale")

    # 6. bottom_state: no dock and no home strip
    st6 = {"surf": {}, "workspace": "1"}
    w.shell_pids = lambda: []  # no shell to time: the launcher is not "still loading"
    foot = {"workspace": {"name": "1"}, "mapped": True, "fullscreen": 0}
    check(w.bottom_state(st6, "mobile", [foot]) == ("skip", "window on screen"), "6a. Foot open: skip, no restart")
    check(w.bottom_state(st6, "mobile", [])[0] == "missing", "6b. empty workspace: missing")
    check(w.bottom_state(st6, "mobile", [dict(foot, workspace={"name": "2"})])[0] == "missing",
          "6c. a window on another workspace: missing")
    check(w.bottom_state(st6, "mobile", [dict(foot, workspace={"name": "special:scratch"})])[0] == "missing",
          "6d. a special-workspace window: missing")
    conn.close()
    server.close()

    print("%d failed" % len(FAILS))
    return 1 if FAILS else 0


if __name__ == "__main__":
    sys.exit(main())
