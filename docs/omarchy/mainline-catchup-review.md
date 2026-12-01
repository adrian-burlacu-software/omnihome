# Mainline catch-up: draft review checkpoint

Updated 2026-11-30. This is the current tested development checkpoint, not a
release candidate. Keep the PR in draft. The user explicitly deferred the
cursor-plugin fix; its experimental code and binary are not included.

## What changes

The frozen Android guest moves to a locked, signed full package transaction
with 655 packages (654 official packages plus the owned Android graphics
runtime). The selected Omarchy source is `fa3c833238fa55042d6f10a4d59d33d51aea6381`.
The cohort includes Qt 6.12.1, current Quickshell, FFmpeg 9.1, mpv 0.42,
VapourSynth R81, Hyprland 0.57.2, aquamarine 0.16, and Android Mesa 27/LLVM 23.

The graphics package records its library requirements in pacman. Its Android
KGSL/nested-display adaptations remain necessary; compatible official library
upgrades are allowed through SONAME dependencies. Libraries without suitable
SONAME metadata have explicit current-version rebuild requirements. These are
not reasons to keep the older frozen versions.

The Termux prefix and native executable closure are locked and updated, and
embedded Termux sources and Android build dependencies are refreshed. Production
PRoot is updated with tested proc-root/chroot path fixes. PRoot-next was rejected
after Android signal, UID and path-compatibility failures. Android targetSDK stays
35 pending a separately validated behavior change; compileSDK is 37.2.

Existing incompatible guests are copied to distinct sibling roots before
replacement. Signature, checksum, package-policy and dependency validation run
before publication. Launcher, service, dock and document provider share root
selection. Actual desktop readiness confirms the new root. A required Android
restart closes document handles held by other apps before migration. The old
root remains recoverable; failed updates are not silently retried.

Stock desktop defaults move to Folio/current GTK/browser settings with explicit
preservation of customized files, links, modes and package protection. Browser
window composition uses software while FD730 WebGL remains hardware-backed.
The candidate also fixes portal activation order, transient shell-layer recovery,
Settings return, mode-000 reset traversal, and repeated mobile setup-cache churn.

86 additional eligible default packages and two font/JACK provider transitions
were tested in a separate 869-package guest. Those optional applications are not
all included in the 655-package image or claimed to work on Android.

## Regression assessment against Omdroid

The reference was refreshed to Omdroid main
`7736d666499d32e5aab42bbd678c379977506348` during draft preparation. This candidate
predates several fixes on that branch. Passing its existing tests does not prove
those missing fixes are preserved. Reconcile these before merging:

| Existing mainline fix | Candidate checkpoint | Required follow-up |
|---|---|---|
| X11 hardware touchpad two-finger wheel routing (`87e9b93` in termux-x11) | Missing from the selected embedded commit | Port to the newer upstream X11 layout and run policy/device tests |
| Keep key filtering active with the desktop surface (`8214e9c` in termux-x11) | Missing from the selected embedded commit | Preserve active-surface behavior and test preferences/focus transitions |
| Keyboard/pointer-driven desktop UI, including built-in keyboard cases (`fe1d95e`, `a86c0d7`) | InputManager listener and selection changes absent | Integrate with shared migrated-root selection; verify input-only changes retain the session |
| Missing/dangling wallpaper recovery (`40dccb2`) | New recovery helper/fallback assets absent | Carry forward while preserving custom backgrounds |
| Query-safe terminal and command-palette handling (`50c6b59`) | Updated query shim absent | Reconcile against the newer Omarchy menu and test that queries do not launch terminals |
| Chromium menu sandbox flags (`a34d232`) | Candidate stock defaults contain the flags, but the managed helper lacks main's added lines | Verify preservation/custom-config paths; stock browser success does not prove every menu path |
| New start-path optimizations (`37b2323`, `268da74`, `42d39f4`) | Independent mobile block-order fix exists; new caches/socket checks are not integrated | Reconcile implementations and remeasure; do not overwrite either cache's preservation guarantees |
| New upstream CI/security workflows | Branch predates the additional coverage | Preserve these when reconciling main |

Existing Android controls, timezone/rotation policy, scale preservation, sharing,
audio state and IME focus logic have passing source-level regression checks.
That is narrower than complete device coverage. APK32 passed GTK/PRoot/browser
and application checks; APK36 passed actual Android text clipboard transfer and
GTK/Qt native Wayland focus/input. Docking, touchpad gestures, actual IME
composition/keyboard visibility, audio audibility and radio join/pair behavior
still need the full upgraded-stack device checks.

## Deferred defects

- **X11 display routing.** The inherited stock `looknfeel.lua` sets
  `DISPLAY=:0`, selecting the outer Android X server instead of Hyprland's
  XWayland server. Qt X11 rendered outside Hyprland in test36d. A preservation-safe
  config migration has not been implemented. Do not hardcode `:1`: test36e's
  detected XWayland server was `:2`.
- **cursor-plugin SHM bounds, deferred by the user.** Routing only the
  synthetic Qt fixture to XWayland caused Hyprland SIGSEGV in
  `CursorHashTable::classify_buffer`. `beginDataPtr()` returns total mapped bytes
  as its third member; the plugin incorrectly uses that value as row stride.
  Current Hyprland provides the row stride through `shm().stride`. An isolated
  AddressSanitizer reproducer confirms an out-of-bounds read. The same faulty
  source exists in Omdroid v0.0.25, so this is not established as a newly introduced
  upgrade regression. The proposed fix passed host bounds tests and ARM build/
  self-tests, but was set aside before device validation. No fixed binary is
  packaged. Earlier pure state-machine/plugin-load checks did not exercise this
  mapping boundary.

## Validation scope

Draft-preparation lint and existing tests pass: 411 app tests (one existing skip),
145 terminal-emulator tests, and 13 embedded X11 tests. All 28 guest commands
in this branch's CI workflow pass; two required rerunning with Unix-socket access
after sandbox permission failures. This does not include the missing tests on
newer Omdroid main. The CI pipeline does not build the large APK or prove a boot.

| Artifact/test | Evidence established | Limits |
|---|---|---|
| APK36 | Android ClipboardManager ↔ Wayland Unicode/multiline; GTK and Qt 6.12.1 Wayland paste/key input and normal/password/button focus | Actual IME composition/visibility untested; XWayland crashes as above |
| APK36 mobile startup | Same-guest ABBA mean 19.774 → 17.546 s; complete hook 1.576 → 0.365 s | About 1.2 s directly attributable; remaining observed difference not credited without more samples; not an old/new full-stack comparison |
| APK32 integrated suite | GTK settings/render/close, PRoot lifecycle/root paths, browser WebGL1/2 and close, terminal/Omaview/app checks; stable shell PID | Earlier artifact than APK36 |
| APK25 fresh install | Isolated extraction and desktop, browser first-page WebGL and titlebar close | Latest image/overlay still needs final fresh-install validation |
| APK24 normal migration | Signed 556 → 655 upgrade after real boot boundary; confirmed desktop, preserved documents/autostarts and unchanged source home/package DB; subsequent relaunch | Latest bundle/host needs final lifecycle test |
| Host migration fixtures | Protected packages/providers, user files/ELFs and staged failure recovery | Not a substitute for Android cancellation/reset/document-handle tests |

APK36 SHA256:
`b4b7b1d2a5676f56435f399e3a1f39df5a12b58e4b1f29c105719edd4e3ba18a`.
It is an isolated test-distro APK, not a distribution build. Normal migration24
took 578.155 s through readiness (556.645 s migration + 21.510 s launch).
After the final test36e failure, the exact reference APK and original text
clipboard were restored; all 634 checked original config files were unchanged.

## Review order and remaining gates

1. **Source reconciliation:** reconcile Omdroid main and the missing fixes above first. This is
   the next tracker item after the explicitly deferred cursor work.
2. Review the package/source locks and Android adaptations; see
   [graphics build](../../rootfs/graphics-runtime/README.md),
   [PRoot build](../../rootfs/proot-runtime/README.md), and
   [migration design](../../rootfs/guest-update/README.md).
3. Complete Android Cancel/retry, persisted document-URI saves across migration,
   and disposable factory-reset/recovery. A new tablet restart/reset approval
   remains pending; neither prior consumed approval is reusable.
4. Validate final fresh extraction and normal migration on the same final source
   and package cohort. Complete the remaining input/dock/storage/audio/radio gates.
5. Revisit deferred the XWayland routing and cursor bounds defects before claiming XWayland support is validated.
6. Review signing/distribution inputs and controlled full-stack startup results
   before considering release readiness.

Large generated rootfs/bootstrap/desktop/update archives and local signing keys
are not in Git. Rebuild with the documented package/image tools and reviewed
signed graphics inputs. Checked-in manifests identify the tested local inputs;
they do not distribute the local review APK or authorize a production signing
key. Raw tablet traces, clipboard contents and user configuration are not
published with this draft.

The draft pins the tested embedded commits in the author's public forks:
Termux app `c8e3f7a8fa531399e34d6579d58120b6a361f4e1` and Termux X11
`4a91296255e9c4c1ad6e2d5030a9bb00cb540e23`, branch
`feat/omdroid-mainline-catchup` in each. These remain review branches; no embedded
upstream PR or release is implied. Restore project-owned URLs after the reviewed
integration commits are available there.

The published embedded commits change only author/committer email metadata from
the originally tested local commits; Git tree identity was verified. No source
change or new device validation is implied by these new commit IDs.
