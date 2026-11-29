# X11 Text-Focus Signal Report (`feat/x11-text-focus-signal`)

## Route chosen and why

**Route:** Hyprland 0.56.1 cursor-shape plugin (`omdroid-text-focus-cursor.so`) writing the third state file `$XDG_RUNTIME_DIR/omdroid-text-focus-cursor` in the exact byte-for-byte record format of `omdroid-text-focus` and `omdroid-text-focus-a11y` (`1 0 0\n` / `0\n`).

Three empirical discoveries in the pinned guest image (`omdroid-guest:0.0.14`, built from `omarchy-android-aarch64-0.1.1.bundle.tar`) shaped the implementation:

1. **`Xwayland 24.1.13` speaks neither `zwp_text_input_v3` nor `wp_cursor_shape_v1`.** `strings /usr/bin/Xwayland` has zero `cursor_shape` entries; every X11 cursor reaches Hyprland through `wl_pointer::set_cursor` as a `wl_shm` pixel buffer (`/usr/local/bin/Xwayland` forces `-shm`), while XWayland's X11 side exposes `XFIXES` (`XCB_XFIXES_CURSOR_NOTIFY` with `xcb_atom_t name` inline in the event). A plugin watching only `wp_cursor_shape_v1` would miss 100% of X11 clients.
2. **`CFunctionHook::hook()` is stubbed out on aarch64.** Disassembly of `_ZN13CFunctionHook4hookEv` in `/opt/omarchy-android/hyprland/bin/Hyprland` is two instructions (`mov w0, #0; ret`). The plugin uses zero binary trampolines and subscribes exclusively to Hyprland's public `CSignalT` signals:
   - **Channel 1 (`PROTO::cursorShape->m_events.setShape`)**: `WP_CURSOR_SHAPE_DEVICE_V1_SHAPE_TEXT` (`9`) and `VERTICAL_TEXT` (`10`) for Wayland clients (Qt 6, GTK4, Chromium/Electron on Wayland, Quickshell).
   - **Channel 2 (`g_pSeatManager->m_events.setCursor` + cursor surface `commit`/`destroy`)**: reads `Aquamarine::BUFFER_TYPE_SHM` cursor pixel pointers (`beginDataPtr(0)`) and matches a 64-bit FNV-1a hash against all sizes of `text`, `vertical-text`, `xterm`, `ibeam`, and `text_cursor` preloaded once from the guest's installed Xcursor themes (`Adwaita` ships 6 sizes each of `text` and `vertical-text` = 12 hashes; 0 collisions across all 33 non-text cursor files / 198 images). Covers XWayland apps (Brave, Chromium-X11, Electron, GTK2/3-X11, Qt-X11) and legacy Wayland apps with zero per-frame hooks and zero hot-path allocations.
   - **Channel 3 (`XFixesWatcher`, optional isolated thread)**: connects to XWayland's `DISPLAY` (skipping `PHOSHDROID_XDISPLAY`, i.e. `:0` Xlorie), pre-interns canonical I-beam cursor atom names once, watches `XCB_XFIXES_CURSOR_NOTIFY` with zero per-event roundtrips, and notifies Hyprland's `wl_event_loop` via a lock-free `std::atomic` + non-blocking pipe. Hyprland's main thread never calls blocking XCB I/O, eliminating compositor <-> XWayland deadlock risk. Covers named X11 cursors (`libXcursor`, `XCreateFontCursor(XC_xterm)`) even if pixels differ from `Adwaita`.
3. **Defensive behavior**:
   - Hard disable switch `OMDROID_TEXT_FOCUS_CURSOR=0` checked in `start.sh`, `omdroid-text-focus-cursor-run.sh`, and `pluginInit()`.
   - Re-entrancy guard and `try`/`catch` around every callback so the plugin cannot crash Hyprland.
   - NULL / all-transparent cursor updates while typing hold `1 0 0\n` rather than dismissing the keyboard on first keystroke; any visible non-text cursor, focus switch, Hyprland exit, or plugin unload writes `0\n`.
   - Tap-to-focus race handled: an unfocused client's `setCursor` is cached and promoted if keyboard focus moves to that client while the pointer stays on it.

### Overlay parity and host-stream integration note

- Both `omdroid-text-focus-cursor.so` and `omdroid-text-focus-cursor-run.sh` live in `rootfs/overlay/etc/phoshdroid/bin/`. Because `app/build.gradle.kts` already includes `bin/**`, `rootfs/package-omarchy-rootfs.sh` copies `etc/phoshdroid/bin`, and `GuestOverlay.kt` marks every `*.sh` executable, fresh images and APK overlay updates ship the exact same files with **zero edits to `app/`**.
- **Important for the host stream (`app/`)**: on base `394db61`, `TextFocusWatcher.kt` watches `FILES = setOf("omdroid-text-focus", "omdroid-text-focus-a11y")`. Writing to a third file (`omdroid-text-focus-cursor`) avoids racing or clobbering the live AT-SPI watcher; the host stream only needs to include `"omdroid-text-focus-cursor"` in `TextFocusWatcher` / `TextFocusState` (same parser, same record shape). For standalone host testing before that change lands, `OMDROID_TEXT_FOCUS_CURSOR_PATH` can override the file path.

### Alternative (not taken): XIM / X11 focus awareness in Xlorie (`termux-x11/`)

Not taken because the `termux-x11/` submodule is owned by another stream and XWayland's X11 clients connect to XWayland's own X server (`:1`), **not** directly to Xlorie (`:0`, which only hosts `cage`'s single X11 surface). Implementing XIM awareness for X11 apps would therefore require either a standalone XIM server (`XIM_SERVERS` on XWayland's `:1` display advertising `XMODIFIERS=@im=...` to every X11 app) or an XWayland patch bridging X11 input focus to `zwp_text_input_v3`.

## Build, self-test, and harness output

Built inside `omdroid-guest:0.0.14` (arm64 under qemu-user) via `./rootfs/build-text-focus-cursor.sh`:

```text
compiler: g++ (GCC) 16.1.1 20260430

=== Gate 1: Self-test and cursor harness inside the guest image (qemu-user) ===
self-test: PASS (record writer: create, idempotent repeat, atomic replace, deactivate, no temp file left; theme hashes: Adwaita 12 text sizes, 0 false positives; harness: wp_cursor_shape_v1, XWayland SHM + XFixes, typing-hide hold, tap-focus promotion, env disable, stop->0)

=== Gate 2: Plugin API version and Hyprland ABI hash check ===
hyprland ABI: 5c897c03500d98ff6be4d04663a6217f25601a62_aq_0.14_hu_0.14_hg_0.5_hc_0.1_hlg_0.6
omdroid-text-focus-cursor: disabled by OMDROID_TEXT_FOCUS_CURSOR=0
omdroid-text-focus-cursor: unloaded
probe-plugin: PASS (api=0.1, abi=5c897c03500d98ff6be4d04663a6217f25601a62_aq_0.14_hu_0.14_hg_0.5_hc_0.1_hlg_0.6, disable-switch-init+exit=OK)

=== Gate 3: Undefined dynamic symbol check against /opt Hyprland + guest libs ===
undefined symbols: 112, unresolved: 0

=== Binary ===
machine: AArch64
type:    DYN (Shared object file)
needed:  libxcb-xfixes.so.0 libxcb.so.1 libstdc++.so.6 libm.so.6 libgcc_s.so.1 libc.so.6 ld-linux-aarch64.so.1
glibc:   needs 2.33, the image has 2.43
glibcxx: needs 3.4.32, the image has 3.4.35
size:    134344 bytes
sha256:  833926c573b413c538458b0cf096c35cda1120b0aa5503a56e7e9fdeabd1b453
```

Additional in-container / host verification:
- **Live `Xwayland 24.1.13` + `XFixesWatcher` test** inside headless `cage` (`WLR_BACKENDS=headless WLR_RENDERER=pixman`) in `omdroid-guest:0.0.14`:
  - `XcursorLibraryLoadCursor(dpy, "xterm")` + `XDefineCursor` -> `Text`
  - `XcursorLibraryLoadCursor(dpy, "left_ptr")` + `XDefineCursor` -> `NonText`
  - `XCreateFontCursor(dpy, XC_xterm)` + `XDefineCursor` -> `Text`
- **Supervisor script tests** (`omdroid-text-focus-cursor-run.sh` with mock `hyprctl` and Unix IPC socket):
  - `OMDROID_TEXT_FOCUS_CURSOR=0` exits 0 without calling `hyprctl`: PASS
  - Discovers newest `$XDG_RUNTIME_DIR/hypr/*/.socket.sock`, calls `hyprctl plugin load`, resets record to `0\n` on `SIGTERM`: PASS
  - Fatal ABI/permission load failure writes `0\n` and exits 0 without retry loop: PASS
- **`start.sh` checks**: `bash -n` PASS, GPU block slice (`# GPU path` .. `# Fake root:`) intact, zero apostrophes in added comments. Note: `./gradlew :app:test` could not run in this bare git worktree because the `termux-x11` and `termux-app` submodules are not checked out in this worktree.

## Record-format proof (byte-for-byte hexdump across all three sensors)

All three sensors' `record_write()` implementations were executed inside `omdroid-guest:0.0.14` (plus all three `--self-test` gates passed):

```text
--- im-active (6 bytes, sha256=32f84fa8edc8853c4c330222bec2017632295bad29b50f65a779b2ac73c4a8db) ---
00000000  31 20 30 20 30 0a                                 |1 0 0.|
00000006
--- a11y-active (6 bytes, sha256=32f84fa8edc8853c4c330222bec2017632295bad29b50f65a779b2ac73c4a8db) ---
00000000  31 20 30 20 30 0a                                 |1 0 0.|
00000006
--- cursor-active (6 bytes, sha256=32f84fa8edc8853c4c330222bec2017632295bad29b50f65a779b2ac73c4a8db) ---
00000000  31 20 30 20 30 0a                                 |1 0 0.|
00000006

--- im-inactive (2 bytes, sha256=9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa) ---
00000000  30 0a                                             |0.|
00000002
--- a11y-inactive (2 bytes, sha256=9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa) ---
00000000  30 0a                                             |0.|
00000002
--- cursor-inactive (2 bytes, sha256=9a271f2a916b0b6ee6cecb2426f0b3206ef074578be55d9bc94f6f3fe3ab86aa) ---
00000000  30 0a                                             |0.|
00000002
```

## ABI risk (plain statement)

- The committed `omdroid-text-focus-cursor.so` is ABI-pinned to `/opt/omarchy-android/hyprland/bin/Hyprland` from `omarchy-android-aarch64-0.1.1.bundle.tar`:
  - Version: `Hyprland 0.56.1` (`v0.56.1-1-g5c897c03`, commit `5c897c03500d98ff6be4d04663a6217f25601a62`)
  - ABI string: `5c897c03500d98ff6be4d04663a6217f25601a62_aq_0.14_hu_0.14_hg_0.5_hc_0.1_hlg_0.6`
  - Compiler: `g++ (GCC) 16.1.1 20260430` (exact match with Hyprland's `.comment` section)
- Stock `/usr/bin/Hyprland` in the image is a different commit (`5c9377c1...`) and ABI string — only `/opt/omarchy-android/hyprland/share/pkgconfig/hyprland.pc` matches the session compositor.
- Any bundle bump, Hyprland rebuild, or `aquamarine`/`hyprutils`/`hyprgraphics`/`hyprcursor`/`hyprlang`/`libstdc++` ABI bump invalidates the `.so` and requires re-running `./rootfs/build-text-focus-cursor.sh`.
- On an ABI mismatch, Hyprland rejects the `.so` via `__hyprland_api_get_client_hash()` before `pluginInit` runs, and the supervisor logs the fatal error, writes `0\n`, and exits cleanly. A runtime bug inside a loaded plugin would crash Hyprland; `OMDROID_TEXT_FOCUS_CURSOR=0` in `~/.config/omdroid/session.env` is the hard kill switch.

## PENDING device verification

| Check | Status | Exact command for parent to run on device |
|---|---|---|
| Stage `.so` and load into live `/opt` Hyprland without crash | **PENDING** | `docs/omarchy/tools/gpush.sh rootfs/overlay/etc/phoshdroid/bin/omdroid-text-focus-cursor.so /tmp/omdroid-text-focus-cursor.so && docs/omarchy/tools/gx.sh 'SIG=$(basename $(ls -td /run/user/1000/hypr/* | head -1)); HYPRLAND_INSTANCE_SIGNATURE=$SIG /opt/omarchy-android/hyprland/bin/hyprctl plugin load /tmp/omdroid-text-focus-cursor.so && HYPRLAND_INSTANCE_SIGNATURE=$SIG /opt/omarchy-android/hyprland/bin/hyprctl plugin list && cat /run/user/1000/omdroid-text-focus-cursor'` |
| X11 app (Chromium/Brave on X11) cursor hover & tap -> `1 0 0` / `0` | **PENDING** | Focus Chromium/Brave (X11) omnibox or page `<input>` with pointer and again with direct touch (`touchMode=3`), then watch: `docs/omarchy/tools/gx.sh 'for i in $(seq 1 30); do printf "%s %s\n" "$(date +%H:%M:%S)" "$(tr "\n" " " < /run/user/1000/omdroid-text-focus-cursor)"; sleep 0.5; done'` |
| Typing-hide hold (cursor hidden on keypress stays `1 0 0`) | **PENDING** | Type into Chromium/Brave X11 text field while running the watch loop above; verify record stays `1 0 0` until tapping outside or switching windows. |
| Unload cleanly resets record to `0` and leaves session alive | **PENDING** | `docs/omarchy/tools/gx.sh 'SIG=$(basename $(ls -td /run/user/1000/hypr/* | head -1)); HYPRLAND_INSTANCE_SIGNATURE=$SIG /opt/omarchy-android/hyprland/bin/hyprctl plugin unload /tmp/omdroid-text-focus-cursor.so && cat /run/user/1000/omdroid-text-focus-cursor'` |
| Hard disable switch (`OMDROID_TEXT_FOCUS_CURSOR=0`) skips load on cold start | **PENDING** | Add `OMDROID_TEXT_FOCUS_CURSOR=0` to `~/.config/omdroid/session.env`, cold-start session, and verify `docs/omarchy/tools/gx.sh 'grep text-focus-cursor /tmp/omarchy-session.log'` shows `disabled by OMDROID_TEXT_FOCUS_CURSOR=0`. |

## Commits on `feat/x11-text-focus-signal`

- `6a6faeb` — `feat(rootfs): Hyprland cursor-shape text-focus plugin and container build`
- `f68fcff` — `feat(rootfs): supervise and start cursor-shape text-focus plugin in session`
- `f9ebbab` — `docs(omarchy): document cursor-shape text-focus plugin, coverage and ABI`
- (plus this report commit)
