#!/usr/bin/env python3
"""Host test: soft monitor relayout in omarchy-watch.py without a compositor.

Verifies the soft-relayout path added to work around Hyprland 0.56.1 skipping
CMonitorLayoutController::arrange() (zxdg_output_v1.logical_size) and
IHyprRenderer::arrangeLayersForMonitor() on nested Wayland output resizes.

Checks:
  1. layers_exact() detects oversized bg, undersized bg, bar width mismatch,
     and stale bottom-anchored dock/home-strip y positions, while leaving a
     missing shell (no bg and no bar) to the restart path.
  2. Bidirectional keyboard cycle (shrink + grow): soft relayout runs once per
     direction alternating position ("0x0" <-> "auto"), updates layers with
     zero shell restarts, and preserves bg_ok / LAYERS_GRACE invariants.
  3. Out-of-sync position recovery: if attempt 1 is a no-op (Hyprland already
     held that position), attempt 2 runs after RELAYOUT_RETRY_S with the
     opposite position and succeeds with zero shell restarts.
  4. Cap + fallback safety: if soft relayout does not fix undersized layers,
     relayout caps at RELAYOUT_CAP=2 without resetting size_since so the
     existing LAYERS_GRACE (5.0 s) restart still fires on time; if layers stay
     oversized (keyboard up), relayout caps at 2 with zero shell restarts.
  5. socket_eval() sends `/eval <lua>` over a real Unix socket and returns the
     reply with zero subprocess forks.

usage: watch-relayout-test.py [--watch PATH]
exit: 0 all checks pass, 1 any check failed
"""
import argparse
import importlib.util
import os
import shutil
import socket
import sys
import tempfile
import threading
import time

sys.dont_write_bytecode = True

HERE = os.path.dirname(os.path.realpath(__file__))
DEFAULT_WATCH = os.path.normpath(os.path.join(
    HERE, "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "omarchy-watch.py"))


def load_watch(path):
    spec = importlib.util.spec_from_file_location("omarchy_watch_relayout", path)
    if spec is None or spec.loader is None:
        raise SystemExit(f"cannot load {path}")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def monitor(w, h, scale=2.0, hz=120.0, transform=0):
    return [{
        "name": "WAYLAND-1",
        "width": w,
        "height": h,
        "scale": scale,
        "refreshRate": hz,
        "transform": transform,
        "disabled": False,
        "activeWorkspace": {"name": "1"},
    }]


def layers(bg_w, bg_h, bar_w, dock_y=None, dock_h=96, strip_y=None, strip_h=59):
    lvl0 = [{"namespace": "omarchy-background", "x": 0, "y": 0, "w": bg_w, "h": bg_h}]
    lvl1 = [{"namespace": "omarchy-bar", "x": 0, "y": 0, "w": bar_w, "h": 44}]
    if dock_y is not None:
        lvl1.append({"namespace": "omamobile-dock", "x": 0, "y": dock_y, "w": bar_w, "h": dock_h})
    if strip_y is not None:
        lvl1.append({"namespace": "omamobile-home-strip", "x": 0, "y": strip_y, "w": bar_w, "h": strip_h})
    return {"WAYLAND-1": {"levels": {"0": lvl0, "1": lvl1}}}


class Stop(Exception):
    pass


class Clock:
    def __init__(self, start, end):
        self.t = start
        self.end = end

    def monotonic(self):
        return self.t

    def time(self):
        return self.t

    def localtime(self, secs=None):
        return time.gmtime(self.t if secs is None else secs)

    def strftime(self, fmt, tm=None):
        return time.strftime(fmt, self.localtime() if tm is None else tm)

    def sleep(self, seconds):
        self.t = round(self.t + seconds, 6)
        if self.t >= self.end:
            raise Stop()


def run_sim(watch_path, duration, state_fn, eval_hook=None, start=1000.0):
    tmp = tempfile.mkdtemp(prefix="watch-relayout.")
    try:
        os.makedirs(os.path.join(tmp, "hypr", "s1"), exist_ok=True)
        w = load_watch(watch_path)
        w.RUNTIME = tmp
        w.MARKER = os.path.join(tmp, "omarchy-ready")
        w.LOG_PATH = os.path.join(tmp, "watch.log")
        w.FAIL_PATH = os.path.join(tmp, "shell-restart-failed")
        w.UI_FILE = os.path.join(tmp, "ui")
        w.UI_PIN = os.path.join(tmp, "ui-pin")
        w.UI_SCALE = os.path.join(tmp, "ui-scale")
        w.EXHAUSTED[:] = []
        w.RECOVERED[:] = []
        w.ACT_TIMES[:] = []
        w.PENDING_RESTART[:] = []
        w.LAST_POS[:] = ["auto"]

        clock = Clock(start, start + duration)
        w.time = clock
        w.xroot = lambda: state_fn(clock.t)["root"]

        evals = []
        acts = []

        def fake_hypr(what, sig, timeout=2.0):
            s = state_fn(clock.t)
            if what == "monitors":
                return s["monitors"]
            if what == "layers":
                return s["layers"]
            if what == "clients":
                return s.get("clients", [])
            return None

        def fake_eval(lua, sig, timeout=2.0):
            evals.append((clock.t, lua))
            if eval_hook is not None:
                return eval_hook(clock.t, lua)
            return "ok"

        def fake_act():
            acts.append(clock.t)
            return "omarchy-restart-shell rc=0"

        w.hypr = fake_hypr
        w.socket_eval = fake_eval
        w.act = fake_act
        w.settle = lambda timeout=8.0, mode=None: 0.1
        try:
            w.main()
        except Stop:
            pass
        with open(w.LOG_PATH) as fh:
            log_text = fh.read()
        return {"evals": evals, "acts": acts, "log": log_text}
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def check_layers_exact(watch_path):
    w = load_watch(watch_path)
    cases = [
        ("exact fit with dock", (540, 1260), 540, 1164, None, 540, 1260, True),
        ("kb up: oversized bg + stale dock", (540, 1260), 540, 1164, None, 540, 681, False),
        ("kb up: exact bg + exact dock", (540, 681), 540, 585, None, 540, 681, True),
        ("kb up: exact bg but stale dock y", (540, 681), 540, 1164, None, 540, 681, False),
        ("kb down: undersized bg", (540, 681), 540, 585, None, 540, 1260, False),
        ("app open: stale home-strip y", (540, 681), 540, None, 1201, 540, 681, False),
        ("app open: exact home-strip y", (540, 681), 540, None, 622, 540, 681, True),
        ("bar width mismatch", (540, 681), 1260, 585, None, 540, 681, False),
    ]
    ok = True
    for label, bg_sz, bar_w, dock_y, strip_y, lw, lh, want in cases:
        ly = layers(bg_sz[0], bg_sz[1], bar_w, dock_y=dock_y, strip_y=strip_y)
        surf = {it["namespace"]: it for items in ly["WAYLAND-1"]["levels"].values() for it in items}
        got = w.layers_exact(surf["omarchy-background"], surf["omarchy-bar"], surf, lw, lh)
        if got != want:
            print(f"FAIL  1. layers_exact({label}): got={got} want={want}")
            ok = False
    if not w.layers_exact(None, None, {}, 540, 681):
        print("FAIL  1. layers_exact(missing shell): want True")
        ok = False
    if ok:
        print(f"PASS  1. layers_exact() ({len(cases) + 1} cases)")
    return ok


def check_bidirectional_cycle(watch_path):
    start = 1000.0
    layer_h = [1260]
    dock_y = [1164]

    def state_fn(t):
        if t < start + 3.0 or t >= start + 7.0:
            sz = (1080, 2520)
        else:
            sz = (1080, 1362)
        return {
            "root": sz,
            "monitors": monitor(*sz),
            "layers": layers(540, layer_h[0], 540, dock_y=dock_y[0]),
        }

    def eval_hook(t, lua):
        if "1080x1362@" in lua:
            layer_h[0] = 681
            dock_y[0] = 585
        elif "1080x2520@" in lua:
            layer_h[0] = 1260
            dock_y[0] = 1164
        return "ok"

    sim = run_sim(watch_path, 12.0, state_fn, eval_hook=eval_hook, start=start)
    ok = (
        len(sim["evals"]) == 2
        and 'position = "0x0"' in sim["evals"][0][1]
        and '1080x1362@120.000' in sim["evals"][0][1]
        and 'position = "auto"' in sim["evals"][1][1]
        and '1080x2520@120.000' in sim["evals"][1][1]
        and len(sim["acts"]) == 0
        and "layers fit 1080x1362 after relayout" in sim["log"]
        and "layers fit 1080x2520 after relayout" in sim["log"]
    )
    print(f"{'PASS' if ok else 'FAIL'}  2. bidirectional keyboard cycle: "
          f"evals={len(sim['evals'])} acts={len(sim['acts'])}")
    return ok


def check_out_of_sync_retry(watch_path):
    start = 1000.0
    layer_h = [1260]
    dock_y = [1164]
    # Simulate Hyprland already holding position="0x0", so only "auto" mismatches.
    hypr_pos = ["0x0"]

    def state_fn(t):
        sz = (1080, 1362) if t >= start + 3.0 else (1080, 2520)
        return {
            "root": sz,
            "monitors": monitor(*sz),
            "layers": layers(540, layer_h[0], 540, dock_y=dock_y[0]),
        }

    def eval_hook(t, lua):
        pos = "0x0" if 'position = "0x0"' in lua else "auto"
        if pos != hypr_pos[0]:
            hypr_pos[0] = pos
            layer_h[0] = 681
            dock_y[0] = 585
        return "ok"

    sim = run_sim(watch_path, 8.0, state_fn, eval_hook=eval_hook, start=start)
    dt = (sim["evals"][1][0] - sim["evals"][0][0]) if len(sim["evals"]) >= 2 else -1.0
    ok = (
        len(sim["evals"]) == 2
        and 'position = "0x0"' in sim["evals"][0][1]
        and 'position = "auto"' in sim["evals"][1][1]
        and 0.24 <= dt <= 0.35
        and len(sim["acts"]) == 0
        and layer_h[0] == 681
    )
    print(f"{'PASS' if ok else 'FAIL'}  3. out-of-sync position retry: "
          f"evals={len(sim['evals'])} retry_dt={dt:.2f}s acts={len(sim['acts'])}")
    return ok


def check_cap_and_grace(watch_path):
    start = 1000.0
    # 4a: undersized layers that ignore relayout -> 2 relayouts, then act() at +5.0s.
    def state_stuck_small(t):
        if t < start + 3.0:
            return {"root": (1080, 1362), "monitors": monitor(1080, 1362),
                    "layers": layers(540, 681, 540, dock_y=585)}
        return {"root": (1080, 2520), "monitors": monitor(1080, 2520),
                "layers": layers(540, 681, 540, dock_y=585)}

    sim_small = run_sim(watch_path, 10.0, state_stuck_small, start=start)
    act_delay = (sim_small["acts"][0] - (start + 3.0)) if sim_small["acts"] else -1.0
    ok_small = len(sim_small["evals"]) == 2 and 5.0 <= act_delay <= 5.5

    # 4b: oversized layers that ignore relayout -> 2 relayouts, ZERO restarts.
    def state_stuck_big(t):
        if t < start + 3.0:
            return {"root": (1080, 2520), "monitors": monitor(1080, 2520),
                    "layers": layers(540, 1260, 540, dock_y=1164)}
        return {"root": (1080, 1362), "monitors": monitor(1080, 1362),
                "layers": layers(540, 1260, 540, dock_y=1164)}

    sim_big = run_sim(watch_path, 12.0, state_stuck_big, start=start)
    ok_big = len(sim_big["evals"]) == 2 and len(sim_big["acts"]) == 0

    ok = ok_small and ok_big
    print(f"{'PASS' if ok else 'FAIL'}  4. cap + LAYERS_GRACE fallback: "
          f"small_evals={len(sim_small['evals'])} small_act=+{act_delay:.2f}s "
          f"big_evals={len(sim_big['evals'])} big_acts={len(sim_big['acts'])}")
    return ok


def check_socket_eval(watch_path):
    tmp = tempfile.mkdtemp(prefix="watch-sockeval.")
    try:
        sock_dir = os.path.join(tmp, "hypr", "s1")
        os.makedirs(sock_dir, exist_ok=True)
        sock_path = os.path.join(sock_dir, ".socket.sock")
        seen = []

        srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        srv.bind(sock_path)
        srv.listen(1)

        def serve():
            conn, _ = srv.accept()
            with conn:
                seen.append(conn.recv(4096).decode())
                conn.sendall(b"ok")
            srv.close()

        th = threading.Thread(target=serve, daemon=True)
        th.start()

        w = load_watch(watch_path)
        w.RUNTIME = tmp
        w.LEGACY = False
        reply = w.socket_eval('hl.monitor({ output = "", position = "0x0" })', "s1")
        th.join(timeout=2.0)

        missing = w.socket_eval('hl.monitor({})', "no-such-sig")
        ok = (
            reply == "ok"
            and seen == ['/eval hl.monitor({ output = "", position = "0x0" })']
            and missing is None
        )
        print(f"{'PASS' if ok else 'FAIL'}  5. socket_eval() Unix socket round-trip: "
              f"reply={reply!r} missing={missing!r}")
        return ok
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--watch", default=DEFAULT_WATCH)
    args = ap.parse_args()

    checks = [
        check_layers_exact(args.watch),
        check_bidirectional_cycle(args.watch),
        check_out_of_sync_retry(args.watch),
        check_cap_and_grace(args.watch),
        check_socket_eval(args.watch),
    ]
    passed = sum(1 for c in checks if c)
    print(f"VERDICT: {'PASS' if passed == len(checks) else 'FAIL'} ({passed}/{len(checks)} checks)")
    return 0 if passed == len(checks) else 1


if __name__ == "__main__":
    sys.exit(main())
