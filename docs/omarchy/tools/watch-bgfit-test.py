#!/usr/bin/env python3
"""Check the watcher's background fit rule without a compositor.

The rule exists so a live size change cannot leave a stale desktop behind. It has
to allow a wallpaper layer that is *larger* than the monitor (it crops) and refuse
one that is smaller (stale, and that is what the shell-restart remedy is for).

The keyboard made this matter: the soft keyboard shrinks the X root, the
background layer keeps the session size, and an exact-size test turned every
keyboard toggle into a shell restart.

usage: watch-bgfit-test.py [--watch PATH]
exit: 0 all cases pass, 1 a case failed
"""
import argparse
import importlib.util
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_WATCH = os.path.abspath(
    os.path.join(HERE, "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "omarchy-watch.py"))


def load(path):
    spec = importlib.util.spec_from_file_location("omarchy_watch", path)
    if spec is None or spec.loader is None:
        raise SystemExit(f"cannot load {path}")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def monitor(w, h):
    return {
        "name": "eDP-1",
        "width": w,
        "height": h,
        "scale": 2.0,
        "refreshRate": 60.0,
        "disabled": False,
        "activeWorkspace": {"name": "1"},
    }


def layer_tree(bg_w, bg_h, bar_w):
    return {"eDP-1": {"levels": {"0": [
        {"namespace": "omarchy-background", "w": bg_w, "h": bg_h},
        {"namespace": "omarchy-bar", "w": bar_w, "h": 44},
    ]}}}


CASES = [
    ("keyboard up: root shrunk, background still the session size",
     (3200, 1246), (3200, 1246), (1600, 1068), True),
    ("steady: background exactly the logical size", (3200, 2136), (3200, 2136), (1600, 1068), True),
    ("stale: background smaller than the monitor", (3200, 2136), (3200, 2136), (800, 500), False),
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--watch", default=DEFAULT_WATCH)
    args = ap.parse_args()

    watch = load(args.watch)
    # evaluate() consults the Hyprland instance dir before it looks at the snapshot it was handed,
    # so without this the harness only passes on a machine already running Hyprland — it failed on a
    # headless CI runner with bg_ok=None. This harness is about the fit rule, not about finding a
    # compositor, so the lookup is stubbed; `hypr()` is never reached because hypr_data is passed in.
    setattr(watch, "signature", lambda: "stub-instance")
    failed = 0
    for label, root, mon, bg, want in CASES:
        st = watch.evaluate(root, ([monitor(*mon)], layer_tree(bg[0], bg[1], 1600)))
        got = st.get("bg_ok")
        ok = got == want
        failed += 0 if ok else 1
        print(f"{'PASS' if ok else 'FAIL'}  bg_ok={got} want={want}  {label}")
    print("VERDICT:", "PASS" if not failed else f"FAIL ({failed}/{len(CASES)})")
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main())
