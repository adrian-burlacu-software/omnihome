# Mainline catch-up: draft review checkpoint

Updated 2026-11-30. This is the current tested development checkpoint, not a
release candidate. Keep the PR in draft. The user explicitly deferred the
cursor-plugin fix; its experimental code and binary are not included.

## What changes

The frozen Android guest moves to a locked, signed full package transaction
with 656 packages (655 official packages plus the owned Android graphics
runtime). The selected Omarchy release is **4.6.0-rc2**, source
`c3bc97e5a35245fc57e81048227e214a1ca64ee5`.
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
all included in the core image or claimed to work on Android.

## RC2 update

The desktop advances 51 upstream commits from the preceding `fa3c833` pin.
The RC ARM repositories replace the earlier edge snapshot; all unchanged
packages match the RC snapshot by both version and archive checksum. Five
packages advance: alsa-ucm-conf `1.2.16.1.r45.gd260eed-10`, aquamarine
`0.16.0-1.3`, Folio `0.7.6-1`, Hyprland `0.57.2-11`, and Omawrite `0.7.9-1`.
RC2's new `maplemono-nf-cn-basic` default font is included without changing
user font selection. The Android graphics package remains `20261130-4`.

Only the startup-cover hunk of the Android runtime patch needed a rebase;
it preserves RC2's setup-cover image handoff and Omdroid's shared rendering
and portal environment. The remaining Android/performance patches apply
cleanly, including RC2's idle-priority collector work. Clipboard, dock,
Game Vibes Studio and battery changes are included in the pinned payload.

Native boot, NVIDIA, power-profile and browser-prewarm systemd migrations do
not run in the Android guest. Existing browser choices, app launchers, dock
placement and user autostarts remain preserved. This update does not claim
Android browser prewarming or native first-login provisioning. New source
commands and shell behavior are included; APK updates do not blindly replay
native home/config migrations.

### Cursor findings from RC1 to RC2

RC2 does **not** fix the deferred Omdroid cursor-plugin crash. The Omarchy
shell pointer fixes since RC1 were already in our previous `fa3c833` pin.
The official aquamarine package now deduplicates DRM plane modifiers, fixing
hardware cursors on pre-Vega AMD GPUs with Linux 7.3. That code is outside
Omdroid's nested Android display path; the owned aquamarine binary retains its
previously tested Android source. Hyprland's `-11` is a dependency rebuild
without a new source patch. Omdroid's local text-focus plugin still needs its
separate SHM length/stride repair; the XWayland routing and cursor bounds defects remain open and deferred.

Sources: [Aquamarine package change](https://github.com/omacom/omarchy-pkgs/commit/43d59acb9b5c3d59ff9cfeda4ac19e88864a728f),
[DRM modifier fix](https://github.com/hyprwm/aquamarine/commit/d2aca076f2b1938347bb42ed972b01e3e24ce5d3),
[Hyprland rebuild](https://github.com/omacom/omarchy-pkgs/commit/153dbe20789dffb73ae1760613a4c280d4f3eb5c).

## Regression assessment against Omdroid

Omdroid main `7736d666499d32e5aab42bbd678c379977506348` is now reconciled into
this draft. The source omissions are resolved; final hardware validation
remains separate. Both parent histories are retained, including the X11 fixes
ported into the newer `lorie/` module layout.

| Existing mainline fix | Reconciled behavior and regression coverage |
|---|---|
| X11 touchpad wheel routing (`87e9b93`) | Imported routing/gesture policy and tests; preserved newer coordinate transforms, batched motion and legacy finger-mouse taps |
| Active-surface key filter (`8214e9c`) | Imported lifecycle/focus policy and tests; direct input now observes the new LorieView; preferences/PiP cleanup and newer server watchdog retained |
| Keyboard/pointer-driven desktop UI (`fe1d95e`, `a86c0d7`) | InputManager listeners and built-in keyboard-case recognition retained alongside migrated-root selection |
| Wallpaper recovery (`40dccb2`) | Helper and fallback assets included in both image and APK-overlay packaging; recovery harness passes |
| Terminal query (`50c6b59`) | Query-safe shim, setup links and collector behavior retained; completeness harness passes |
| Chromium menu flags (`a34d232`) | Managed helper includes sandbox flags while stock-default preservation policy remains; browser/default suites pass |
| Start-path caches (`37b2323`, `268da74`, `42d39f4`) | Both cache test sets retained, stable managed-block ordering, socket connectability and cached overlay verification; new test proves cached executable-mode repair without hashing |
| CI/security | Guest-script job, performance tests and security workflow retained |

The older performance patches are rebased onto the newer Omarchy source, not
applied blindly. Current Omarchy's lazy built-in widgets and two-worker collector
limit remain in effect for native sessions too. Custom bars retain access to
all widget components. PRoot defers automatic agent refresh until the cover
finishes; manual and periodic refresh remain functional. Shared QML module
caching and one-use startup wallpaper handoff are retained. Actual packaged
JavaScript, collector-process and offscreen QML tests cover these behaviors.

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

RC2 checks pass: lint, 435 app tests (one existing skip), all 32 combined
guest CI commands, and focused upstream clipboard, dock, Game Vibes Studio
and battery suites. The prior reconciliation additionally passed 145 terminal
and 41 X11 tests; those host sources are unchanged by this RC2 update.
The guest command set includes nine script harnesses and the actual packaged
widget, agent-refresh and wallpaper tests. New tests cover a verified-cache mode
repair and preservation of legacy finger-mouse taps alongside classified scrolls.
The CI pipeline does not build the large APK or prove a boot.

| Artifact/test | Evidence established | Limits |
|---|---|---|
| RC2 signed host migration | Old-image fixture upgrades from 556 to 656 packages; dependency/graphics/user-ELF checks, browser/GTK defaults and user-file preservation pass | Emulated fixture; normal Android RC2 migration and lifecycle gates remain |
| APK38 RC2 fresh image | New isolated guest extracts and boots; exact 656-package/hash/provider checks, GTK, PRoot, WebGL1/2 and close, terminal, Omaview and apps pass; shell PID stable throughout | Normal Android migration/cancellation/reset and physical input gates remain; fresh launch is not a benchmark |
| APK37 reconciled build | Existing disposable guest boots; 655-package/hash/provider checks, GTK settings/render/close, PRoot, browser WebGL1/2 and close, terminal, Omaview and applications pass; shell PID remains stable | Fresh extraction, migration and physical input coverage remain separate; this launch is not a benchmark |
| APK36 | Android ClipboardManager ↔ Wayland Unicode/multiline; GTK and Qt 6.12.1 Wayland paste/key input and normal/password/button focus | Actual IME composition/visibility untested; XWayland crashes as above |
| APK36 mobile startup | Same-guest ABBA mean 19.774 → 17.546 s; complete hook 1.576 → 0.365 s | About 1.2 s directly attributable; remaining observed difference not credited without more samples; not an old/new full-stack comparison |
| APK32 integrated suite | GTK settings/render/close, PRoot lifecycle/root paths, browser WebGL1/2 and close, terminal/Omaview/app checks; stable shell PID | Earlier artifact than APK36 |
| APK25 fresh install | Isolated extraction and desktop, browser first-page WebGL and titlebar close | Latest image/overlay still needs final fresh-install validation |
| APK24 normal migration | Signed 556 → 655 upgrade after real boot boundary; confirmed desktop, preserved documents/autostarts and unchanged source home/package DB; subsequent relaunch | Latest bundle/host needs final lifecycle test |
| Host migration fixtures | Protected packages/providers, user files/ELFs and staged failure recovery | Not a substitute for Android cancellation/reset/document-handle tests |

APK38 SHA256:
`6bdae52f9e72fffe98911abc67422e87872de92abb8af988149ec888df7e65df`.
Image11 SHA256:
`45aa03dfafc3b902aae9a1507f94a3e1ee302d8da4716f756b64b315dfe85381`.
After APK38, the exact reference APK reached fresh readiness and all 634
checked original configurations were unchanged. Desktop and browser screenshots
were reviewed. This test used a new isolated guest and did not reboot the tablet.

APK37 SHA256:
`24c31fc1989d7394061eb40b390aef6e20ff856706d3e2a36ce6ab2118c9edfc`.
After APK37, the exact reference APK was restored and reached fresh readiness;
all 634 checked original configuration files were unchanged. Desktop and browser
screenshots were reviewed. No tablet reboot was performed for this reconciliation.

APK36 SHA256:
`b4b7b1d2a5676f56435f399e3a1f39df5a12b58e4b1f29c105719edd4e3ba18a`.
It is an isolated test-distro APK, not a distribution build. Normal migration24
took 578.155 s through readiness (556.645 s migration + 21.510 s launch).
After the final test36e failure, the exact reference APK and original text
clipboard were restored; all 634 checked original config files were unchanged.

## Review order and remaining gates

1. **Source reconciliation is complete.** Preserve these fixes through
   the remaining hardware and lifecycle checks; keep the PR in draft.
2. Review the package/source locks and Android adaptations; see
   [graphics build](../../rootfs/graphics-runtime/README.md),
   [PRoot build](../../rootfs/proot-runtime/README.md), and
   [migration design](../../rootfs/guest-update/README.md).
3. Complete Android Cancel/retry, persisted document-URI saves across migration,
   and disposable factory-reset/recovery. A new tablet restart/reset approval
   remains pending; neither prior consumed approval is reusable.
4. Fresh RC2 extraction is validated. Complete normal Android migration with
   the RC2 package cohort and the remaining input/dock/storage/audio/radio gates.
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
`f5e10e44e9a6d10094924be332085d99322fefd7`, branch
`feat/omdroid-mainline-catchup` in each. These remain review branches; no embedded
upstream PR or release is implied. Restore project-owned URLs after the reviewed
integration commits are available there.

The initial published embedded commits changed only private email metadata,
with identical Git trees to the tested local commits. The subsequent X11 merge
adds the newer Omdroid input fixes and is covered by the reconciliation tests.
