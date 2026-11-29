# Startup performance and ownership

Measured on 2026-11-29 on the ARM64 tablet running the pinned Omarchy 4.6.0-rc1
development APK, in desktop mode at 2800×1752 and scale 2 with the KGSL backend.

## Where the changes belong

These fixes belong to **Omdroid**. They change the Android guest's setup scripts,
which upstream Omarchy does not execute:

| Change | Owner and reason |
| --- | --- |
| Read clipboard process arguments with Bash `mapfile` instead of spawning `tr` per process | Omdroid owns this Android/X11/Wayland clipboard bridge and its lifecycle. |
| Write hook status to both logs with built-in `printf` | Omdroid owns the completeness hook; extra process creation is expensive under PRoot. |
| Remove the blocking diagnostic `gdbus GetAddress` call | Omdroid starts its own accessibility bus without systemd. Its existing focus watcher already resolves the address asynchronously, subscribes to focus events, and retries if necessary. |
| Timestamp the existing startup trace and add a log-based benchmark | Omdroid owns the Android launch/readiness contract and device tooling. |

The shared shell is a separate profiling target. A defect in its QML, plugin
loading, or generic launch scripts would belong to Omarchy after reproduction
and validation there. A bottleneck inside Qt, Quickshell, Hyprland or PRoot may
instead belong to that dependency. Slow execution under PRoot alone does not
establish a bug in Omarchy.

The current upstream input watcher already uses NUL-aware Bash `mapfile` for its
process scan, so it does not need this particular fix. Checked against upstream
`quattro` commit `02aa81bf412f76e83a961cb17f3f11fe7ae5b373`:
[InputDevices.qml](https://github.com/omacom/omarchy/blob/02aa81bf412f76e83a961cb17f3f11fe7ae5b373/shell/Commons/InputDevices.qml).
No shared Omarchy source patch is part of this performance change.

## Measurement

The baseline spent approximately 0.5 seconds in Android preparation and the
remainder starting the guest. Timestamped tracing located 1.3–2.0 seconds before
the session bus/compositor launch; the completeness hook accounted for
0.7–1.2 seconds of that setup time. The unchanged desktop payload check took
only a few milliseconds, so replacing it with weaker update checks is unwarranted.

`startup-benchmark.py` reads the existing launcher timestamps from a continuous
logcat stream. It measures from `LauncherActivity` creation to successful display
handover, retaining the drawn-desktop readiness requirement. It does not poll
guest processes or run display probes during the timed interval. Guest traces
are collected afterwards. Unlike `coldstart.sh`, these phase measurements do
not have the approximately two-second resolution of repeated display probes.

```sh
TABLET_SERIAL=<serial> python3 docs/omarchy/tools/startup-benchmark.py \
  --runs 5 --output /tmp/omdroid-startup-results
```

Every run force-stops and opens Omdroid. This is an app-process cold start with
filesystem caches retained, not a device reboot or first-time image extraction.
Raw logs stay outside the repository. The performance patch can be applied
independently of the pinned-desktop upgrade; device validation uses both together.

## Results

Five original-build samples, including a return to the original APK between
candidate runs, compared with five final-build samples on the same tablet:

| Build | Handover samples (ms) | Median |
| --- | --- | --- |
| Original | 5914, 5890, 5337, 5533, 5930 | 5890 ms |
| Optimized | 5517, 5116, 5315, 5357, 5478 | 5357 ms |

The median improved by **533 ms (9.0%)**. The ranges overlap; this is a modest
device-specific gain, not a promise for all Android devices or native Omarchy.
An intermediate candidate reached 4506 ms once, but that best run is not used
as the claimed improvement.

Validation: all five final starts reached the ready marker and display handover;
the post-run geometry probe passed. The accessibility watcher subscribed to
focus events in all five runs, and the final clipboard bridge was alive.
The hook regression suite passed, including cleanup of an orphaned bridge whose
path contains spaces and preservation of unrelated/reused PIDs. App lint had
zero errors and 41 warnings; both JVM variants passed 348 tests with one existing
asset-dependent skip each on the combined 4.6 development build. The fresh
rootfs was repacked from the same overlay before building the tested APK.
