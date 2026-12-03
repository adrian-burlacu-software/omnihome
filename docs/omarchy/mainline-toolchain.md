# Android toolchain and dependency update

The catch-up changes the embedded X11 module from its former `app` layout to
upstream `lorie`, and updates the embedded terminal modules. Their build files
require the newer Android plugin APIs. The parent therefore moves Gradle
8.11.1 to 9.5.0, AGP to 9.3.3, and Kotlin to AGP’s built-in 2.4.21 integration;
Java remains 17. All Android subprojects use compileSdk 37.2. The parent keeps
its NDK 27.2.12479018; X11 uses NDK 29. Target SDK remains 35 and minimum SDK 31.
This is a coordinated toolchain update, not an incidental consequence of the
rootfs changes. AGENTS.md records these requirements, the current module
layout and the distinction between host tests and a bootable APK.

The merge of current main preserves versionCode 32 / versionName
0.0.32-alpha (standalone Omdroid Agent keeps versionCode 39 / 0.1.10-alpha) and both `omdroid` and `tensorfold` product flavors. This feature
branch does not allocate a release version. `:app:lintDebug` checks both flavors;
`:app:test` currently exposes debug unit tests only, so stale release XML is
not evidence of release validation.

The submodule changes have their own upstream reviews:

- [Embedded terminal update](https://github.com/zweck/termux-app/pull/1),
  pinned at `c8e3f7a8fa531399e34d6579d58120b6a361f4e1`.
- [Embedded X11 update and IME coalescing](https://github.com/zweck/termux-x11/pull/2),
  pinned at `a05b4ed810634b68e8c619fe3f1be9714b38e68c`.

Both exact commits were fetched successfully from empty repositories using
only the upstream `zweck` URLs. `.gitmodules` retains those upstream URLs and
`phoshdroid-integration` branch names. The commits are available through the
upstream reviews, but **maintainer review and landing on the upstream branches
remain required before merging the parent PR**. Recheck the pins if those
reviews are rebased or squashed. No personal fork is the permanent dependency.

Before the RC3/main refresh, host validation passed for both application flavors
(554 tests each, one skip each), X11 (54 tests, including the 20 IME policy
tests), and the terminal emulator (145 tests), with no failures or errors.
Both flavors passed lint. These checks do not validate a standalone X11 or
Termux APK, nor replace physical IME checks for the latest X11 lifecycle port.

TensorFold uses the selected guest root and separately versioned host runtime.
It refuses an old or unconfirmed root before writing an overlay or preparing
models. Fresh and confirmed compatible roots are supported. An old standalone
TensorFold installation does not yet have its own migration UI; it fails closed
with an update message. The standalone package has separate app storage, so
the desktop launcher cannot migrate its guest. A dedicated standalone migration flow remains
follow-up work; an incompatible standalone guest is not silently modified.
The prior RC2 Agent APK passes first-download extraction, exact image stamping,
complete model download and native Python/TLS/Vulkan/root-broker checks on
Android. A second fresh install starts the real engine and proxy on Adreno
730 and returns `OK` for a bounded synthetic completion. The fresh test app is
removed afterward, with reference APK, fresh desktop readiness and all 634
original configuration hashes verified.

The first standalone Agent device test exposed a startup crash before its
activity opened: the shared X11 library tried to create a context for the
build's default desktop package. `LorieApp` now uses the installed application's
identity, keeping each flavor's preferences private. A real application-startup
regression fails with the original `NameNotFoundException` and passes with the
fix. Parent CI now runs both embedded-module test suites explicitly.
