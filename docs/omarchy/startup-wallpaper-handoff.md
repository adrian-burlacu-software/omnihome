# Reuse the launcher's wallpaper path

`omarchy-launch-shell` already resolves the current background immediately before launching Quickshell and exports `OMARCHY_STARTUP_BACKGROUND`. Previously the background service launched another `readlink` process, whose callback waited behind widget and service initialization. Under PRoot, the service now consumes the launcher's absolute path once and begins the existing size-probe/image-loading path directly.

The shared Startup singleton owns the one-use flag. A plugin reload, late service creation after startup, missing/relative seed, or native session takes the existing current-link lookup path. A missing image still uses Background's existing recovery logic. Image dimensions, decoding, reveal policy, Qt and Quickshell versions are unchanged.

## Measurements

Samsung SM-X800, Android 16, Qt 6.11.2 / Quickshell 0.3.1, software/basic renderer. Baseline includes PRs #53–#55. Each condition has an excluded warm-up and one measured Activity-to-cover launch; the second pair reverses order. No screen recording or CPU sampler runs during the measurements.

| Order | Cached baseline | Path reuse | Difference |
| --- | ---: | ---: | ---: |
| Baseline → candidate | 7.619 s | 7.565 s | 0.054 s faster |
| Candidate → baseline | 7.208 s | 7.095 s | 0.113 s faster |

This is a small improvement in two single-device pairs, not a large startup reduction or a population estimate. Last-widget readiness is slightly later: 6.047 → 6.163 s and 5.552 → 5.718 s. All 14 configured widget instances and all 11 services still complete before reveal. The path request disappears, but the probe callback still waits roughly one second after the seed is consumed. Most of the initialization bottleneck remains.

## Experiments not included

Probing dimensions in the launcher, with a bounded timeout and fallback, did not establish a consistent end-to-end benefit: 7.408 → 7.395 s in one pair and 7.030 → 7.683 s in the reverse pair. Root initialization drift explains much of the latter difference, so it is not a precise causal regression estimate. The extra launcher probe is not included.

Queuing widgets after synchronous service creation exposed an unfinished bar on its first launch. Adding a complete-widget reveal gate prevented that symptom but made startup slower in the follow-up. Neither change is included.

Using the service loader's existing asynchronous path under PRoot also moved background creation later: widget objects finished first, then the background service could start the image path. The first comparison was 6.830 → 7.459 s, with shell setup drift accounting for part of that increase. This variant is not included.

## Validation

The behavior test executes the packaged QML initialization functions and fails against the parent payload. It covers one-time consumption, reload/current-link fallback, native sessions, missing/relative paths and late service creation. Packaging, desktop-index checks, app lint and Android unit tests pass.

Raw measurements and source snapshots are retained locally under `omdroid-shell-profile/wallpaper-handoff-fix/`; the rejected variants are in `wallpaper-dimensions-test/` and `init-order-test/`. Private captures and configuration backups are not committed.
