# Omdroid Fold preview validation, 24 December 2026

## Installed preview

The Galaxy Z Fold 8 (SM-F976B, API 37, 4 KiB kernel pages) ran the original
`com.phoshdroid.fold` preview from `30d15a0`. Its installed APK matched
`5e4d5d8d672b6a1adb224231b53cd73e2b3854e4cb7dd4c2ce1ac73ee073a75a`.
The Android package paths, versions and UIDs of Omdroid, Agent and Fold stayed
unchanged. No model download, package replacement or tablet operation took place.

The Fold was in use. The measurements below left the foreground app, physical
posture, system settings, running shell and desktop windows alone.

| Observation | Result |
|---|---|
| Physical panel change | The device moved from closed (1080 × 2520) to open (2256 × 2504). The system reported no posture override. The dock listener reported undocked and no external keyboard or mouse on both panels. |
| Session continuity | Bash 30105, Hyprland 32116 and Quickshell 32190 matched the original bring-up records after eight hours. The terminal socket, guest stamp and ready marker kept their inode numbers throughout validation. |
| Hidden desktop | Android had no visible preview activity. The terminal and desktop foreground services were running. No duplicate desktop compositor appeared. |
| Idle memory | Eleven snapshots over 472 seconds showed the same 39 preview UID processes and start times. Summed resident PSS was 107.5–130.0 MiB and SwapPss was 320.2–344.2 MiB. System MemAvailable ranged from 2.36 to 2.68 GiB. |
| Idle CPU | Across two sampling windows of 65 and 33 seconds, those processes averaged about 19% and 23% of one core respectively. Desktop PRoot, Hyprland, the Android app and cage accounted for most of the CPU time. |

PSS and SwapPss came from each process's `smaps_rollup`. CPU used the change in
user and system ticks at 100 Hz. These are background samples with an awake
phone. They exclude separate WebView sandbox UIDs, graphics allocations outside
process mappings and inference weights. They cannot predict the peak for a
visible desktop and model together. Hidden desktop CPU cost merits a separate
power measurement before making battery-life claims.

## Isolated tests on the Fold

A temporary private cache directory provided a separate PRoot working directory,
home and `/tmp` for the tests. The live terminal socket and the live agent state
were never used as test inputs. The temporary files were removed after each run.

* The installed proxy and desktop observer matched the source checksums. All ten
  persistent-run cases passed using a scripted loopback engine, disposable chats,
  separate credentials and real shell processes. Concurrent starts and decisions
  produced one command result. Disconnects, Stop, timeout denial, interrupted
  runs and the observer's read-only access passed. This exercises the proxy
  without a model or Android chat UI.
* The original terminal relay accepted a second desktop window into its listen
  queue. Input queued there executed after the phone took control. Resizing a
  desktop PTY to 35 × 98 also left the old shell geometry unchanged.
* The revised relay ran from the temporary directory. It rejected a second
  client, propagated 35 × 98, and returned to 50 × 44 on Take. The regression
  harness passed three consecutive device runs and ten consecutive host runs.
  A separate 70,000-character transcript test preserved the last 64 KiB and the
  same shell through ten reconnects with ten distinct command results.

## Local build and regression coverage

The revised APK is a local debug build with the same preview package name and
version. Its SHA-256 is
`7a9c711affe42bd808a9285f80da83adb50fd7a0cdb482fcae4ef1047e92dde6`.
The original preview remains installed. The APK signature, signing certificate,
single launcher, provider authorities, 346 overlay checksums and four Linux
payloads were checked against the build inputs.

The Fold advertises its other internal panel as a presentation display.
In the observed open state Android also marked it unable to host tasks.
The updated phone policy excludes known internal panels independently of
launch permission. Before the fixes, two new tests failed when a background
monitor was replaced and when disabling automation cleared a cancellation.
All 20 workspace tests now pass, including ten simulated dock cycles, a lock
or disconnect during startup, manual desktop ownership, target scaling and
memory thresholds. Mi Pad desktop-first routing and keyboard-case handling
remain covered by automated tests.

| Local check | Result |
|---|---|
| Omdroid and standalone Agent unit tests | 939 passed and 3 skipped per variant |
| Fold application ID rerun | 939 passed and 3 skipped, overlapping the Omdroid suite |
| Terminal emulator and X11 | 145 and 63 passed |
| Android lint | Zero errors in both variants |
| Guest harnesses and broker checks | 25/25 and 36/36 passed |
| Committed ELF pins | 16/16 passed |

The standalone Agent image was absent, so Gradle skipped its archive validation.
Only the full Fold APK was assembled.

The original ARM64 `liblocal-socket.so` had 4 KiB ELF load segment alignment.
The isolated Termux change aligns it to 16 KiB. The rebuilt APK passed
`zipalign -c -P 16 4`. All 13 ARM64 libraries and all four x86-64 libraries
passed 16 KiB ELF alignment and offset checks. The two 32-bit Xlorie builds
retain 4 KiB alignment. The 4 KiB Fold cannot validate a 16 KiB kernel. The
existing llama.cpp page-size restriction remains in place.

## Hardware checks still open

The foreground cover UI, repeated physical folding with the preview visible,
real keyboard and mouse, monitor and DeX placement, unplugging with unsaved
windows, live AI generation and combined peak memory remain unverified.
The updated Android routing and first-launch warning need an on-device check
with the revised build. The Mi Pad was left untouched.
