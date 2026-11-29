# Fast Refit Report (`feat/ime-fast-refit`)

Base commit: `03e56c5`  
Implementation commit: `dff7c4b`

## 1. Root cause diagnosis

Inspection of `rootfs/overlay/etc/phoshdroid/omarchy-watch.py` and `rootfs/overlay/etc/phoshdroid/fit-x11.py` at `03e56c5` found **three separate sources of 250 ms polling lag** on a keyboard-driven X root resize:

1. **`hot_until` did not shorten the watcher's sleep interval.**  
   A keyboard-driven X root change **did** reach `if root != last_root:` -> `hot_until = now + HOT_S` (`omarchy-watch.py:743-749`). However, `now < hot_until` only changed the Hyprland IPC query cadence from `HEARTBEAT` (`2.0 s`) to "every tick" (`omarchy-watch.py:759`). Both `time.sleep(POLL)` calls (`omarchy-watch.py:786` and `:941`) unconditionally slept `POLL = 0.25 s` (250 ms) even while hot and even when `mon_is_root` was `False`.
2. **Idle detection in `omarchy-watch.py` slept blindly for 250 ms.**  
   Because the main loop called `time.sleep(0.25)` instead of waiting on its already-open X11 connection, the first wakeup after an idle desktop's X root changed still incurred 0–250 ms (avg 125 ms) of pure sleep before `root != last_root` was even observed.
3. **`fit-x11.py` also slept blindly for 250 ms.**  
   `start.sh` launches `fit-x11.py "$DISPLAY" 0.25`, whose follower loop ran `fit_once(dpy); time.sleep(POLL)`. On a keyboard resize, cage's X11 window stayed at the old size for 0–250 ms (avg 125 ms) before `fit-x11.py` woke and called `XMoveResizeWindow`.

## 2. Design chosen (and why it beats the alternatives)

Combined **Approach 1 (fast hot tick) + Approach 2/3 (existing X11 socket event wakeup)**, with zero host changes and zero extra idle CPU:

1. **X11 root-only event wakeup via `select()` (both `omarchy-watch.py` and `fit-x11.py`).**  
   Both scripts already hold a persistent `libX11.so.6` display connection. On open (watcher) / follower start (`fit-x11.py`), each selects:
   - `StructureNotifyMask` (`1 << 17`) on the **root window only** (receives root `ConfigureNotify`; never `SubstructureNotifyMask`, so child-window resizes in `fit-x11.py` cannot self-trigger a loop), and
   - `RRScreenChangeNotifyMask` (`1 << 0`) via optional `libXrandr.so.2` when present and the RandR extension is advertised.
   Instead of `time.sleep(delay)`, both block in `select.select([XConnectionNumber(dpy)], [], [], delay)` and drain queued X events on wakeup (`XPending` / `XNextEvent`).
   - **Why this beats pure polling:** wakes in `< 1 ms` from an idle sleep when Xlorie resizes the root, instead of waiting up to 250 ms, while blocking in the kernel at the exact same timeout when idle (0 extra CPU).
   - **Why this beats `inotify` on a host marker:** requires no host-side changes and observes the X11 server already in the image.
   - **Strict fallback:** if no display is open, `OMDROID_WATCH_XEVENTS=0` / `FIT_X11_XEVENTS=0` is set, a test harness replaces `time` with a simulated clock, or an X server emits no root event, `select()` falls back to the exact timeout (`POLL` / `HOT_POLL`).
2. **50 ms fast-tick scheduling (`HOT_POLL = 0.05`, `FAST_S = 2.0`) in `omarchy-watch.py`.**  
   Added `poll_interval(now, fast_until, hot_until, st)`:
   - Any observed root change (`root != last_root`, `last_root is not None`, `root is not None`) sets `hot_until = now + HOT_S` (`10.0 s`) and `fast_until = now + FAST_S` (`2.0 s`). `fit_monitor()` calls also extend `fast_until` to `size_since + FAST_S`.
   - `poll_interval` returns `HOT_POLL` (`50 ms`) while `now < fast_until` **or** while `now < hot_until` and `st["mon_is_root"]` is `False`.
   - Once the size has held for `FAST_S` and `mon_is_root` is `True` — or once `HOT_S` expires even on a stuck mismatch — it drops back to `POLL` (`250 ms`), and after `HOT_S` Hyprland IPC queries drop back to `HEARTBEAT` (`2.0 s`).

### Latency comparison

| Stage | Before (`03e56c5`) | After (`dff7c4b`) |
|---|---|---|
| `fit-x11.py` wakes from idle to resize cage | 0–250 ms (avg 125 ms) | `< 1 ms` on X11 event (0–250 ms fallback) |
| `omarchy-watch.py` wakes from idle on root change | 0–250 ms (avg 125 ms) | `< 1 ms` on X11 event (0–250 ms fallback) |
| Next watcher evaluation after root change (monitor unchanged) | **250 ms** | **50 ms** (`HOT_POLL`), or `< 1 ms` on next X11 event |
| Rapid toggle overshoot past `STABLE_S` (1.5 s) | up to +250 ms (measured 1.70 s) | up to +50 ms (measured 1.50 s) |
| Idle tick rate & Hyprland IPC cadence | 250 ms / `0.50/s` | 250 ms / `0.50/s` (unchanged) |

### Safety behaviour preserved

`STABLE_S` (`1.5 s`), `LAYERS_GRACE` (`5.0 s`), `RETRY_CAP` (`3`), `may_act()` rate limit, `EXHAUSTED`, `RECOVERED`, `FAIL_PATH`, `bg_ok` larger-wallpaper crop rule, and ready-marker gating all retain their exact semantics.

## 3. Harness evidence

### 3.1 Existing harness: `docs/omarchy/tools/watch-bgfit-test.py`

Before (`03e56c5`):
```text
PASS  bg_ok=True want=True  keyboard up: root shrunk, background still the session size
PASS  bg_ok=True want=True  steady: background exactly the logical size
PASS  bg_ok=False want=False  stale: background smaller than the monitor
VERDICT: PASS
EXIT=0
```

After (`dff7c4b`):
```text
PASS  bg_ok=True want=True  keyboard up: root shrunk, background still the session size
PASS  bg_ok=True want=True  steady: background exactly the logical size
PASS  bg_ok=False want=False  stale: background smaller than the monitor
VERDICT: PASS
EXIT=0
```

### 3.2 Existing harness: `docs/omarchy/tools/watch-ipc-test.py` (untouched)

Before (`03e56c5`):
```text
PASS (i) evaluate() is identical over the socket and over hyprctl
PASS (v) with the socket removed the hyprctl fallback returns the same snapshot
...
  File ".../rootfs/overlay/etc/phoshdroid/omarchy-watch.py", line 119, in log
    fh.write(time.strftime("%H:%M:%S", time.localtime(now)) +
                                       ^^^^^^^^^^^^^^
AttributeError: 'types.SimpleNamespace' object has no attribute 'localtime'
EXIT=1
```

After (`dff7c4b`):
```text
PASS (i) evaluate() is identical over the socket and over hyprctl
PASS (v) with the socket removed the hyprctl fallback returns the same snapshot
...
  File ".../rootfs/overlay/etc/phoshdroid/omarchy-watch.py", line 129, in log
    fh.write(time.strftime("%H:%M:%S", time.localtime(now)) +
                                       ^^^^^^^^^^^^^^
AttributeError: 'types.SimpleNamespace' object has no attribute 'localtime'
EXIT=1
```

Note: both runs pass `(i)` and `(v)` and stop identically at the `localtime` call introduced in `03e56c5` because `watch-ipc-test.py`'s `SimpleNamespace` stub for `time` omits `localtime`. Per brief rules, neither `watch-ipc-test.py` nor `log()` was altered.

### 3.3 New harness: `docs/omarchy/tools/watch-fast-refit-test.py`

Negative control against baseline `03e56c5`:
```text
FAIL  1. evaluate()+poll_interval(): poll_interval not present (fixed POLL=250ms)
FAIL  2. main() keyboard root shrink (mon unchanged): first_next=250ms second_next=250ms fits=1 acts=0 settled=250ms idle_ipc=0.50/s
FAIL  3. rapid toggle inside STABLE_S: wait_ticks=4 max_sleep=250ms second_fit_after=1.70s (want 1.50..1.55s) acts=0
PASS  4. safety invariants: lag3s_acts=0 stale_act_at=+5.00s marker_gated=True stuck_fits=3 cooldown=250ms
FAIL  5. X11 select() wakeup: omarchy-watch has no wait_for_tick
VERDICT: FAIL (1/5 checks)
NEGATIVE_CONTROL_EXIT=1
```

Against `dff7c4b`:
```text
PASS  1. evaluate()+poll_interval(): steady=250ms root_change=50ms unfit_hot=50ms settled=250ms expired=250ms
PASS  2. main() keyboard root shrink (mon unchanged): first_next=50ms second_next=50ms fits=1 acts=0 settled=250ms idle_ipc=0.50/s
PASS  3. rapid toggle inside STABLE_S: wait_ticks=20 max_sleep=50ms second_fit_after=1.50s (want 1.50..1.55s) acts=0
PASS  4. safety invariants: lag3s_acts=0 stale_act_at=+5.00s marker_gated=True stuck_fits=3 cooldown=250ms
PASS  5. X11 select() wakeup: watch idle=120ms ev=20ms (woke=True); fit-x11 idle=120ms ev=20ms (woke=True)
VERDICT: PASS (5/5 checks)
FAST_REFIT_EXIT=0
```

## 4. What could not be proved without a device

1. **Live Xlorie event delivery on IME surface resize:** Host tests verify `select()` wakeup over a pipe fd, but only an on-device session proves whether Termux:X11 (Xlorie) emits root `ConfigureNotify` and/or `RRScreenChangeNotify` immediately on Android soft-keyboard resize (and whether `libXrandr.so.2` is present in the Arch ARM guest). If Xlorie emits neither, both scripts fall back seamlessly to the timeout (`50 ms` once hot, `250 ms` idle), with no hang or regression.
2. **Real millisecond end-to-end refit latency:** Measuring actual wall-clock delta between Xlorie root resize, `fit-x11.py`'s `XMoveResizeWindow`, Hyprland monitor update, and `/tmp/omarchy-watch.log` millisecond timestamps requires a live device with the IME toggling.
3. **Device idle CPU / battery impact under proot:** Simulated clock checks confirm identical idle tick (`250 ms`) and IPC (`0.50/s`) rates, but actual proot syscall overhead of `select()` vs `time.sleep()` on Android needs device confirmation (`OMDROID_WATCH_XEVENTS=0` and `FIT_X11_XEVENTS=0` allow an immediate A/B check in `session.env`).
