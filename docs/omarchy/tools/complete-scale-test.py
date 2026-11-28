#!/usr/bin/env python3
"""Host test (F6): the guest watcher moves the monitor to the scale the host wants.

Runs on a plain Linux host: no device, no compositor. The watcher is imported as a
module, Hyprland is a small fake that answers the watcher's own queries from a state
the fake `hyprctl eval` and `omarchy-restart-shell` change, and time is simulated
(one `sleep` = one tick), so a minute of watcher life runs in milliseconds.

Scenarios (each is its own watcher run)
  dock     scale 2 at start, the host writes ui-scale 1 at t=12 (docked on a 1920x1080
           monitor), 2 at t=45 (undocked): one scale fit and ONE shell restart each way,
           the monitor ends on the wanted scale, the marker was written once
  follow0  the same events with OMDROID_SCALE_FOLLOW=0: no scale fit, no restart
           (positive control: the same harness sees the fit in `dock`)
  nofile   no ui-scale file ever: nothing happens
  junk     the file holds 1.5, then 3, then garbage: nothing happens (integers 1 and 2 only)
  reload   a config reload puts the start-time scale back (what omdroid-ui.sh edits do):
           the watcher fits it again, up to the retry cap, and logs it
  crash    the restart loses the shell (no omarchy layers, no Quickshell process): a FAILED line,
           a marker file, no retry of that call, then exactly ONE recovery restart which recovers
           it (2 restarts in total for that size)
  crash2   the recovery restart fails too: the marker is rewritten, that monitor size is exhausted,
           no third restart ever (r11 phases 11/12: a bare fresh launch revived 0 of 4, the stock
           restart 3 of 3 - the kill half is what the restart adds)
  crash3   the same failure at two different sizes: one recovery each, no more
  unfit    the restart leaves the shell's layers merely unfit: the retry cap still applies
           (positive control for `crash`: the same harness sees the retries)

usage: complete-scale-test.py [--watch PATH] [-v]       exit status 0 = every check passed
"""
import argparse
import importlib.util
import os
import re
import sys
import tempfile
import types

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.realpath(__file__))
DEFAULT_WATCH = os.path.normpath(os.path.join(
    HERE, "..", "..", "..", "rootfs", "overlay", "etc", "phoshdroid", "omarchy-watch.py"))


class Stop(Exception):
    pass


class Clock:
    def __init__(self, end, on_tick):
        self.t = 0.0
        self.end = end
        self.on_tick = on_tick

    def monotonic(self):
        return self.t

    def time(self):
        return int(self.t)

    def strftime(self, fmt):
        return "sim"

    def sleep(self, seconds):
        self.t = round(self.t + seconds, 4)
        if self.on_tick:
            self.on_tick(self.t)
        if self.t >= self.end:
            raise Stop()


class Comp:
    """The fake compositor: one monitor on the X root, layers drawn at the last shell start."""

    def __init__(self, root, scale):
        self.root = root
        self.scale = scale
        self.layer_scale = scale          # the scale the shell laid its layers out for
        self.shell_procs = 1              # Quickshell processes the watcher counts
        self.crash_first_n = 0            # this many initial restarts lose the shell
        self.crash_on_restart = False     # the restart loses the shell (S1's black screen)
        self.restart_noop = False         # the restart leaves the layers as they were
        self.fail_path = None
        self.evals = []
        self.restarts = 0
        self.stale = None                 # a config reload put the start-time size back

    def logical(self, scale):
        return (round(self.root[0] & ~1) / scale, round(self.root[1] & ~1) / scale)

    def monitors(self):
        w, h = self.stale or self.root
        return [{"name": "WL-1", "width": w & ~1, "height": h & ~1,
                 "scale": self.scale, "refreshRate": 120.0, "disabled": False}]

    def layers(self):
        if self.layer_scale is None:
            return {"WL-1": {"levels": {}}}
        w, h = self.logical(self.layer_scale)
        return {"WL-1": {"levels": {
            "0": [{"namespace": "omarchy-background", "w": w, "h": h}],
            "2": [{"namespace": "omarchy-bar", "w": w, "h": 44}]}}}


class FakeSubprocess:
    TimeoutExpired = TimeoutError

    def __init__(self, comp):
        self.comp = comp

    def run(self, cmd, **kw):
        res = types.SimpleNamespace(returncode=0, stdout="", stderr="")
        if cmd[0].endswith("pgrep"):
            n = self.comp.shell_procs
            return types.SimpleNamespace(returncode=0 if n else 1, stdout=str(n) if n else "", stderr="")
        if len(cmd) > 2 and cmd[1] == "eval":
            if "hl.monitor" in cmd[2]:
                self.comp.stale = None
            m = re.search(r"scale = ([0-9.]+)", cmd[2])
            if m:
                self.comp.scale = float(m.group(1))
                self.comp.evals.append(cmd[2])
            else:
                self.comp.evals.append(cmd[2])
        elif cmd[0].endswith("omarchy-restart-shell"):
            self.comp.restarts += 1
            if self.comp.restarts <= self.comp.crash_first_n:
                self.comp.shell_procs = 0
                self.comp.layer_scale = None
            elif not self.comp.restart_noop:
                self.comp.shell_procs = 1
                self.comp.layer_scale = self.comp.scale
        return res


def load(path, tmp, env):
    for k, v in env.items():
        os.environ[k] = v
    spec = importlib.util.spec_from_file_location("omarchy_watch_f6", path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    mod.RUNTIME = tmp
    mod.MARKER = os.path.join(tmp, "omarchy-ready")
    mod.LOG_PATH = os.path.join(tmp, "watch.log")
    mod.UI_FILE = os.path.join(tmp, "ui")
    mod.UI_PIN = os.path.join(tmp, "ui-pin")
    mod.UI_SCALE = os.path.join(tmp, "ui-scale")
    mod.MONITOR_CONFIG = os.path.join(tmp, "monitors.lua")
    # This fixture draws the desktop bar/background, not the mobile dock.
    with open(mod.UI_FILE, "w") as fh:
        fh.write("desktop\n")
    os.makedirs(os.path.join(tmp, "omarchy", "bin"), exist_ok=True)
    open(os.path.join(tmp, "omarchy", "bin", "omarchy-restart-shell"), "w").close()
    open(os.path.join(tmp, "omarchy", "bin", "omarchy-launch-shell"), "w").close()  # unused: recovery is a restart
    mod.OMARCHY = os.path.join(tmp, "omarchy")
    mod.FAIL_PATH = os.path.join(tmp, "shell-restart-failed")
    return mod


def run(path, events, end, follow=True, root=(3200, 1971), scale=2, reload_at=(), reload_stale=False,
        crash=0, noop=False, state_events=(), monitor_config=None):
    """events: [(t, text-or-None)] written to ui-scale at t (None removes the file).

    state_events: [(t, fn)] called with the fake compositor at t, for a rotation or a revived shell.
    """
    tmp = tempfile.mkdtemp(prefix="f6-")
    comp = Comp(root, scale)
    comp.crash_first_n = crash
    comp.restart_noop = noop
    env = {"OMDROID_SCALE_FOLLOW": "1" if follow else "0"}
    mod = load(path, tmp, env)
    if monitor_config is not None:
        with open(mod.MONITOR_CONFIG, "w") as fh:
            fh.write(monitor_config)
    pending = list(events)
    reloads = list(reload_at)
    start_scale = scale

    def on_tick(t):
        while pending and pending[0][0] <= t:
            _, text = pending.pop(0)
            if text is None:
                try:
                    os.unlink(mod.UI_SCALE)
                except OSError:
                    pass
            else:
                with open(mod.UI_SCALE, "w") as fh:
                    fh.write(text)
        while reloads and reloads[0] <= t:
            reloads.pop(0)
            comp.scale = start_scale        # monitors.lua re-applies the start-time scale
            if reload_stale:
                comp.stale = (3200, 1970)   # ... and the start-time size
    states = list(state_events)

    def on_tick_states(t):
        while states and states[0][0] <= t:
            states.pop(0)[1](comp)

    inner = on_tick

    def on_tick_all(t):
        inner(t)
        on_tick_states(t)

    clock = Clock(end, on_tick_all)
    mod.time = clock
    mod.xroot = lambda: comp.root
    mod.signature = lambda: "sig"
    mod.hypr = lambda what, sig, timeout=2.0: comp.monitors() if what == "monitors" else comp.layers()
    mod.subprocess = FakeSubprocess(comp)
    mod.shutil = types.SimpleNamespace(which=lambda name: "/bin/" + name)
    try:
        mod.main()
    except Stop:
        pass
    log = open(mod.LOG_PATH).read() if os.path.exists(mod.LOG_PATH) else ""
    comp.fail_path = mod.FAIL_PATH
    comp.last_mod = mod
    return comp, log, os.path.exists(mod.MARKER)


def check(name, ok, detail, results, verbose):
    results.append((name, ok))
    print("%s  %s%s" % ("PASS" if ok else "FAIL", name, ("  -- " + detail) if (verbose or not ok) else ""))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--watch", default=DEFAULT_WATCH)
    ap.add_argument("-v", action="store_true")
    args = ap.parse_args()
    res = []
    v = args.v

    # The ui-scale file is the authority, so a session starts with it equal to the env scale.
    comp, log, marker = run(args.watch, [(0.0, "2\n"), (12.0, "1\n"), (45.0, "2\n")], 80)
    scales = [re.search(r"scale = ([0-9.]+)", e).group(1) for e in comp.evals if "hl.monitor" in e]
    check("dock: marker written once the desktop is up", marker, log[:200], res, v)
    check("dock: one scale fit down and one back up", scales == ["1", "2"], "evals=%s" % scales, res, v)
    check("dock: GDK_SCALE follows in its own call",
          sum(1 for e in comp.evals if "GDK_SCALE" in e) == 2, str(comp.evals), res, v)
    check("dock: one shell restart per direction", comp.restarts == 2, "restarts=%d" % comp.restarts, res, v)
    check("dock: ends on the wanted scale, layers fit", comp.scale == 2 and comp.layer_scale == 2,
          "scale=%g layers=%g" % (comp.scale, comp.layer_scale), res, v)
    check("dock: the log names both changes", "ui-scale 2 -> 1" in log and "ui-scale 1 -> 2" in log, log[-600:], res, v)

    comp, log, _ = run(args.watch, [(0.0, "2\n"), (12.0, "1\n")], 40, follow=False)
    check("follow0: no scale fit and no restart with OMDROID_SCALE_FOLLOW=0",
          not comp.evals and comp.restarts == 0 and comp.scale == 2, "evals=%s restarts=%d" % (comp.evals, comp.restarts),
          res, v)

    comp, log, marker = run(args.watch, [], 40)
    check("nofile: nothing happens without a ui-scale file", not comp.evals and comp.restarts == 0 and marker,
          "evals=%s" % comp.evals, res, v)

    comp, log, _ = run(args.watch, [(0.0, "2\n"), (10.0, "1.5\n"), (20.0, "3\n"), (30.0, "garbage\n")], 50)
    check("junk: only the integers 1 and 2 are taken", not comp.evals and comp.restarts == 0 and comp.scale == 2,
          "evals=%s" % comp.evals, res, v)

    comp, log, _ = run(args.watch, [(0.0, "2\n"), (20.0, "1\n")], 60,
                       root=(2800, 1752), monitor_config="local omarchy_monitor_scale = 1.6\n",
                       reload_at=(30.0,), state_events=[(40.0, lambda c: setattr(c, "root", (1752, 2800)))])
    manual_scales = [float(re.search(r"scale = ([0-9.]+)", e).group(1)) for e in comp.evals if "hl.monitor" in e]
    check("panel: fractional choice survives host changes, reload and rotation",
          manual_scales and set(manual_scales) == {1.6} and comp.scale == 1.6 and comp.layer_scale == 1.6,
          "scales=%s final=%g layers=%g" % (manual_scales, comp.scale, comp.layer_scale), res, v)
    check("panel: monitor fits leave the configured GTK scale alone",
          not any("GDK_SCALE" in e for e in comp.evals), str(comp.evals), res, v)

    for config in ('local omarchy_monitor_scale = tonumber(os.getenv("OMARCHY_SCALE")) or 1\n',
                   'local omarchy_monitor_scale = 99\n',
                   'local omarchy_monitor_scale = 1.6 + unsafe()\n'):
        comp, log, _ = run(args.watch, [(0.0, "1\n")], 30, monitor_config=config)
        check("panel: dynamic or invalid declaration defers to the host: " + config.strip(),
              comp.scale == 1, "scale=%g" % comp.scale, res, v)

    comp, log, _ = run(args.watch, [(0.0, "1\n")], 60, scale=1, reload_at=(15.0,))
    # start scale 1 == wanted 1: a reload to 1 changes nothing; now wanted 2 over a start scale 1
    comp2, log2, _ = run(args.watch, [(0.0, "2\n")], 60, scale=1)
    scales2 = [re.search(r"scale = ([0-9.]+)", e).group(1) for e in comp2.evals if "hl.monitor" in e]
    check("start-time scale differs from the file: the file wins once", scales2 == ["2"] and comp2.restarts == 1,
          "evals=%s restarts=%d" % (scales2, comp2.restarts), res, v)
    comp3, log3, _ = run(args.watch, [(0.0, "2\n"), (12.0, "1\n")], 70, reload_at=(30.0, 40.0, 50.0, 60.0))
    fits3 = [e for e in comp3.evals if "hl.monitor" in e]
    check("reload: a reload that undoes the scale is fitted again, capped (retry cap 3 per size)",
          2 <= len(fits3) <= 1 + 3, "fits=%d" % len(fits3), res, v)

    # r11 device finding: after a dock the config reload put the start-time size AND scale back, and
    # the size fit re-applied the reverted scale 2; only a later scale fit reached 1.
    comp4, log4, _ = run(args.watch, [(0.0, "1\n")], 70, root=(1920, 1080), scale=2, reload_at=(30.0,), reload_stale=True)
    scales4 = [re.search(r"scale = ([0-9.]+)", e).group(1) for e in comp4.evals if "hl.monitor" in e]
    check("reload with a stale size: the size fit itself carries the wanted scale (never re-applies 2)",
          scales4 and set(scales4) == {"1"} and comp4.scale == 1, "evals=%s final=%g" % (scales4, comp4.scale), res, v)

    # r11 phases 11/12: a restart that loses the shell is never retried as-is; exactly one recovery
    # restart follows (the measured call), and its own window decides whether the size is exhausted.
    comp, log, _ = run(args.watch, [(0.0, "2\n"), (12.0, "1\n")], 45, crash=1)
    check("crash: one attempt + one recovery restart, then a clean budget",
          comp.restarts == 2, "restarts=%d" % comp.restarts, res, v)
    check("crash: the recovery is logged as such and the layers fit again",
          "recovered after one recovery restart" in log and comp.layer_scale == 1,
          " | ".join([ln for ln in log.splitlines() if "recovery" in ln][:3]), res, v)
    check("crash: the failing call was never retried as a retry (no attempt 2/3)",
          "attempt 2/3" not in log,
          " | ".join([ln for ln in log.splitlines() if "attempt" in ln][:3]), res, v)

    comp, log, _ = run(args.watch, [(0.0, "2\n"), (12.0, "1\n")], 70, crash=99)
    check("crash2: both the attempt and the recovery fail: exactly 2 restarts, no third",
          comp.restarts == 2, "restarts=%d" % comp.restarts, res, v)
    check("crash2: marker rewritten, the size left alone, no further actions",
          "did not bring the layers back" in log and "no further actions" in log
          and comp.fail_path and os.path.exists(comp.fail_path)
          and "shell restart failed" in open(comp.fail_path).read(),
          " | ".join([ln for ln in log.splitlines() if "no further actions" in ln][:2]), res, v)

    def rotate2(c):
        c.root = (2400, 1500)
        c.crash_first_n = c.restarts + 1   # the first restart of the new size loses the shell too

    comp, log, _ = run(args.watch, [(0.0, "2\n"), (12.0, "1\n")], 90, crash=99,
                       state_events=[(45.0, rotate2)])
    check("crash3: two sizes, two episodes: 2 restarts each, never a third",
          comp.restarts == 4, "restarts=%d" % comp.restarts, res, v)

    comp, log, _ = run(args.watch, [(0.0, "2\n"), (12.0, "1\n")], 80, noop=True)
    check("unfit: layers that exist but never fit still use the retry cap, 3 actions, no recovery "
          "(control for crash)", comp.restarts == 3 and "recovery" not in log and "giving up" in log
          and "shell restart FAILED" not in log,
          "restarts=%d" % comp.restarts, res, v)

    failed = [n for n, ok in res if not ok]
    print("\n%d checks, %d failed" % (len(res), len(failed)))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
