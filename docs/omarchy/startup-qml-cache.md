# Cache shared QML modules

Quickshell 0.3.1 exposes the shell's imports through virtual `qs:` URLs. Qt 6.11.2 cannot persist compiled QML for those URLs: successive launches report that the source is not a local file or has no source timestamp. The presence of other `.qmlc` files does not mean this shared graph was cached.

The Commons and Ui module definitions now use Qt's `prefer` directive to load their types from the real installed source directories. Their `qs.Commons` and `qs.Ui` module identifiers, exported types and singleton declarations remain unchanged. This avoids replacing canonical imports with relative imports, which can split singleton state. The installed APK payload always lives at `/usr/share/omarchy`; isolated source tests relocate the preferred paths to their temporary tree.

On the tablet, the first diagnostic launch creates caches for 50 newly local module sources. The next process has no local-file cache loading errors. Eighteen virtual-source cache failures remain in the shell root, bar and service graph, which this patch does not redirect. Redirecting the service graph separately would also require preserving its shared authentication-store identity.

The runtime remains Qt 6.11.2 / Quickshell 0.3.1. No package or renderer upgrade is required. This reduces repeated source processing; it does not remove object construction, bindings, import checks or PRoot overhead.

## Device measurements

Same Samsung SM-X800, Android 16, APK, configuration, wallpaper and software/basic renderer. The baseline includes PRs #53 and #54. Timings run from Activity creation until the startup cover hides, using milestone logging without cache diagnostics, recording or a CPU sampler.

The first A/B/A batch drifted: control samples 7.985/7.757 s, candidate 7.610/7.484/7.395 s, and restored control 7.431/7.222 s. That batch alone does not establish a cache benefit. Its restored-control group was resumed after the host benchmark command was interrupted; the partial launch is excluded.

Two further pairs reverse the order. Each condition has its own excluded warm-up and one measured launch, with original-tablet restoration between conditions:

| Order | Original | Cache candidate | Reveal reduction |
| --- | ---: | ---: | ---: |
| Original → candidate | 7.857 s | 7.470 s | 0.387 s |
| Candidate → original | 7.826 s | 7.636 s | 0.190 s |

The pooled paired medians are 7.842 s original and 7.553 s candidate, a 0.289 s (3.7%) reduction. Last-widget readiness also improves in both pairs: 6.332 → 5.925 s and 6.287 → 6.021 s. These are small samples from one device, supporting a modest improvement rather than a broad performance guarantee. The original batch's drift is retained here rather than folded into a misleading single median.

## Validation

The existing collector/readiness tests pass, along with a new two-process cache check using the packaged Startup singleton and Agents backend. It verifies that readiness still gates refresh and that the second process loads Startup from a cacheable local URL without a cache error. The test fails against the parent payload. The host's newer Quickshell recognizes an additional Omarchy load pragma, so the cache-specific fixture omits that pragma to match the pinned Android runtime, which does not implement it. These QML tests skip on CI runners without Quickshell.

Payload packaging, desktop-index and widget lifecycle tests, app lint and Android unit tests pass. All benchmark launches load the 14 configured widget components and instances and create 11 services. Every configured widget instance is ready before desktop reveal. Native command behavior and the agent-refresh scheduling policy are retained.

Reviewed a startup recording and screenshots of the complete bar, menu, network panel and plugin reload. No visible change: this patch changes module source URLs and caching, not layout or reveal policy. The existing keyboard/terminal resize redraw remains observable. Original tablet sources (319 files) and user configuration (633 files) were restored and verified byte-for-byte, including modes.

Raw diagnostics, timing groups, source snapshots and restoration records are kept locally in `omdroid-shell-profile/cache-startup-fix/`. Private device captures and configuration backups are not committed.
