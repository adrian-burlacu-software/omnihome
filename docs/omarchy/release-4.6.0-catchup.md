# Omarchy 4.6.0 final catch-up

Updated 2026-12-04. This updates PR #71 from RC3 to the final Omarchy release
and reconciles Omdroid main through `2abf5b2`. Desktop `0.0.37-alpha` (37)
and Agent `0.1.12-alpha` (41) retain main's versions; this is not an Omdroid
release or a release-signing operation.

## Release inputs and adaptations

The annotated upstream `v4.6.0` tag resolves to
`1b37ae97a9c2f52ed8ad156182f6b6505175d10e`. The source archive SHA-256 is
`f65bb176e97f19a16b51baef2befc68c68a13b76008497997e8d6aab8eb81bdc`.
`rootfs/desktop.lock.json` records that commit, archive and source timestamp.

All eight Android/startup patches apply to the final source. Two were adapted:

- The CLI router still resolves Omdroid's launcher symlink while preserving
  upstream discovery of commands installed in the system binary directory.
- Built-in bar widgets use upstream's effective configuration snapshot, so a
  configuration change is visible before the QML binding refreshes. Custom
  bars retain the full component catalogue. Regression checks exercise stale
  bindings, newly placed widgets, pending loads, removal and custom bars.

The final source also carries upstream weather-unit fixes, agent-usage changes
and desktop fixes. The newly added Secure Boot, AMD and Xbox packages are
native hardware/boot support; Android does not run those host migrations or
install those hardware packages.

## Stable signed package set

The lock now uses `pkgs.omarchy.org/stable/aarch64` and
`arm-stable-mirror.omarchy.org/aarch64/{core,extra}`. Repository databases,
package archives, signatures and exact dependencies are frozen together.
The core/extra database hashes match the RC3 snapshot; the Omarchy database
advances. Five of the 655 official package archives change:

| Package | RC3 lock | Final lock |
| --- | --- | --- |
| alsa-ucm-conf | 1.2.16.1.r45.gd260eed-10 | 1.2.16.1.r45.gd260eed-11 |
| expat | 2.10.0-1 | 2.11.0-1 |
| folio | 0.8.1-1 | 0.8.4-1 |
| omarchy-keyring | 20251027-1 | 20261203-1 |
| omasnap | 1.26.3-3 | 1.27.0-1 |

The owned Android graphics package remains `20261202-2`, for 656 total
packages. Expat still supplies its required `libexpat.so=1-64`; no graphics
dependency with an exact-version requirement changes. The new package target
and migration bundle identities are generated with the images, so an installed
RC3 guest requires the normal staged package migration before adopting the
new desktop. A source-version edit alone cannot bypass that check.

## Main reconciliation

Main's llama.cpp backend, Unix-socket transport, model catalogue and asset gate
are retained. Both the model selection and engine selection file are written
under `GuestRuntimeAccess.withWritableRoot` into the selected confirmed guest.
The runtime mutation gate, installed-root preservation, IME bridge and both
native executable-mode repairs remain intact.

The new asset gate's former 50 MB bootstrap floor rejected this branch's
legitimate 22 MB compressed prefix. Its floor is now 20 MB, with exact byte
count and SHA-256 validation against `host-prefix.properties`. The signed
migration archive receives the same check against `guest-update.properties`.
Desktop payload checks and the Agent image verifier remain enabled.

## Dependency recheck

Both dependencies are still open and required as of this update:

| Dependency | Parent pin | Upstream integration branch |
| --- | --- | --- |
| [termux-app #1](https://github.com/zweck/termux-app/pull/1) | `c8e3f7a8fa531399e34d6579d58120b6a361f4e1` | `3e3b93a5b004dc366a5496926474221e1147f634` |
| [termux-x11 #2](https://github.com/zweck/termux-x11/pull/2) | `10bbe3b32720c378a54524b1b7af751066c92ca3` | `8f0f02e68f60fa881a4e9d20789596906e79c137` |

Omdroid main still pins the old integration commits. The terminal update
provides the current embedded modules and AGP 9 build compatibility. The old
X11 tree has `app/`, not the required `lorie/` layout, and lacks both
`CmdEntryPoint.startEmbedded` and the `ImeEditSink` composition interface.
Omarchy 4.6.0 does not supply these Android interfaces. Land both dependency
PRs before #71, and recheck gitlinks if they are squashed or rebased.

## Validation scope

- Both flavors pass lint and 623 unit tests each (one conditional skip per
  flavor). X11 passes 63 tests; the terminal emulator passes 145.
- Both debug APK assemblies pass with the complete rebuilt images and the
  asset/image verifiers enabled. Every packaged asset matches its rebuilt
  source, and all 154 overlay-manifest entries verify in each APK.

- The desktop payload builds twice with identical bytes and SHA-256
  `7d738e87fae0fe20e9a11feeeb85d00a29d857141091a6e9d1c3a068dcee85ec`.
- Both production image builds complete the signed 656-package transaction.
  The full archive contains the exact final source, runtime target and all
  locked versions. Agent pruning and its image verifier pass.
- All guest/integration commands used by CI pass, including the 15 guest
  harnesses, cursor ASan/UBSan checks and accessibility D-Bus startup. The
  pinned Quickshell scanner harness passes. The packaged CLI, current-config
  bar regression and upstream weather/bar tests pass.
- The llama.cpp integration suite passes 23 tests with its optional real-model
  test skipped. Its fixture now follows the private Python environment instead
  of allowing a newly created real venv to bypass the recording shim; it
  explicitly verifies which interpreter starts the proxy.
- The asset gate accepts the rebuilt desktop. Negative controls change one
  staged bootstrap byte and remove the staged migration manifest: both are
  rejected, then clean staging passes again.

| Image | SHA-256 |
| --- | --- |
| Desktop | `b11b6f7c294d82e5adeae8654654fec01e5cb5d3e46ec17db38211815775d9b6` |
| Agent | `b01247639ce0ab3d6cc432e170fe492defd9973398dbe6d0e249480432731ce7` |

The runtime target is
`13d85b9d3228e8ddfc683377f0c248b2802907ac77bcddd9c4e2fa88f46ac115`.
Both image builds generate the same migration bundle, cohort
`e060e54e38479f09ae33ba384188ce398b4afa4076a6e64d80a90de829941d7d`,
archive SHA-256 `f117795d2e3398362455945e9b38974b10d78b9152ed02f989b0b53ca42102b2`.

Prior RC3 device tests in [the review report](mainline-catchup-review.md) and
[IME report](ime-bridge-validation.md) retain their original artifact identity.
They do not establish Android device validation of this final-release build.

No final-release APK has been installed on Android in this update. Device
migration, rendering, IME and inference checks remain release validation;
local package transactions and build checks do not substitute for those runs.

Local APK identities (debug builds, not release artifacts):

| Flavor | Bytes | SHA-256 |
| --- | ---: | --- |
| omdroid | 1201461223 | `b1f126fbf6fddcacdae7ecfbb983830ddfda870a4555d36e8f6af70744b59ea6` |
| tensorfold | 516665737 | `8e8cae16246a40282c3e6b5dc80743c81e55df6cb328a7a0241583bad2d88a24` |
