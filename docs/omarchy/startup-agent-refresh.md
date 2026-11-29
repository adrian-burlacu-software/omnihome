# Agent refresh after desktop reveal

The Agents widget starts 23 provider collectors during shell initialization.
Under PRoot those processes share the tracer with Quickshell and the rest of
the desktop. A wallpaper path lookup completed in tens of milliseconds, but
the shell consumed its result seconds later while that workload was active.

The pinned desktop patch now exposes process-local startup-cover readiness to
the Agents backend. Cached records load immediately. The initial automatic
refresh waits until the cover has finished fading, including the existing
missing-wallpaper fallback. Explicit refresh satisfies the pending initial
refresh, periodic refresh continues, and native sessions retain immediate
initial refresh. Each new shell gets fresh readiness state; an already-consumed
session does not need another intro.

The updater also limits PRoot sessions to two concurrent collectors. It still
runs every selected provider, forwards force/limits flags, atomically publishes
valid records and reports failure if any collector fails. The native updater
retains parallel execution. A completed child that Bash's `wait -n` no longer
reports is reaped with ordinary `wait`, preserving its saved exit status.

## Device measurements

Samsung SM-X800, Android 16, Qt 6.11.2 / Quickshell 0.3.1, pinned Omarchy 4.6 rc1,
software/basic shell renderer, unchanged wallpaper and user settings. The
installed development APK includes the preparation improvements in PR #52;
that is held constant across all groups. The source-payload fix depends on
the pinned-desktop work in PR #51.

Force-stop/launch groups used one excluded warm-up each. Timed runs contain
only QML milestone logging, with no guest polling, CPU sampler or child wrapper.
Times begin at Activity creation and end when the startup cover hides; they
measure a software reveal milestone, not physical display latency.

| Group | Measured cover-hidden samples | Median |
| --- | --- | ---: |
| Original | 10.906, 10.909 s | 10.908 s |
| Readiness gate and two collectors | 8.098, 7.528, 7.214 s | **7.528 s** |
| Original restored | 11.808, 11.682 s | 11.745 s |

The candidate removes 3.380 seconds (31.0%) from the first control's median.
The original behavior returns after restoration. These are sequential batches
on one tablet, with visible baseline drift; they are not a device-fleet claim.
All samples load 23 widgets and create 11 services. The candidate requests its
initial update after the cover hides and completes it in every run.

A separate diagnostic launch sampled the app UID's processes outside PRoot at
100 ms intervals. At most two Python collector processes were observed
concurrently. The menu and Agents panel opened during the refresh and rendered
correctly. IPC round trips, including adb/guest-command overhead, were 533 ms
and 305 ms respectively; these are smoke-test timings, not frame-latency
benchmarks. Opening Agents also exercised its queued limits refresh.

## Validation

- The packaged payload applies cleanly to the pinned upstream source.
- Eight scheduler/readiness tests pass, including live concurrent children,
  fast failures, invalid records, filters, manual refresh, periodic refresh,
  readiness toggles and native behavior. The QML tests use the actual packaged
  Agents backend and an isolated offscreen Quickshell; they skip on CI runners
  without Quickshell. The four collector tests run on those runners.
- App lint and unit tests pass, as do the existing desktop-index, agent,
  display-scale, watcher IPC, fullscreen, network, Bluetooth, completeness and
  audio checks. The watcher test needs permission to bind its local Unix socket.
- Candidate geometry and shell IPC pass. The original 319 shell/launcher/updater
  files and all 633 guest configuration files are restored after testing. The
  additional Startup singleton is removed on restoration.

Raw measurements, screenshots, source snapshots and restoration records are
kept locally in `omdroid-shell-profile/agent-refresh-fix/`. Private configuration
backups are not included in the repository. The remaining launch intervals over
one second are a separate investigation; this patch addresses the demonstrated
collector contention.
