# Quickshell loader fast-path backport

Repeated `QmlScanner::scanDir` calls compare a `QDir` against every previously
scanned directory. For different path strings, Qt's equality operation checks
the filesystem. Omarchy's compatibility loader calls this path for every local
QML URL, multiplying those checks under PRoot.

The backport first looks for an identical path string and confirms that match
with ordinary `QDir` equality. On a miss it retains the original full lookup.
This avoids filesystem checks against unrelated directories on repeated visits,
while preserving different name filters and aliases that resolve to the same
directory. It adds no persistent cache and changes neither file hashing nor
QtQuick import rewriting.

This directory contains an **evaluation backport and build/test tooling**. It
does not change the package lock, graphics cohort, APK, or selected executable.
Activation requires the reviewed package integration described below.

## Pinned inputs and attribution

[sources.json](sources.json) records the Quickshell commit and every patch hash.
Its `distributor_revision` is an attribution reference, not a fetched or verified
build input. The builder verifies the vendored patch bytes and Quickshell commit.
Patch numbers in this directory belong only to the native runtime backport;
`rootfs/patches/omarchy/` is a separate packaged desktop patch series.

- Quickshell `2b4501a282689792b62e94f3fb30d8f512324fe6`, the source of the
  `0.3.2.r7.g2b4501a-15` package, licensed LGPL-3.0-only. See the upstream
  [license](https://github.com/quickshell-mirror/quickshell/blob/2b4501a282689792b62e94f3fb30d8f512324fe6/LICENSE).
- The first two patches are byte-for-byte copies of Omarchy's
  [QtQuick compatibility](https://github.com/omacom/omarchy-pkgs/blob/ba8cd4d884193a187bcc4f695488c78b2d8e0fa3/pkgbuilds/quickshell/load_qtquick_611.patch)
  and [layer-shell cursor](https://github.com/omacom/omarchy-pkgs/blob/ba8cd4d884193a187bcc4f695488c78b2d8e0fa3/pkgbuilds/quickshell/quickshell-layershell-cursor.patch)
  patches. They reproduce the pinned distributor behavior rather than dropping
  compatibility features to improve a benchmark.
- `0003` omits prefix-map paths from the binary's diagnostic flag listing;
  actual compiler prefix maps still remove personal source paths from assertions.
  Both measured variants include this change.
- `0004` is the directory-comparison optimization. It is the only difference
  between the measured rebuilt variants. Quickshell modifications retain its
  LGPL-3.0-only licensing.
- The ARM builds use the locked Qt 6.12.1 runtime/development files and CLI11
  2.7.2 headers, matching the distributor's build information. The CLI11 Arch
  package used locally had SHA-256
  `13dd44ef92e612b09b36f2b594651a1195b16c512d3b084d856a170b72755e8e`;
  its detached signature was verified against the Arch keyring.

## Measured native change

Measured 2026-12-02 on one tablet using the RC2 APK from the
[whole-stack comparison](../../docs/omarchy/mainline-startup-comparison.md).
Both Quickshell binaries were rebuilt with the same compiler, Release options,
Qt private ABI, distributor patches and feature set. The compatibility pragma
stayed enabled. Only `/usr/bin/quickshell` changed in the disposable guest;
the cover and icon optimizations were absent from both variants.

ABBA order, three untraced process-cold launches per block, with an excluded
warmup after every variant change. Geometry was fixed at 2800×1752, scale 2,
mobile UI and warm filesystem caches. Every launch reached the actual ready
marker, without migration or timeout fallback. Thermal status was 0 at every
before/after checkpoint.

| Variant | Handover samples (s) | Median (s) | Mean (s) |
|---|---|---:|---:|
| Rebuilt control | 20.610, 19.986, 21.245, 20.828, 20.555, 19.897 | 20.583 | 20.520 |
| Directory fast path | 12.050, 12.714, 12.740, 12.793, 13.050, 12.979 | 12.767 | 12.721 |

The observed median improvement is **7.816 s (38.0%)** in this isolated test.
This is not a claim about a released APK or other devices. The intervals do not
include first extraction, migration, an Android cold boot or icon-tap latency.

One scheduler-only Perfetto capture followed each block. All four preserved the
complete launch window without loss or overwritten/discarded buffers. The
main-shell phase is main Quickshell process birth through the real ready marker:

| Mean across two traces | Rebuilt control | Fast path |
|---|---:|---:|
| Main-shell wall time (s) | 17.466 | 8.885 |
| PRoot CPU in that interval (CPU-s) | 13.108 | 6.828 |
| Main Quickshell thread traced-stop intervals | 149952 | 47052 |

Tracing stops are a proxy for tracing activity, not an exact syscall count or
disk-I/O wait. CPU sums and wall time measure different quantities. The traces
support the reduction in work through PRoot as well as the independent untraced
handover improvement. [Per-run measurements and binary hashes](measurements.json)
retain the exact identities. The
[investigation and SQL](https://github.com/zweck/omdroid/pull/83) explain the capture
method and rejected earlier experiments.

No QML TypeError or ReferenceError appeared in either changed trace's shell log.
The post-readiness wallpaper and dock matched the expected desktop pixel-for-pixel
outside the changing status bar. This is not a physical interaction test or
coverage of arbitrary third-party plugins. The stock test-guest binary and its
mode were restored, followed by the exact reference APK and rotation settings.
All 634 original configuration hashes matched after restoration.

## Regression harness

On Linux with a C++20 compiler, CMake, Git, Qt Core and Qml development files:

```bash
python3 rootfs/quickshell-runtime/build.py --work /tmp/omdroid-quickshell-test --test-only
```

The work directory must be new. The tool fetches only the pinned source commit,
verifies and applies the recorded patches, and compiles the actual scanner for
both variants. It uses a no-op logging-level initializer, not a replacement
scanner. Both variants must preserve aliases, distinct name filters, fresh
scanner generations after a file addition, and QtQuick 6.11 rewriting.

The harness also intercepts filesystem metadata calls around 4,000 scan requests
over 100 directories. On host Qt 6.12.1, calls fell from 414,400 to 10,400. The
test checks a reduction in calls, without a fragile wall-time threshold. The
changed scanner also passed the behavior harness under AArch64 emulation.
Synthetic host counts are not device startup measurements. CI runs this harness
against the runner's host Qt 6 development packages; it does not build the pinned
Qt 6.12.1 ARM binary. The local ARM build and device comparisons above are
separate evidence. The later review added only explanatory comments to the fast
path; the measured artifact identities remain those in `measurements.json`.

## Build an ARM evaluation binary

Use the prepared ARM sysroot and native LLVM/Ninja tools from the
[graphics build](../graphics-runtime/README.md), plus the matching native Qt
tools. CLI11 is header-only; supply its extracted CMake package directory.
The builder reads these inputs without modifying them and never installs a
binary or signs a package.

```bash
python3 rootfs/quickshell-runtime/build.py \
  --work /tmp/omdroid-quickshell-candidate \
  --sysroot /path/to/arm-sysroot \
  --host-tools /path/to/native-tools \
  --cli11-dir /path/to/cli11/usr/share/cmake/CLI11
```

Use another new directory and `--control` for a matched build without `0004`.
Outputs are `quickshell` and `build-record.json`. The tool checks the Qt/CLI11
versions, rejects personal paths in the binary and runs `--version` under QEMU.
The measured pair added no differing dynamic-symbol requirements. Source paths
and toolchain revisions can change build hashes; use the recorded artifact hashes
when associating measurements with a binary.

## Activation and upstream review

Prefer an upstream package containing the fix. Quickshell's
[contribution policy](https://github.com/quickshell-mirror/quickshell/blob/master/CONTRIBUTING.md)
requires a responsible human submitter and a human-authored change description.
No automated upstream submission has been made.

Before activating this in Omdroid, land that dependency or review an explicitly
owned backport package. Update the package lock, signatures, runtime/migration
identities and complete APK together; then validate the integrated candidate,
including dynamic plugins and full shell reloads. Do not replace a package-owned
binary in a released guest with an unregistered overlay. The direct file swap
above was confined to a disposable measurement guest and was fully restored.
