# Standalone Linux windows in Omdroid Home

Home sends each of the 33 starter entries to its own launch path. Search for **standalone** or pin an app to a Home page. The optional Omdroid Games foreground window shares the current Home session. The 21 Linux entries share the guest installation and home directory, so changes to files are visible across apps. A separate task provides window and lifecycle separation within this account. Compatibility still depends on each app.

- Calculator, Evince, Files, Foot, Hype, Neovim, Papers, Signed, Text Editor and Write use optimized startup paths and appear first on the Linux shelf. The guest resolves other visible desktop entries at launch time.
- btop and Neovim run in Foot. Disk Usage uses du on the home directory and lstopo shows its text report. The Qt V4L2 utility can open without a camera. Qt video capture needs a V4L2 device. Docker needs lazydocker and a Docker service.
- Image Viewer uses Omaview. Media Player and videos in Media Viewer use mpv through SDL. Screenshot annotates a selected image. Omacut opens a selected video. The Android document picker supplies one temporary read-only copy of up to 256 MiB. Close the window before choosing another file. Save edits separately in Linux.
- The eleven bundled web shortcuts open their fixed sites through the Android browser. A browser with Custom Tabs can keep each site above its own document. A provider can also open a separate browser task. The old Chromium shortcut now says **Android browser** and still matches searches for Chromium. Use **Open in Omarchy Desktop** to request Linux Chromium explicitly.
- Vector Run also runs in its own Linux window. [Installed Steam games and The Powder Toy](home-steam.md#playing-in-a-game-window) use private tasks with their own compositor. The default is 720p, with an optional 540p mode for Steam games. Steam setup and the Linux games library still use Desktop.

Each Linux window has a stable URI such as `omdroid://window/omacalc.desktop`. The task retains its foreground service client and Wayland buffers when hidden. Home marks an app as running only after its first frame. Reopening the same URI requests the existing document, including during setup. Normal Android process eviction, removing a task and closing an app end this guarantee. There is no background pool of prelaunched apps.

## Controls and lifetime

- **Back** hides the task after dismissing any software keyboard. Tap with two fingers, use the keyboard Menu key or press **Ctrl+Alt+Space** for controls. The Wayland client receives a touch cancellation if a second finger invokes the menu. The Android accessibility action is **Window controls**. Apps retain their own toolbars.
- With **Keyboard follows text focus** enabled, the built-in display opens Android’s keyboard when a standalone app enables a Wayland text field. Back dismisses it. Tap the field again to reopen it, including below the last line of a multiline document. Foot and Neovim open the keyboard automatically, and tapping anywhere in a Foot terminal reopens it. A physical keyboard in recent use suppresses automatic opening.
- For clients without Wayland text input, tap with two fingers and choose **Toggle keyboard**. This manual control remains available when automatic opening is disabled.
- **Close window** asks the client to close so it can offer to save. Swiping a task away can lose unsaved edits. **Close** on the setup screen stops that launch.
- Each app has a separate socket, D-Bus session, foreground service client and compositor. Secondary windows and dialogs stay with that app. **Next window** cycles through multiple windows.
- The ViewModel retains the app across activity recreation. Surface destruction detaches the buffer. Returning to the task attaches a new surface and requests a repaint. For ordinary apps the last window disappearing for 1.2 seconds ends the task. Game tasks follow the guest launch supervisor through splash screens, prompts and Steam shutdown. A user closing the sole Foot window can cause its child shell to receive SIGHUP, which the UI treats as an expected exit after the first frame.
- For ordinary apps, if startup fails or no frame arrives within 25 seconds after the guest process starts, **Open in Omarchy Desktop** is offered as a manual retry. Home also offers this action on long press.

## Startup

On first resume Home can read up to 4 MiB of common startup files into the OS cache if the installed guest is compatible and idle. The read loop has an 80 ms soft budget. It skips busy workspaces. This does not run a guest, extract files, start an update, or cache a decision to allow launch. The first actual Linux request still performs setup if needed. The packaged overlay manifest is reusable, and Agent reads its packaged web page only on demand. Downloaded pages are still captured during trusted overlay sync.

The [launch contract](launch-contract.md) describes the standalone command. To change the fast path, update `complete/home-window.sh`, `complete/home-app.py` and the starter catalogue together. Exercise overrides as well as stock desktop files. GTK or Qt features that require working desktop portals, X11 or session-wide D-Bus activation may require the full desktop.

This path composites shared-memory Wayland buffers into a SurfaceView in software. It supports single-touch input, touchpad or mouse motion, buttons and scrolling, a US hardware keymap and Android text entry with dynamically mapped Unicode characters. Wayland clipboard selections stay within a task. There is no automatic mirroring of Android clipboard data. For X11-only clients and software that requires desktop services, choose the desktop route manually.

## Upstream source

The Wayland implementation is adapted from [Omalauncher at 0631f8f7db7def7f4708340b61e44f93d1f401ac](https://github.com/SimonSchubert/omalauncher/tree/0631f8f7db7def7f4708340b61e44f93d1f401ac), copyright 2026 Simon Schubert and contributors. The [MIT license](../../app/src/main/assets/home-licenses/omalauncher.txt) is packaged in the APK.

| Source in Omalauncher | Changes in this preview |
| --- | --- |
| `app/src/main/kotlin/dev/omalauncher/wayland/` | Retained protocol, rendering and input. Added per-task shutdown, first-frame reporting and private keymap files. Removed Compose and Android clipboard integration. |
| `app/src/main/cpp/wlbridge.c` | Built in `app/src/main/cpp/homewindow/` with 16 KiB segment alignment, allocation checks and no unlink before bind. The service owns its unique socket directory. |
| `owl/.../KeyNames.kt`, `LinuxWindowActivity.kt` and `ui/{Keyboard,WindowInput,WindowManager}.kt` | Adapted evdev character mappings, hit testing, keyboard handling and window presentation for Android Views, an activity-scoped model and Omdroid's shared guest. |
| `app/src/test/kotlin/dev/omalauncher/wayland/` | Converted protocol-independent tests to JUnit 5 and added Omdroid keyboard tests. |

## Reproduce the host checks

The [lab](home-wayland-lab/) compiles the shipped Kotlin server, renderer and C JNI code on Linux. It supplies a scheduled clock, logging, simple Android API shims and an in-memory native window. It can exercise actual Wayland clients without an Android device. It does not exercise SurfaceFlinger, Android input delivery, Recents or permission handling.

With JDK 17, the Android platform SDK, cached Kotlin build dependencies, CMake, a C compiler, EGL and GLES development libraries and Foot installed, run from the repository root.

```bash
cd docs/omarchy/home-wayland-lab
./build.sh
./check-foot.sh
```

The check opens Foot on a private Wayland socket, sends mixed ASCII and Unicode text to a noninteractive shell reading a line, checks exact UTF-8 bytes, checks that the framebuffer contains varying pixels and waits for shutdown.

To check game windows on Linux, run `./check-game.sh "$GUEST"` from the same
lab directory with `qemu-aarch64-static` and a disposable extracted ARM64
guest. This runs Omdroid's patched Hyprland against the Kotlin server, opens
Foot on the inner display and verifies the output size, CPU fallback,
letterboxing, first pointer position, drag, keyboard input and shutdown.
For the performance profile, run `./check-game.sh "$GUEST" 540 40`. Both 540 and 720 support 30, 40, 45 and 60 Hz. The check compares the selected mode with the active Hyprland monitor. The inner test disables Xwayland and avoids starting Steam. Run
[the EGL checks](tools/apexsr/README.md) separately to test the shader.

The [ARM64 regression runner](tools/test_home_wayland.py) drives the same server from a disposable extracted guest with Bubblewrap and either native AArch64 or QEMU binfmt support. Run it from the repository root with a fresh output directory.

```bash
python3 docs/omarchy/tools/test_home_wayland.py "$GUEST" "$NEW_RESULTS" --interactive
```

For guest testing, start `./serve.sh /absolute/private/socket /absolute/frame.ppm`, wait for `READY`, then launch a disposable guest app using that socket. The server emits `FRAME` on presentation, reports pixel variation and closes the test window. Set `WL_EXERCISE=calculator` for Omacalc to tap 7 × 6 =, save the touch result as a second PPM suffixed `.touch.ppm`, resize from 1280 × 720 to 960 × 640 and type +1 followed by Enter. The two expected displays are 42 and 43. With an isolated Foot guest, `WL_EXERCISE=exit` types `exit 0` then waits for the client to leave.

## Device checks still needed

Open Calculator and Write from Home, type into Write with Android's keyboard, rotate or unfold, hide the task and return through Recents. Check that both windows keep their content and that opening Calculator again selects the same task. Open the full desktop beside them, create a file, then verify that Write sees the same home directory. Try an unsaved edit followed by Close and verify that the save dialog is usable. Confirm that closing one window leaves the other app, Terminal and Desktop running.
