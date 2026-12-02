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

The merge of current main preserves versionCode 30 / versionName
0.0.30-alpha (standalone TensorFold keeps 0.1.1-alpha) and both `omdroid` and `tensorfold` product flavors. This feature
branch does not allocate a release version. `:app:lintDebug` checks both flavors;
`:app:test` currently exposes debug unit tests only, so stale release XML is
not evidence of release validation.

The submodule changes have their own upstream reviews:

- [Embedded terminal update](https://github.com/zweck/termux-app/pull/1),
  pinned at `c8e3f7a8fa531399e34d6579d58120b6a361f4e1`.
- [Embedded X11 update and IME coalescing](https://github.com/zweck/termux-x11/pull/2),
  pinned at `dd04118cde459f2d6f3a3f805f640c344f6e08f1`.

Both exact commits were fetched successfully from empty repositories using
only the upstream `zweck` URLs. `.gitmodules` retains those upstream URLs and
`phoshdroid-integration` branch names. The commits are available through the
upstream reviews, but **maintainer review and landing on the upstream branches
remain required before merging the parent PR**. Recheck the pins if those
reviews are rebased or squashed. No personal fork is the permanent dependency.

After merging main, host validation passed for both application flavors
(498 tests each, one skip each), X11 (53 tests, including the 20 IME policy
tests), and the terminal emulator (145 tests), with no failures or errors.
Both flavors passed lint. These checks do not validate a standalone X11 or
Termux APK, nor replace physical IME checks for the latest X11 lifecycle port.

TensorFold uses the selected guest root and separately versioned host runtime.
It refuses an old or unconfirmed root before writing an overlay or preparing
models. Fresh and confirmed compatible roots are supported. An old standalone
TensorFold installation does not yet have its own migration UI; it fails closed
with an update message. Desktop migration must be completed in Omdroid where
available. Headless startup after this reconciliation still needs device
validation; the earlier desktop evidence does not cover it.
