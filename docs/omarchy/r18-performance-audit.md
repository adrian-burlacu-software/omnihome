# R18 performance audit: where the time and the jank are

Read-only measurement of the live session: build **0.0.26-alpha** (`versionCode 26`), repo `HEAD e69bb26`.
The installed guest's `/etc/phoshdroid` matches HEAD byte-for-byte for `session-child.sh`,
`omarchy-watch.py`, `omarchy-plugin-index.sh`, `omdroid-ui.sh`, `fit-x11.py`, `complete/session-start.sh`
and `complete/setup-cache.py`; `start.sh` differs only by the `omdroid-backgrounds.sh` line added after the
0.0.26 tag. No install, push, setting or restart: every number is a read of the running guest. Session: monitor
`3200x2136 @ 120 Hz`, scale 2, XRGB8888, `vfr false`; 4 layer surfaces (background 1600x1068, bar 1600x26, dock
1600x207, notifications 399x1068); 0 clients; `probe.sh` **VERDICT: PASS** (X root == cage window == monitor).

## 1. Where the time goes

Cold start, session that began 18:12 — app process start → ready marker **21.9 s**:

| Stage | ms | How measured |
|---|---|---|
| app process start → proot exec | **2750** | `/proc/<pid>/stat` field 22 deltas (100 Hz) |
| start.sh env, chmods, links | 64 | `PS4=EPOCHREALTIME` + `set -x` trace |
| `omdroid-ui.sh` | **1238** | trace |
| `omdroid-repair-links.sh` | 30 | trace |
| `omarchy-plugin-index.sh` | 82 | trace |
| `mem` hook | 86 | trace |
| `share` hook | 28 | trace |
| `complete` hook (`setup-cache.py` cache **miss** → full `setup.sh`) | **4361** | trace |
| `audio` hook | 49 | trace |
| cage start → `fit-x11.py --wait` → Hyprland exec | 510 | `/proc` starttime deltas |
| Hyprland → monitor answering IPC | ~460 | `omarchy-watch.log` |
| → background layer first fits | 8120 | watch log (`background=… bar=none`) |
| → bar layer fits → **ready marker written** | 12660 | watch log; marker file time |
| **total, app process start → marker** | **21 900** | sum of the above |

12 s and 22 s are the same build: 22 s is the shape measured here (a boot that paid the `complete` hook and a
cold Quickshell); 12 s would need a cache hit there and a warm QML cache. Items 1-2 are 5.6 s of it.

| Other cost | Value | How measured |
|---|---|---|
| one guest exec: `/bin/true` / `hyprctl -j` / `python3 -c pass` | 5 / 46 / 35 ms | `date +%s%N` around 5 runs each |
| plugin index the shell loads | 44 first-party manifests, 0 third-party | count in `omarchy-plugin-scan.txt` |
| UI-mode switch, end to end (3 switches) | **6.7 s / 9.1 s / 11.0 s** | watch log `ui mode … ->` to `ui switch: …` |
| … `omdroid-ui.sh` + plugin index / `omarchy-restart-shell` | ~1.3 s / ~7.8 s | boot trace; "layers fit 0.1 s after the restart" |
| live size change (3200→1584→3200, split view) | 116 ms out, 202 ms back | watch log 19:24:13-19:24:15 |
| marker → Android handover | ≤200 ms | `awaitReadyEvent(200)` inotify bound |

Idle CPU, app backgrounded (no visible Android surface), 20.4 s window at 1 Hz:

| Process | % of one core | | Process | % of one core |
|---|---|---|---|---|
| Hyprland | 3.98 | | `omarchy-watch.py` | 0.64 |
| proot session tracer (`libproot.so`) | 3.78 | | quickshell | 0.44 |
| app process (+ Xlorie, in-process X server) | 2.46 | | clipboard bridge | 0.44 |
| cage | 1.87 | | `fit-x11.py` | 0.15 |
| **total** | **13.8** | | steady per second | 10-18 |

A static desktop costs ~8.4 % of a core in the compositing chain (Hyprland + cage + Xlorie) and another
~3.8 % in proot's ptrace tracer for that traffic: the tracer adds ~45 % on top of the chain.

## 2. Ranked improvements

1. **Make the `complete` hook's cache hit: 4.4 s off every cold start.** `complete/setup-cache.py` hashes its
   inputs and should skip `setup.sh`; on this boot it missed and `setup.sh` ran (its log shows every part
   applying; `~/.local/state/omdroid/setup-complete.sha256` was rewritten at session start). Two inputs are
   written by the hook itself (`looknfeel.lua`, the `omarchy-menu.jsonc` block) and `omdroid-ui.sh` rewrites
   `looknfeel.lua` first, so a hash taken after `setup.sh` can differ from the next boot's. Gain **4.4 s**;
   risk **low** (ours, reversible, no display change); **needs a device round** to prove the miss recurs.
2. **Skip `omdroid-ui.sh` when nothing changed: 1.2 s off every cold start.** It re-derives the theme keys, the
   shell.json block, the plugin links and `looknfeel.lua` every session (1 238 ms here, vs 166 ms measured in
   an earlier round with a warm page cache). A state digest over its inputs (mode, pin, theme, `shell.toml`)
   and outputs, in the shape `setup-cache.py` already uses, skips the pass. Gain **~1.2 s**; risk **low**.
3. **Halve the app-side 2.75 s.** `LauncherActivity.kt:752` waits for the X socket with `Thread.sleep(500)` —
   ~250 ms of average dead time before proot starts; a 25-50 ms poll (or an inotify watch on `tmp/.X11-unix`)
   costs nothing. `GuestOverlay.sync` also SHA-256s all 8.6 MB of `etc/phoshdroid` on every cold start (lib
   1.7, backgrounds 3.8, omamobile 0.6, complete 0.2); a manifest digest per APK build turns it into one read.
   Gain **0.3-1 s**; risk **low**; needs a device round.
4. **Load fewer plugins in mobile mode: the largest win, but a real change.** Quickshell's start is 7-13 s and
   the index carries 44 first-party manifests; the mobile `shell.json` names 14 bar/panel widgets (indicators,
   clock, keyboard-layout, weather, system-update, menu, workspaces, tray, agents, bluetooth, network, audio,
   monitor, power) plus the vendored `omamobile.*` set and the core plugins (background, notifications, osd,
   lock, polkit). `omarchy-plugin-index.sh` could emit only the plugins the active UI names. Gain **several
   seconds, estimated not measured**; risk **medium** (a dropped plugin disappears from the other UI until the
   mode changes); needs a timed filtered-vs-full A/B round.
5. **Take the shell restart out of the UI-mode switch: 6-9 s per switch.** `omarchy-restart-shell` kills
   Quickshell and relaunches it (`quickshell kill` → poll `omarchy_shell_dirs` at 0.1 s → `hyprctl dispatch
   exec` → poll `omarchy-shell shell ping` at 0.1 s, each ping a fork under proot), so the switch pays a full
   shell start, and Quickshell has no in-place config reload. The true fix is a shell that reads the mode as
   live state (both UIs loaded, one off) instead of restarting. Gain **6-9 s per switch**; risk **high**.
6. **Idle CPU: the fixed-rate frame loop is the floor.** `looknfeel.lua` sets `debug.vfr = false` on purpose
   (the nested backend lost idle-frame wakeups), so Hyprland paces frames at 120 Hz with no damage: ~4 % of a
   core, plus cage's present (~1.9 %) and Xlorie's checks (~2.5 %). The honest fix is repairing the nested
   backend's idle wakeup (aquamarine/cage), not flipping `vfr` back. Gain **up to ~4-6 % of a core**; risk
   **medium-high**. The pollers are already cheap (`fit-x11.py` is event-driven, `omarchy-watch.py` uses
   Hyprland's socket, not a fork): 1.2 % together, not worth touching.

## 3. What would make it feel native first

- **First: the start path, items 1-3 (~6 s of 22 s, all low risk).** Nothing changes how native this feels as
  directly as the time from tapping the icon to a drawn desktop, and all three are ours, self-contained and
  verifiable per stage from the existing `set -x` trace.
- **Second: the UI-mode switch** (6-11 s, bar and wallpaper gone in between) — what a user who treats this as a
  phone hits whenever dock, fold or keyboard changes the mode. Items 4-5 are the only route, and item 4 pays
  for itself twice (start and switch).
- **Third: idle CPU.** 14 % of a core at rest is heat and battery, not latency: it reads as "not native" only
  over minutes, so it is the last to spend a round on.

## 4. What I could not measure

- **The frame loop's real rate and damage rate.** Needs `HYPRLAND_TRACE=1` (or a screencopy diff) on a session
  started for it; today's was not.
- **Input latency end to end** (key, touch, IME resize): `adb shell input` reaches whatever Android activity is
  on top, not the guest, so it needs a scripted injection round on a free device. Known without it: a key
  crosses X (Xlorie, in-process) → cage → Hyprland, two socket hops, 8.3 ms per frame at 120 Hz, every syscall
  ptrace-traced.
- **The desktop payload install** (`DesktopUpdate`: 26 MB payload → 69 MB tree): only on the first launch after
  an install, because the image carries no `.omdroid-desktop-id`; a 64-byte read after it. Not timed.
- **Whether the `complete` hook misses on every boot**, and **the IME resize path** (the 116 ms relayout above
  is a split-view width change on the same monitor-fit + relayout path; the keyboard case was not triggered,
  the device is in use). One timed pair of boots settles the first; every other number here is from one session.

## 5. Do not bother

- **The wallpaper's size.** `Background.qml` reads the native size from the header and decodes at screen size;
  its own comment measures a large WebP at ~130 ms, once per start, not per frame.
- **The proot bind list.** `-b /dev /proc /sys <prefix>/tmp /run/user/1000` plus five fake `/proc` files bind
  nothing large; the 4.9 GB rootfs is reached through `-r`, not copied.
- **`omarchy-bar get …` per-frame polling.** Does not exist in the shell: the only calls are in the menu model,
  on menu open.
- **`omarchy-plugin-index.sh` (82 ms) and `omdroid-repair-links.sh` (30 ms).** Already cheap. The menu's 14.9 KB
  package list written at startup belongs to the shell start (item 4).
- **Layer count** (four surfaces, one per purpose) and the **25 s fallback in `LaunchReadiness`** (the marker is
  present and wins, so it is never paid here).
