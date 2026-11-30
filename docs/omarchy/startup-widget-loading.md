# Load bar-widget implementations on demand

The built-in bar instantiates only configured slots, but its catalogue previously compiled a QML component for every enabled widget. On the test tablet this loaded 23 widget components for a layout containing 14 widgets. Catalogue metadata does not require those unused implementations.

Under PRoot with the built-in bar selected, unplaced widgets now register their manifest metadata with a null component. Adding a widget to the layout starts its normal asynchronous load. A separate deferred marker distinguishes these entries from loads already in flight, preserving duplicate-load prevention, stale-completion rejection, removal and plugin reload behavior. Components already loaded during the session remain reusable.

Native sessions and custom bars keep the original eager catalogue. Custom bars can instantiate arbitrary catalogue components, so their existing contract requires those components to be available. Switching to a custom bar schedules a catalogue sync. Panel and service loading is unchanged; a plugin may still provide a service or panel independently of its unused bar widget.

## Measurements

Samsung SM-X800, Android 16, Qt 6.11.2 / Quickshell 0.3.1, pinned Omarchy 4.6 rc1, software/basic renderer. All groups include the agent-refresh fix in PR #53 and use the same APK, wallpaper and settings. Each group excludes one warm-up launch. Timings use milestone logging, without a CPU sampler or child wrappers, from Activity creation until the startup cover hides.

| Group | Measured samples | Median |
| --- | --- | ---: |
| Earlier eager control | 7.967, 7.633 s | 7.800 s |
| On-demand widget components | 7.750, 7.342, 7.990 s | 7.750 s |
| Eager loading restored immediately afterward | 7.706, 7.826 s | 7.766 s |

This removes nine unused component loads, but demonstrates **no meaningful startup latency improvement**. The 16 ms difference from the adjacent restored control is far smaller than run-to-run variation. All 14 configured components finish loading before cover removal in every candidate run; no unused component is loaded afterward. The initial agent refresh still starts after cover removal and completes in every run.

The candidate's median shell-root-complete to wallpaper-request interval is 1.014 s, and request to path callback is 1.289 s. Both remain close to the eager controls. This rejects unused component loading as the main explanation for those delays; configured widgets, service initialization and PRoot contention still need separate investigation. An earlier experiment deferring the whole widget sync shifted delay to wallpaper-ready to cover removal, so it is not included in this patch.

## Validation

The focused test executes the packaged shell's actual JavaScript functions. It covers on-demand placement, immediate metadata, duplicate in-flight loads, stale completion after removal, metadata-only removal, and native/custom-bar compatibility. It fails against the parent payload because that payload immediately loads an unused component. CI runs it after deterministic desktop packaging.

On the tablet, the previously unused Elsewhen widget remains discoverable and `omarchy bar put omarchy.elsewhen --section right` adds it without restarting the shell. The component count rises from 14 to 15, with exactly one Elsewhen completion. App lint and unit tests pass. The packaged payload matches the measured candidate byte for byte.

Raw timing logs and local visual evidence are kept in `omdroid-shell-profile/widget-startup-fix/`. Private configuration backups and captures are excluded from the repository.
