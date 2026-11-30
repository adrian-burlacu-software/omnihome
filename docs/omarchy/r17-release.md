# Round 17 — what 0.0.26-alpha carries

Eleven pull requests landed between v0.0.25-alpha and this release. Most of them come from the
startup-cost work: the desktop is now a different upstream tree, and the session reaches its first
frame sooner. This report records what each change is, what was measured, and what still is not
proven.

## The desktop moves to Omarchy 4.6.0-rc1

`#51` pins the desktop to Omarchy 4.6.0-rc1 (`745271cc`) and makes an **APK update replace
`/usr/share/omarchy`** without repacking the whole image: the payload rides in the APK as
`assets/desktop.bin`, is staged and checksum-verified, swapped in with a journal, and committed only
once the ready marker arrives. If the marker never comes the previous tree is restored and that
payload's id is remembered as rejected, so it is not retried.

Note on versions: the guest's `/usr/share/omarchy/version` reads `4.0.0.alpha`. That is upstream's
own file at `745271cc`, not a regression — `4.6.0-rc1` is the label in `rootfs/desktop.lock.json`.

## Startup

- `#52` stops repeating setup the guest does not need: the persistent compat step is cached,
  unchanged overlay members are not decompressed again, and the desktop's JSON and Lua rewrites are
  skipped when nothing changed. The image also stopped carrying 47 MB of superseded payload.
- `#53` defers the Agents widget's 23 provider collectors until the desktop is revealed and caps
  PRoot sessions at two: **10.9 s → 7.5 s** to reveal on the tablet.
- `#54` loads bar-widget components on demand (23 → 14 module loads). Deliberately **no latency
  claim**: 7.750 s against 7.766 s.
- `#55` lets the shell import shared QML modules from their installed paths, so Qt can disk-cache
  them: **−0.39 s** and **−0.19 s** on two runs.
- `#56` reuses the launcher's resolved wallpaper path instead of resolving it twice: **54 ms** and
  **113 ms** with a gallery open.
- `#57` upgrades VapourSynth `77-2` to the official signed `81-1`, removing a Python lookup from
  every login shell.

## Shared storage

`#59` documents both directions in the README — Android to desktop through `~/Phone`, `/sdcard` and
the `Omdroid Phone` bookmark, and the desktop to Android through `OmdroidDocumentsProvider` — with
the `r13` status row built from on-device evidence (`manage_external_storage granted=1`,
`MANAGE_EXTERNAL_STORAGE: allow`, `share: mode=auto all-files=true -> bind=true`, the live proot
command line carrying `/sdcard:/home/omarchy/Phone`, and the bookmark being added).

## Gates in CI

- `#58` adds `security.yml`: gitleaks 8.30.1, pinned and checksum-verified, over every commit on
  pull requests, pushes to `main`, weekly, and on demand. The baseline over 447 commits produced one
  finding — a published SHA-256 tarball digest — which is allowlisted with its reason. No credential
  has ever been committed. The dependency-submission job was removed rather than shipped red: the
  repository sets `default_workflow_permissions=read`, so a job's `contents: write` is capped; the
  workflow names the two settings that would let it return.
- `#60` runs the guest script harnesses on every pull request (`guest-scripts`, about a minute):
  `session-env`, `complete-hook`, `share-hook`, and the four watcher tests through
  `run-guest-tests.sh`. The harnesses are hermetic — `watch-bgfit-test.py` had to have `signature()`
  stubbed before it would pass on a runner with no compositor, which is also how the current
  hermeticity is proven.

## Browsers

`#61` writes the same three proot sandbox flags into Chromium's user flags file that Brave's script
already wrote there (`--no-sandbox`, `--disable-dev-shm-usage`, `--password-store=basic`). The
launcher in `/usr/local/bin` carries them, but a desktop entry runs `Exec=/usr/bin/chromium` by
absolute path and cannot be shadowed from that link, so the flags file is the channel that reaches
every launch path.

## Not verified

- The desktop swap path of `#51` has not been exercised on a device: the image that was installed
  already carried 4.6.0-rc1, so nothing needed swapping. A payload that is *replaced* by a later APK
  is still untested.
- A menu-launched Chromium on a device after `#61`. A bare `/usr/bin/chromium --headless` did not
  reproduce the SUID-sandbox abort on the tablet either, so the visible symptom is unproven.
- Rotation, fold/unfold, desktop UI mode and docked external displays against round 16's relayout.
- Two-finger scroll on a hardware touchpad: it is **not in this release**. The fix exists on
  `fix/touchpad-scroll` (an `OmdroidInput` log line plus `SOURCE_TOUCHPAD` and
  `CLASSIFICATION_TWO_FINGER_SWIPE` handling) but the device answer has not come back yet.
- Theme backgrounds: at `745271cc` upstream ships no wallpaper images at all — a theme directory
  holds `colors.toml`, previews and editor configs — so the theme picker's "background is not
  available" is truthful, not a packaging fault. Shipping a wallpaper set is an open decision.
