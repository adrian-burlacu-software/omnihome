# Coalesce application icon refreshes

The shell's application library starts a full icon scan immediately, while
desktop-entry notifications and consumers can request overlapping refreshes.
Perfetto showed three full scans of `/usr/share/icons` during RC2 startup.

Route initial loading and every refresh caller through the existing 750 ms
debounce. Requests during a scan still queue a fresh pass, because the scan may
already have visited a changed directory. Publish each completed index normally;
do not drop updates after an install, removal or theme-link change. The first
index now waits for the debounce; existing themed-icon lookup remains available
while it is being built.

This change is independent of the Android startup-cover follow-up and does not
change host or guest readiness. It is a separate follow-up to PR #71.

## Device comparison

Measured 2026-12-02 with the exact RC2 APK from the
[whole-stack comparison](mainline-startup-comparison.md). Only
`shell/services/AppLibrary.qml` changed in the disposable guest, and its bytes
were verified after every benchmark/capture block. The experimental desktop
payload SHA-256 was
`b1709acf4d499c9154bf576fadac7a037fede8b7c9ca0439a121c19abdfc1e98`.
The cover optimization was not present in either variant.

ABBA order, three untraced process-cold launches per block, fixed mobile UI,
2800×1752, scale 2, warm caches. A warmup after each variant change was excluded.
Every launch reached the real ready marker without migration or timeout.
Thermal status was 0 at each before/after checkpoint.

| Variant | Handover samples (s) | Median (s) | Mean (s) |
|---|---|---:|---:|
| Control | 20.459, 20.945, 20.794, 20.323, 20.681, 20.718 | 20.700 | 20.653 |
| Coalesced refreshes | 20.262, 19.511, 20.033, 19.483, 19.965, 20.740 | 19.999 | 19.999 |

The observed median difference was **0.701 s (3.4%)**. The ranges overlap and
this is one tablet with six samples per variant. It does not resolve the larger
whole-stack regression.

One complete, scheduler-only Perfetto capture followed each block, with no
data-loss or overwritten/discarded-buffer counters. Each control started three
system icon scans before readiness. Each changed capture started one before
readiness and one queued refresh afterward: **three scans become two across the
whole capture**, not one. Checking the post-readiness interval prevents mistaking
deferred work for eliminated work. The queued refresh preserves notifications
that arrive while the first scan is running.

Across the full captures, the system icon `find` processes used 0.463–0.466
CPU-s in controls and 0.314–0.322 CPU-s with coalescing, excluding PRoot and
shell work. The [scan query](tools/startup-icon-scans.sql) includes processes
started after readiness as well as those in the startup window.

Main-shell phase wall times were 17.516/17.057 s for control and 17.254/17.604 s
for the change. These instrumented samples do not demonstrate a wall-time gain;
the observed untraced handover difference and the reduction in scan count are
separate results. [Per-run measurements](startup-icon-scan-metrics.json) retain
trace hashes and phase/scanning measurements. Raw device traces remain local.

The original test file and its mode were restored, followed by the exact
reference APK and rotation settings. All 634 original configuration hashes
matched. This validates an isolated payload-file change, not a rebuilt final APK
or physical device interactions.

## Checks

The test executes the packaged QML functions and handlers: initial refresh
bursts produce one scan, requests during a scan never run concurrently, one
follow-up consumes pending changes, and subsequent additions, removals and
theme-link updates replace the index. The desktop payload CI checks pass, and
Android lint/unit tests pass on the unchanged parent Android sources.

```bash
python3 rootfs/package-desktop.py
python3 docs/omarchy/tools/test_icon_scan_coalescing.py
```
