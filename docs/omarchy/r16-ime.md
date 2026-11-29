# Round 16 — the keyboard follows text focus, and the desk makes room for it

The soft keyboard now comes up when a text field takes focus, goes away when it loses it,
shrinks the desktop instead of covering it, and the shell's own panels move with it. This
round is also the first time the accessibility and cursor sources have been carried through
to a released build, and the first time the *shape* of each stage has been measured on
hardware rather than inferred.

## What changed

| area | change | PR |
|---|---|---|
| fit rule | a background layer larger than the monitor is a crop, not a stale layout; only a smaller one is stale | #41 |
| shell grace | a layer mismatch gets its own 5 s grace, so a keyboard toggle no longer kills the shell ~2 s after every dismissal | #41 |
| guest latency | both the watcher and `fit-x11.py` block in `select()` on the X socket (root-only `StructureNotifyMask`) instead of sleeping 250 ms, and tick at 50 ms for 2 s after a change | #43 |
| host latency | the surface resizes at the **start** of the IME inset animation (`onPrepare`, end-state inset) rather than after it settles | #44 |
| shell geometry | a soft monitor relayout (`arrange()` + `arrangeLayersForMonitor()`) so layer surfaces follow a resize; Quickshell reflows without a restart | #46 |
| accessibility | AT-SPI watcher, bus activation and env in `start.sh`, host two-file rule, `src=a11y` in the log | #38 |
| X11 coverage | a Hyprland cursor-shape plugin writes a third focus record; the host reads all three | #45 |
| Brave | Brave starts under proot from its own flags file, applied by the session hook; a `trailing()` bug that grew both flags files every session is fixed | #42 |

## Measured on the fold (Android 17)

A synthetic focus record, so every stage is timestamped by the same kernel clock:

```
08:27:51.229  host: focus=1 src=im hint=7 action=SHOW
08:27:51.362  host: ime-resize bottom=1158 surface=1362 container=2520 src=anim-start
08:27:51.431  guest: monitor 1080x1362, logical 540x681, layers background=540x1206
```

| stage | before this round | after |
|---|---|---|
| resize applied | 176 ms (after the animation) | 133 ms (at its start) |
| desk ready | 232 ms | 202 ms |
| shell restart on toggle | once per dismissal | none |
| shell panels on the shrunk screen | cropped off the bottom | laid out for the monitor (~70 ms) |

With the keyboard up the log reads `layers background=540x681 bar=540x44` against a
`540x681` logical screen — the layer matches the monitor instead of being cropped.

## Gates

`:app:test` 630 tests, 0 failures, 2 skipped (debug and release); `:termux-x11-app:testDebugUnitTest`
13 tests; `:app:lintDebug` 0 errors, 38 warnings; `:app:assembleDebug` PASS. Guest harnesses:
`watch-bgfit-test.py` PASS, `watch-fast-refit-test.py` 5/5 (1/5 on the previous tree),
`watch-relayout-test.py` 5/5.

## Not verified in this round

- **No X11 app has flipped the cursor record.** The plugin loads against the image's own
  Hyprland (`12 theme hashes`) and its record sits at `0`; both attempts to drive it launched
  Chromium into the wrong X server (`:0` is Xlorie, outside the session; `:1` refused a
  connection), so the sensor's behaviour for X11 clients is unproven.
- **Accessibility coverage of Chromium and Brave.** The a11y source produced `src=both` once on
  the fold, which proves the chain (bus, registry, watcher, record, host) is live, but not which
  apps it covers.
- **Rotation, fold/unfold geometry, desktop UI mode and an external docked display** were not
  exercised against the new relayout. The mechanism is the same one that fixed the keyboard;
  that is reasoning, not evidence.
- No fresh image repack (`package-omarchy-rootfs.sh`) was run this round: the installed APK
  synced the overlay through `GuestOverlay`.

## Reports

- `r16-refit.md` — the `select()` refit and its harness.
- `r16-animation.md` — the animation-start resize and its policy tests.
- `r16-cursor-sensor.md` — the cursor-shape plugin, its build and its ABI pin.
- `r16-shell-monitor.md` — why Hyprland skips `arrange()` on a soft state event, and the relayout.
