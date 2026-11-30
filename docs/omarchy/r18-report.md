# R18 — desk mode, wallpapers, palette terminal, key filter, scroll, and a 6 s faster start

Round 18 closes five defects the owner hit in daily use and takes a measured ~6 s out of the start
path. Everything below is device-verified unless it says otherwise.

## What changed

| Area | Change | Evidence |
|---|---|---|
| Desk mode | `desk = docked \|\| (keyboard && mouse)` feeds `~/.config/omdroid/ui` only; display selection and scaling still follow `docked` | `desk=1 kbd=1 mouse=1`, `ui=desktop`, `omarchy-bar`/`omarchy-dock`/`omarchy-background` layers present, no `omamobile-*`; owner confirmed both directions |
| Desk mode input rule | A keyboard case reports as a **built-in** device (`Xiaomi Keyboard`, `external=false`), so the first rule's `isExternal` gate rejected the exact hardware it was written for; dropped. `!virtual && ALPHABETIC` still excludes the IME and gpio/pmcu keys | device input table |
| Switch debounce | 2 s stability window on input events; cold start and display changes stay immediate | three switches in 53 s (11.6 s, 7.1 s, 23.4 s) became one |
| Wallpapers | 4.6.0-rc1's themes ship no `backgrounds/`, leaving the theme dir empty and `current/background` dangling; the image now carries the bundle's eight originals plus `omdroid-backgrounds.sh`, which repairs a dangling link and never touches a resolving one | 8 files on device, `current/background` → `3-sunset-lake.webp`, resolving |
| Command palette terminal | `MenuModel.js`'s `GUARD_READERS` runs `omarchy-default-terminal` bare to answer its `checked:` rows. With no `xdg-terminals.list` that falls back to `xdg-terminal-exec --print-id`, and **our** shim treated an unknown option as a launch, so every palette evaluation spawned `foot`. Fixed in two layers: a query stub over `/usr/local/bin/omarchy-default-terminal`, and the shim now answers the reference implementation's `--print-*` options | shipped stub answers `foot`, `xdg-terminal-exec --print-id` → `foot.desktop`, palette retest: owner confirmed |
| SUPER + Left/Right | The accessibility key filter was **never** on: 150 s of pressing them showed 0 enables, 46 disables in bursts, 0 keycodes. It enabled only on `MainActivity.hasWindowFocus()`, never true for this surface, and re-posted the 120 s disable on every recheck | `KeyFilterPolicy` + real window bookkeeping; 17 tests |
| Two-finger scroll | A hardware touchpad answers a two-finger swipe with a synthetic `SOURCE_MOUSE` stream carrying `CLASSIFICATION_TWO_FINGER_SWIPE`, not `ACTION_SCROLL`, so the old gates turned it into cursor moves | accepted `SOURCE_TOUCHPAD` and the swipe classification; on `main` for this build |
| Start path | The `complete` hook cache never hit: `omdroid-ui.sh` and `complete/omdroid-hypr-block.py` both rewrote their blocks in `looknfeel.lua` on every mobile boot, changing its hash. Both now edit in place; the cache stores a v2 snapshot and names differing entries on a miss; `omdroid-ui.sh` gained its own state cache; the app probes the X socket instead of sleeping 500 ms and stops hashing unchanged overlay files | `complete` hook **4.36 s → 131-138 ms**; `omdroid-ui.sh` cache hit |

## Numbers

Cold start, 0.0.26, measured by the R18 audit (`r18-performance-audit.md`): **21.9 s** — app 2.75 s,
`start.sh` 5.95 s, Hyprland + shell 13.2 s. The 12 s figure quoted in earlier rounds is the same build
with a `complete` cache hit and a warm QML cache. The `complete` and `omdroid-ui.sh` fixes remove about
**5.5 s** of the start-path half on the next boot.

Idle CPU: **13.8 % of one core** (Hyprland 4.0, proot's tracer 3.8, app + Xlorie 2.5, cage 1.9).
`vfr false` paces frames at the panel's 120 Hz; this is the next performance target, with the
per-UI-mode plugin index and a shell that does not restart for a mode change.

## Verified on the tablet

- The shipped palette stub: `/usr/local/bin/omarchy-default-terminal` → the query stub, bare call
  prints `foot`, rc 0; `xdg-terminal-exec --print-id` prints `foot.desktop`.
- The shipped wallpapers: eight files, link resolving.
- Desk mode in both directions, with the desktop layer set and no mobile layers.
- `probe.sh` VERDICT: PASS on the installed build.

## Not verified

- Perceptually: two-finger scroll and SUPER+arrow tiling need the owner's hands on the new build; the
  code and its tests are in, the gesture itself has not been exercised since the fix.
- The frame-pacing / idle-CPU work, the per-mode plugin index and a non-restarting shell — not started.
- Whether `#51`'s desktop payload swap and rollback work when a payload genuinely differs (unchanged
  from R17).
