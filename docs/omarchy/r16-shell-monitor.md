# Shell Monitor-Resize Follow Report (Brief D)

## Summary

On live X root resizes (soft keyboard raise and dismiss), the Omarchy shell (Quickshell) stayed pinned to the previous monitor size while Hyprland's own monitor and normal app windows reflowed. The root cause is in Hyprland `v0.56.1` (`5c897c03`), not Quickshell: on a nested Wayland output resize from `cage`, Hyprland updates `wl_output` but skips both `CMonitorLayoutController::arrange()` (`zxdg_output_v1.logical_size`) and `IHyprRenderer::arrangeLayersForMonitor()` (layer positioning and `zwlr_layer_surface_v1.configure`).

Triggering Hyprland's own `COMPARISON_SOFT_MISMATCH` path in `rootfs/overlay/etc/phoshdroid/omarchy-watch.py` — re-applying the monitor's current mode, scale, and transform over `.socket.sock` while alternating `position` between `"0x0"` and `"auto"` — causes Hyprland to emit `zxdg_output_v1.logical_size` and re-arrange every layer surface in 52–132 ms with **no modeset, no swapchain rebuild, no QML patches, and zero Quickshell restarts**.

---

## 1. Does the compositor tell its clients?

**Partially — `cage` forwards the full resize, Hyprland emits `wl_output` only, and Hyprland skips both `zxdg_output_v1` and `zwlr_layer_surface_v1` re-arrangement.**

Measured with a C Wayland client (`wl_output_spy`, binding `wl_output` v4 and `zxdg_output_manager_v1` v3) connected simultaneously to `wayland-0` (`cage`) and `wayland-1` (`Hyprland`) with `omarchy-watch.py` paused (`SIGSTOP`):

```text
# cage (wayland-0) — sends BOTH wl_output AND xdg_output logical_size immediately:
08:50:18.576 [cage] wl_output#25 mode flags=0x1 1080x1362@0mHz
08:50:18.576 [cage] wl_output#25 geometry pos=(0,0) phys=0x0 subp=0 make='Unknown' model='Unknown' transform=0
08:50:18.576 [cage] xdg_output#25 logical_pos=(0,0)
08:50:18.576 [cage] xdg_output#25 logical_size=1080x1362
08:50:18.576 [cage] wl_output#25 done

# Hyprland (wayland-1) — follows cage in 26 ms, sends wl_output, NEVER sends xdg_output:
08:50:18.602 [hypr] wl_output#68 scale=2
08:50:18.602 [hypr] wl_output#68 mode flags=0x1 1080x1362@120000mHz
08:50:18.602 [hypr] wl_output#68 geometry pos=(0,0) phys=0x0 subp=1 make='' model='' transform=0
08:50:18.602 [hypr] wl_output#68 done
```

Disassembly of `/opt/omarchy-android/hyprland/bin/Hyprland` (`v0.56.1`) confirms why:

1. Aquamarine receives `xdg_toplevel.configure(1080, 1362)` from `cage` and fires `Aquamarine::IOutput::SStateEvent`.
2. Hyprland's listener (`CMonitor::onConnect::{lambda(SStateEvent)}`, `0x62a460`) calls `CMonitor::applyMonitorRule()` directly, updating `m_pixelSize`, `m_size`, and `m_activeMonitorRule` and sending `wl_output.{scale, mode, geometry, done}`.
3. It **never** calls `State::CMonitorLayoutController::arrange()` (`0x9112b0`, the sole caller of `CXDGOutputProtocol::updateAllOutputs()` -> `zxdg_output_v1.logical_size`) and **never** calls `Render::IHyprRenderer::arrangeLayersForMonitor()` (`0x8c3350`, which recalculates anchored layer coordinates such as `omamobile-dock`'s `y` and sends `zwlr_layer_surface_v1.configure`).
4. Both calls only run inside `Config::CMonitorRuleManager::ensureMonitorStatus()` (`0x3912c0`), and only for monitors whose rule differs from `m_activeMonitorRule` (`CMonitorRule::compare() != COMPARISON_FULL_MATCH`). Because `SStateEvent` had already updated `m_activeMonitorRule` to `(1080x1362, position="auto")`, `fit_monitor()`'s `hl.monitor(..., position="auto")` matched `COMPARISON_FULL_MATCH (0)` and skipped both calls.

---

## 2. Does Quickshell consume it?

**Yes — immediately and completely, with zero QML changes needed.**

Inspecting `/usr/share/omarchy/shell/` (extracted to scratch, not the repo) and vendored `rootfs/overlay/etc/phoshdroid/omamobile/` shows that every `PanelWindow` (`omarchy-background`, `omarchy-bar`, `omarchy-menu`, `omamobile-dock`, `omamobile-home-strip`, `omamobile-launcher`, `omamobile-back`, `omamobile-quicksettings`, `omamobile-switcher`) binds standard `wlr-layer-shell` anchors (`top`/`bottom`/`left`/`right`) and reactive `QScreen` (`modelData.width` / `modelData.height`) properties.

Once `ensureMonitorStatus()` runs with `COMPARISON_SOFT_MISMATCH (1)`:
- Hyprland emits `xdg_output#68 logical_size=540x681` + `wl_output#68 done` (confirmed by `wl_output_spy`) and calls `arrangeLayersForMonitor()` with **zero extra swapchain reconfigurations** (confirmed in `hyprland.log`).
- Quickshell immediately resizes and repositions every layer (`omarchy-background`, `omarchy-bar`, `omamobile-dock`, `omamobile-home-strip`, `omamobile-back`, `omamobile-launcher`, `omarchy-menu`) in both shrink and grow directions while keeping the exact same `quickshell` PID.

---

## 3. Fix chosen and why

**Fix:** `rootfs/overlay/etc/phoshdroid/omarchy-watch.py` (`relayout_layers()` + `socket_eval()` + `layers_exact()`).

Why this option over the alternatives:
- **(a) Shell-side QML hook / (b) Quickshell IPC:** Cannot fix the bug, because `wlr-layer-shell` positions (`omamobile-dock` stuck at `y=1164`) and `zxdg_output_v1.logical_size` are compositor-owned; Quickshell cannot move its own layer or receive the updated `QScreen` size until Hyprland runs `arrange()` + `arrangeLayersForMonitor()`.
- **(c) QML patch:** Unnecessary — Quickshell's QML already responds cleanly once Hyprland emits the events.
- **Hyprland C++ plugin:** Avoided because Hyprland plugins are tightly coupled to the exact compiler and Hyprland ABI hash (`docs/omarchy/ime-text-focus.md`), whereas `omarchy-watch.py` uses Hyprland's public `hl.monitor` Lua IPC over `.socket.sock` with zero ABI fragility and zero subprocess forks.
- **Why in `omarchy-watch.py`:** The watcher already wakes immediately on X root resize events, polls Hyprland monitors/layers at 50 ms during resize settle, and owns `fit_monitor()` and the `LAYERS_GRACE` safety invariants.

How it works:
- `evaluate()` adds `layers_exact` (checks exact `omarchy-background` dimensions, `omarchy-bar` width, and bottom-anchored `omamobile-dock` / `omamobile-home-strip` `y + h == lh`) and `transform`, while leaving `bg_ok` (`>=`) and `layers_ok` unchanged so oversized layers never trigger the destructive restart path.
- After `ready`, once `mon_is_root` and `scale_matches` hold, if `not layers_exact` (and at least one shell layer exists), `relayout_layers()` sends `/eval hl.monitor({ output = "", mode = "<W>x<H>@<Hz>", position = "<pos>", scale = <S>, transform = <T> })` directly over Hyprland's `.socket.sock`, alternating `position` between `"0x0"` and `"auto"` (`LAST_POS`, updated by `fit_monitor()` as well). Both values place a single monitor at `(0, 0)`, so `CMonitorRule::compare()` returns `COMPARISON_SOFT_MISMATCH (1)` (`applyMonitorRuleSoft()` + `arrange()` + `arrangeLayersForMonitor()`, no modeset).
- Bounded to `RELAYOUT_CAP = 2` attempts per monitor size (`RELAYOUT_RETRY_S = 0.25` s apart) so an out-of-sync starting position recovers on attempt 2, never loops, and never resets `size_since` — preserving the `LAYERS_GRACE = 5.0` s fallback to `omarchy-restart-shell` for genuinely broken layers. Can be toggled off with `OMDROID_WATCH_RELAYOUT=0`.

---

## 4. Device proof (before and after)

Tested on the wireless `SM-F976B` fold (inner screen), rebuilding and installing the debug APK with `GuestOverlay` syncing `/etc/phoshdroid/omarchy-watch.py` (`sha256 2751c88ea6fd54f3f949d02c4d502dddea9c7b0dec27987064d2f3191c3e4651`, verified byte-for-byte on device after cold start). Screenshots are stored in the session scratch directory (not in the repo).

### Screenshots

| State | Filename (in scratch dir) | Observed result |
|---|---|---|
| Before — KB down | `before-kb-down.png` | Full desktop (`540x1260`), "Search apps…" dock visible at bottom |
| Before — KB up | `before-kb-up.png` | "Search apps…" dock gone (pushed off-screen at `y=1164`), wallpaper cropped (`540x1260`) |
| Before — KB down again | `before-kb-down-after-toggle.png` | Dock returns only because layers never shrank |
| After — KB down | `after-kb-down.png` | Full desktop (`540x1260`), "Search apps…" dock at bottom (`y=1164`), `probe.sh` PASS |
| After — KB up | `after-kb-up.png` | Same "Search apps…" dock sits cleanly right above keyboard (`y=585`, `540x96`), wallpaper rescaled (`540x681`), `probe.sh` PASS |
| After — KB down again | `after-kb-down-after-toggle.png` | Full desktop restored (`540x1260`), dock back at `y=1164`, `probe.sh` PASS |
| After — Launcher drawer + KB up | `after-drawer-kb-up.png` | `omamobile-launcher` (`540x637` at `y=44`) with "Search apps…" input above keyboard, `probe.sh` PASS |
| After — Omarchy menu + KB up | `after-menu-kb-up.png` | `omarchy-menu` (`540x681`) centered above keyboard with dock visible behind it, `probe.sh` PASS |
| After — App (`foot`) + KB up | `after-app-kb-up.png` | `foot` (`540x578` at `y=44`) and `omamobile-home-strip` (`540x59` at `y=622`) right above keyboard, `probe.sh` PASS |

### Before logs (`probe.sh` + `/tmp/omarchy-watch.log`)

```text
# probe.sh with keyboard up (before fix):
xroot 1080x1362
cage-window 1080x1362 @0,0
monitor WAYLAND-1 1080x1362@120.00 scale 2.00 -> logical 540x681 transform 0
layer L0 omarchy-background 540x1260
layer L1 omamobile-dock 540x96
layer L1 omarchy-bar 540x44
layer L3 omamobile-back 77x1216
layer L3 omamobile-back 77x1216
VERDICT: FAIL background layer 540x1260 != logical 540x681 (stale after a resize)

# /tmp/omarchy-watch.log (before fix):
08:45:36.658 monitor 1080x2520 != X root 1080x1362 (even-rounded): monitor fit 1080x1362 scale 2 rc=0, attempt 1/3
08:45:36.715 monitor 1080x1362 scale 2, logical 540x681, X root 1080x1362, layers background=540x1260 bar=540x44
08:45:41.090 monitor 1080x1362 != X root 1080x2520 (even-rounded): monitor fit 1080x2520 scale 2 rc=0, attempt 1/3
08:45:41.143 monitor 1080x2520 scale 2, logical 540x1260, X root 1080x2520, layers background=540x1260 bar=540x44
```

### After logs (`probe.sh` + `/tmp/omarchy-watch.log`, installed APK)

```text
# probe.sh with keyboard up (after fix):
xroot 1080x1362
cage-window 1080x1362 @0,0
monitor WAYLAND-1 1080x1362@120.00 scale 2.00 -> logical 540x681 transform 0
layer L0 omarchy-background 540x681
layer L1 omamobile-dock 540x96
layer L1 omarchy-bar 540x44
layer L3 omamobile-back 77x637
layer L3 omamobile-back 77x637
clients 0
ready-marker 'ready 1795943561 1080x2520 scale=2'
VERDICT: PASS

# Layer coordinates with keyboard up (Quickshell PID 15901 unchanged throughout):
  L0 omarchy-background pos=(0,0) size=540x681 pid=15901
  L1 omamobile-dock pos=(0,585) size=540x96 pid=15901
  L1 omarchy-bar pos=(0,0) size=540x44 pid=15901
  L2 omamobile-launcher pos=(0,44) size=540x637 pid=15901
  L3 omamobile-back pos=(463,44) size=77x637 pid=15901
  L3 omamobile-back pos=(0,44) size=77x637 pid=15901
  L3 omarchy-menu pos=(0,0) size=540x681 pid=15901

# /tmp/omarchy-watch.log across 6 up/down cycles including a 6.5 s hold (> LAYERS_GRACE) and rapid toggles:
09:13:02.702 monitor 1080x2520 != X root 1080x1362 (even-rounded): monitor fit 1080x1362 scale 2 rc=0, attempt 1/3
09:13:02.759 monitor 1080x1362 scale 2, logical 540x681, X root 1080x1362, layers background=540x1260 bar=540x44
09:13:02.761 layers stale for 1080x1362 (background=540x1260 bar=540x44, logical 540x681): relayout 1080x1362 pos=0x0 reply=ok, attempt 1/2
09:13:02.838 layers fit 1080x1362 after relayout (background=540x681 bar=540x44)
09:13:05.756 monitor 1080x1362 != X root 1080x2520 (even-rounded): monitor fit 1080x2520 scale 2 rc=0, attempt 1/3
09:13:05.835 monitor 1080x2520 scale 2, logical 540x1260, X root 1080x2520, layers background=540x1260 bar=540x44
...
09:13:54.591 monitor 1080x1362 scale 2, logical 540x681, X root 1080x1362, layers background=540x1260 bar=540x44
09:13:54.591 layers stale for 1080x1362 (background=540x1260 bar=540x44, logical 540x681): relayout 1080x1362 pos=0x0 reply=ok, attempt 1/2
09:13:54.661 layers fit 1080x1362 after relayout (background=540x681 bar=540x44)
09:14:01.579 monitor 1080x1362 != X root 1080x2520 (even-rounded): monitor fit 1080x2520 scale 2 rc=0, attempt 1/3
09:14:01.711 monitor 1080x2520 scale 2, logical 540x1260, X root 1080x2520, layers background=540x1260 bar=540x44
09:14:02.817 monitor 1080x1362 scale 2, logical 540x681, X root 1080x1362, layers background=540x1260 bar=540x44
09:14:02.818 layers stale for 1080x1362 (background=540x1260 bar=540x44, logical 540x681): relayout 1080x1362 pos=0x0 reply=ok, attempt 1/2
09:14:02.873 layers fit 1080x1362 after relayout (background=540x681 bar=540x44)
```

- `quickshell` PID at cold start (`09:12:41`): `15901`; after all 6 toggles + 6.5 s hold + drawer + menu + `foot` (`09:14:49`): still `15901` (zero shell restarts).

---

## 5. Checks run

- `python3 -B -m py_compile rootfs/overlay/etc/phoshdroid/omarchy-watch.py`: PASS
- `python3 docs/omarchy/tools/watch-bgfit-test.py`: PASS (3/3)
- `python3 docs/omarchy/tools/watch-fast-refit-test.py`: PASS (5/5)
- `python3 docs/omarchy/tools/watch-relayout-test.py`: PASS (5/5)
- `./gradlew :app:test :app:lintDebug :app:assembleDebug`: BUILD SUCCESSFUL
- `docs/omarchy/tools/install.sh`: `INSTALL: PASS` (full 1.1 GB debug APK with synced `omarchy-watch.py`)

---

## 6. What is still unproven

- **Portrait <-> landscape rotation and fold <-> unfold resizes** on device: `layers_exact()` checks both width and height (`bar["w"]`, `bg["w"]`, `bg["h"]`, dock/strip width and bottom edge), and `relayout_layers()` preserves the monitor's current `transform` and `scale`, so the same soft relayout path applies, but only portrait keyboard raise/dismiss was exercised on hardware in this run.
- **Desktop UI mode (`~/.config/omdroid/ui` = `desktop`) and external docked monitor** resizes on device: `layers_exact()` handles absent mobile bottom layers cleanly in unit logic, but only `mobile` UI mode on the inner fold display was tested on device.
- **Fresh rootfs repack (`rootfs/package-omarchy-rootfs.sh`)**: not re-run (the APK carries the overlay via `GuestOverlay` on every cold start; `omarchy-watch.py` is already listed in both `app/build.gradle.kts` `syncGuestOverlay` and `rootfs/package-omarchy-rootfs.sh`).
