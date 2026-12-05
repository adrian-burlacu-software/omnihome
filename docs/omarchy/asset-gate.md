# The omdroid asset gate

`verifyOmdroidAssets` fails an omdroid build whose guest assets are incomplete, and it names the
file and the command that generates it. It exists because 0.0.36 was built and published with
only `rootfs.bin` in the APK: `LauncherActivity` opened `assets/desktop.properties`, the read
threw, the "Desktop update failed" path refused to boot, and the only thing that caught it was
the APK being 105 MB smaller than the previous release. `verifyTensorfoldGuestImage` already
covered the agent flavour; the desktop flavour had nothing. That asymmetry was the bug.

## The task

`verifyOmdroidAssets` in `app/build.gradle.kts`, in the app module, registered next to
`verifyTensorfoldGuestImage`:

```kotlin
val verifyOmdroidAssets =
    tasks.register("verifyOmdroidAssets") {
        group = "verification"
        dependsOn(stageOmdroidAssets, syncGuestOverlay, syncGuestImageOverlays)
        ...
    }
```

It is wired to every task that merges or packages the omdroid assets, and to nothing else:

```kotlin
tasks.matching {
    (it.name.startsWith("mergeOmdroid") && it.name.endsWith("Assets")) ||
        (it.name.startsWith("packageOmdroid") && it.name.endsWith("Assets")) ||
        it.name.startsWith("bundleOmdroid") ||
        it.name.startsWith("assembleOmdroid")
}.configureEach {
    dependsOn(verifyOmdroidAssets)
}
```

- **It fails the build.** The problems are collected into a `GradleException`; there is no
  warning path.
- **Ordering is explicit.** `dependsOn(stageOmdroidAssets, syncGuestOverlay,
  syncGuestImageOverlays)` inside the task makes the staged tree and the generated manifest its
  inputs, so Gradle has nothing to infer and prints no implicit-dependency warning.
  `outputs.upToDateWhen { false }` keeps a verification gate from ever going "up to date".
- **Tensorfold never runs it.** That flavour legitimately excludes `desktop.bin`,
  `desktop.properties` and `rootfs.bin` and ships `rootfs-agent.bin` instead, so its tasks do not
  depend on this one. `verifyTensorfoldGuestImage` still covers that direction.
- **It reads the staged tree**, `app/build/generated/guestAssets/omdroid/` — what the APK actually
  carries — rather than only `app/src/main/assets/`. A source file that exists but never reaches
  staging (an exclusion added to `stageOmdroidAssets`) therefore fails here too, with its own
  message, instead of shipping.
- **Skip rule, same as `verifyTensorfoldGuestImage`:** the gate runs only when
  `app/src/main/assets/rootfs.bin` is present. The guest images and the desktop payload are
  gitignored build outputs and CI assembles no APK, so a checkout without them is not a packaging
  attempt — CI stays green. A present `rootfs.bin` beside an incomplete asset set always fails,
  which is exactly the 0.0.36 case.

## What it requires

Source of truth is `app/src/main/assets/`, with these floors:

| asset | floor | what the failure says |
| --- | --- | --- |
| `rootfs.bin` | 900,000,000 B | `run rootfs/package-omarchy-rootfs.sh` |
| `bootstrap.bin` | 50,000,000 B | `run rootfs/build-bootstrap.sh` |
| `desktop.bin` | 10,000,000 B | `run rootfs/package-desktop.py` |
| `desktop.properties` | `format=1`, 64-hex `sha256=`, 40-hex `commit=` | `run rootfs/package-desktop.py` |
| `models.json` | non-empty | `it is source-controlled, so a missing copy means the tree is wrong` |
| `guest-overlay.manifest` (generated, `build/generated/guestOverlay/`) | non-empty | `:app:syncGuestOverlay produces it` |

Plus every `rootfs/overlays/rootfs-*.tar.zst` the build will ship: each name must parse as
`rootfs-<versionCode>.tar.zst` — the same regex `GUEST_IMAGE_OVERLAYS` and
`syncGuestImageOverlays` use, so a file the build cannot list is a file the APK will never apply —
each must be at least 1 KB, and each must reach the staged overlay root. A missing
`rootfs/overlays/` directory is legal: the shipped list is then empty and the APK applies no
overlay.

Two checks go beyond the brief, both mirroring what `DesktopUpdate.Manifest.read` requires at
runtime: `commit=` must be a 40-hex revision, and `sha256=` must match the bytes of `desktop.bin`.
Either one wrong and the desktop update throws, which is the same boot refusal the gate exists to
prevent — so they belong here rather than on a phone.

## Gate results

Logs: `/tmp/assetgate-*.log` (chain: `/tmp/assetgate-chain.log`).

| # | check | result |
| --- | --- | --- |
| 1 | `:app:assembleOmdroidDebug`, complete asset set | **BUILD SUCCESSFUL** in 11 s; APK 1,171,300,644 B |
| 2 | negative control: `desktop.bin` moved aside, `:app:assembleOmdroidDebug` | **FAILED as required**, exit 1, no APK (below) |
| 3 | negative control: `desktop.bin` absent, `:app:assembleTensorfoldDebug` | **BUILD SUCCESSFUL** in 28 s; APK 145,614,812 B; gate never scheduled |
| 4 | `:app:test` | **BUILD SUCCESSFUL**; 2088 tests, 0 failures, 0 errors, 4 skipped |
| 5 | overlay checks | real overlay passes (`1 image overlay(s)`); unparsable name and a 100-byte file both fail the build |

The assets were prepared with the documented commands, not invented: `rootfs.bin` (999,547,702 B)
and `bootstrap.bin` (91,623,594 B) hard-linked from the parent checkout, and `desktop.bin` /
`desktop.properties` written by `python3 rootfs/package-desktop.py` from the pinned 4.6.0-rc1
tarball in `~/omarchy-payload` (26,138,661 B, sha256 `2e0003c1…`). The tree carried no
`rootfs/overlays/`, which is the legal empty case for gates 1–4.

### 1 — the real build passes

```
> Task :app:verifyOmdroidAssets
verifyOmdroidAssets: rootfs.bin 999547702, bootstrap.bin 91623594, desktop.bin 26138661, models.json 3092; desktop.properties matches desktop.bin; 0 image overlay(s)
BUILD SUCCESSFUL in 11s
```

and the APK actually carries the payload (`unzip -l app-omdroid-debug.apk`):

```
 999547702  assets/rootfs.bin
  91623594  assets/bootstrap.bin
  26138661  assets/desktop.bin
       147  assets/desktop.properties
     16528  assets/guest-overlay.manifest
      3092  assets/models.json
```

Which is the whole point: `LauncherActivity` opens `desktop.properties` from this list.

### 2 — the gate fires (the negative control that matters)

`desktop.bin` moved aside, then `:app:assembleOmdroidDebug`:

```
> Task :app:verifyOmdroidAssets FAILED

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:verifyOmdroidAssets'.
> The omdroid assets are incomplete and this APK would not boot (0.0.36 shipped exactly that):
    - app/src/main/assets/desktop.bin is missing: run rootfs/package-desktop.py

BUILD FAILED in 19s
```

Exit code 1, and the build stops before the assets are merged, so no APK is produced.

### 3 — the agent flavour still builds without `desktop.bin`

`desktop.bin` still absent, `:app:assembleTensorfoldDebug`:

```
> Task :app:verifyTensorfoldGuestImage SKIPPED
> Task :app:mergeTensorfoldDebugAssets
> Task :app:packageTensorfoldDebug
> Task :app:assembleTensorfoldDebug
BUILD SUCCESSFUL in 28s
```

`grep -c verifyOmdroidAssets` over that log is `0`: the gate is not merely satisfied for
tensorfold, it is never scheduled. The APK carries `bootstrap.bin`, `models.json` and
`guest-overlay.manifest` and no `rootfs*.bin`, `desktop.bin` or `desktop.properties`, which is that
flavour's contract.

### 4 — unit tests

All four variant test tasks ran (`testOmdroidDebugUnitTest`, `testOmdroidReleaseUnitTest`,
`testTensorfoldDebugUnitTest`, `testTensorfoldReleaseUnitTest`): 236 result files, 2088 tests,
0 failures, 0 errors, 4 skipped.

### 5 — the overlay checks

A real overlay (`rootfs/overlays/rootfs-36.tar.zst`, 12,344,872 B, hard-linked from the 0.0.36
checkout) passes and reaches the staged overlay root (`syncGuestImageOverlays` executed, no longer
`NO-SOURCE`):

```
> Task :app:syncGuestImageOverlays
verifyOmdroidAssets: rootfs.bin 999547702, bootstrap.bin 91623594, desktop.bin 26138661, models.json 3092; desktop.properties matches desktop.bin; 1 image overlay(s)
BUILD SUCCESSFUL in 3s
```

A name the build cannot parse — `rootfs-abc.tar.zst`, 4096 B:

```
    - rootfs/overlays/rootfs-abc.tar.zst does not parse as rootfs-<versionCode>.tar.zst: an overlay the build cannot list is one the APK never applies (rootfs/image-update.py diff names it for the versionCode it targets)
BUILD FAILED in 534ms
```

A truncated overlay — `rootfs-97.tar.zst`, 100 B:

```
    - rootfs/overlays/rootfs-97.tar.zst is 100 bytes, under the 1 KB floor: the overlay was truncated, rebuild it with rootfs/image-update.py diff
BUILD FAILED in 594ms
```

`rootfs/overlays/` is gitignored, so the test overlays were created and removed without touching
the tree.

## What changed about the existing tasks

Nothing. `stageOmdroidAssets`, `stageTensorfoldAssets`, `syncGuestOverlay`,
`syncGuestImageOverlays` and `verifyTensorfoldGuestImage` are untouched, and the existing
`tasks.matching { merge*/package*/lint }` block keeps its wiring. The gate consumes their outputs.
The only edits to `app/build.gradle.kts` are `import java.util.Properties`, the
`omdroidRequiredAssets` list, the task itself and its `tasks.matching` block.

## Not covered

- **CI never runs it.** `rootfs.bin` is a gitignored build output and CI assembles no APK, so both
  the skip path and the pass path above are local-only. CI's `:app:lintDebug` and `:app:test` do
  pull `mergeOmdroid*Assets`, which is why the skip rule exists rather than an unconditional check.
- **It is not a proof that an overlay matches the image on disk.** `rootfs/image-update.py verify`
  is the tool for that; this gate only checks the shipped set's names, sizes and staging.
- **It cannot stop a release assembled outside Gradle.** The 0.0.36 APK was put together by a
  release script that copied one file in, and no Gradle task runs in that path. This makes a
  Gradle-built omdroid APK safe, not a hand-assembled one.

