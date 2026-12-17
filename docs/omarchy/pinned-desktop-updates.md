# Pinned desktop updates

An APK update updates a compatible extracted Omarchy desktop on its next cold
start. An incompatible package runtime first requires the signed staged guest
migration, including its Android restart boundary; it is never extracted over.
No uninstall or factory reset is required.

## Build

`rootfs/desktop.lock.json` pins Omarchy 4.6.0 by commit and archive SHA-256.
The v0.1.1 Android base bundle remains pinned, while the full signed package
transaction selects the current stable ARM cohort and owned Android graphics
runtime. The Termux prefix and native host runtime have separate locks; see
[mainline-toolchain.md](mainline-toolchain.md) and
[the guest migration contract](../../rootfs/guest-update/README.md).

```bash
# 1. Download the reviewed signed graphics package, detached signature and
#    public key from the graphics-runtime-20261216-1 GitHub release and verify
#    their SHA-256 digests against SHA256SUMS:
#      omdroid-graphics-runtime-20261216-1-aarch64.pkg.tar.zst
#        sha256: fddc26545617840cf44561ad96df2a821f077e599529eb198c1cdcaa0d62c934
#      omdroid-graphics-runtime-20261216-1-aarch64.pkg.tar.zst.sig
#        sha256: fa9d54343237d28bec0ebaf7bdf7a93a853e2df90ddacc1ef0dda612e609036d
#      omdroid-graphics-signing-key.asc
#        sha256: d0105541350afa4cdefeec0f5762295d53fb2741defc6d67ac4e42e2c7402216
export OMDROID_GRAPHICS_PACKAGE=/path/to/omdroid-graphics-runtime-20261216-1-aarch64.pkg.tar.zst
export OMDROID_GRAPHICS_KEY=/path/to/omdroid-graphics-signing-key.asc
export OMDROID_GRAPHICS_FINGERPRINT=0A207E92949308CEDC89CF3D05531843B49A734E

# 2. Build the full desktop image (and optionally the headless agent image).
./rootfs/package-omarchy-rootfs.sh
./rootfs/package-omarchy-rootfs.sh --variant agent

# 3. Rebuild the Termux bootstrap and native host runtime (requires NDK 27.2.12479018).
export ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/27.2.12479018"
./rootfs/build-bootstrap.sh
```

The detached `.sig` file must sit beside `OMDROID_GRAPHICS_PACKAGE` with the
same basename plus `.sig`. `build-bootstrap.sh` forwards to
`rootfs/package-host-runtime.py`, which requires `ANDROID_NDK_HOME` (or `--ndk`)
pointing to NDK `27.2.12479018` to compile the pinned native helpers. To rebuild
the graphics package itself from pinned sources instead of using the published
release asset, see [rootfs/graphics-runtime/README.md](../../rootfs/graphics-runtime/README.md).

`docs/omarchy/tools/build-chain.sh` packages and verifies the desktop image before
assembling the APK; `--no-repack` reuses generated assets. The application version
bump remains the responsibility of the release PR.

The packager produces `rootfs.bin`, `desktop.bin` and `desktop.properties`.
The fresh rootfs and the incremental desktop payload contain the same patched
`/usr/share/omarchy` tree. The standalone `python3 rootfs/package-desktop.py`
builds just the small desktop payload for CI and updater tests. It needs Python
3.11+ with tarfile's extraction filters (3.12+ recommended), Git and curl.

Build changes to the desktop through the lock, patch, or bridge sources. The
deterministic archive SHA identifies the complete adapted payload, so changing
an Android patch also triggers an update even if the upstream tag is unchanged.
Never modify the generated assets by hand.

## First launch after an APK update

`DesktopUpdate` runs before guest processes start and before `GuestOverlay`.
Before opening or staging the payload, it checks that usable storage covers the
archive, the unpacked tree and 32 MiB of headroom (using `bytes` and
`expanded_bytes` from `desktop.properties`, or a 128 MiB floor when absent).
Already-installed and already-rejected payloads skip that check so a full disk
does not block booting the existing desktop.
It then verifies the compressed payload checksum, extracts into a sibling staging
directory, validates paths and links, and swaps only `/usr/share/omarchy`.
Cleanup relaxes owner directory permissions without following symlinks so
read-only directories inside a prior tree do not wedge recovery.
When a pre-swap failure occurs, the launcher displays either the exact storage
shortfall or the safe-files message together with a copyable reason and an
explicit **Start again** button.
The previous tree and a transaction marker remain until the guest reports a
drawn desktop. An update requires that marker; a compositor socket alone does
not confirm a successful update.

A killed process or failed boot leaves the previous tree available. At the
next cold start the app records the attempted SHA in the sibling
`.omdroid-desktop-rejected` file and restores the previous tree. The same payload
is then skipped, so the restored desktop can boot without repeated extraction or
another 120-second wait. Rejection is recorded before recovery state is cleared,
so interruption during rollback still converges on the old desktop.

A different payload SHA is eligible for installation; merely rebuilding an APK
with identical desktop bytes does not retry a rejected payload. This deliberately
prefers a usable previous desktop after even a transient interrupted update.
Extraction or checksum failures before the swap do not reject the payload: they
leave the existing desktop intact and display an error, and can be retried.
No guest process may run during recovery or a directory swap. Once a launch
is confirmed, subsequent starts skip the archive entirely.

The updater owns the installed Omarchy source directory. User files in `/home`,
Android preferences, `/usr/local`, installed packages and the pacman database
stay outside that transaction. Direct edits to `/usr/share/omarchy` are replaced
by an update; keep custom configuration and plugins in the home directory.

## Validation

CI builds the actual pinned payload and tests installation, idempotence,
checksum rejection, interrupted swaps, boot confirmation, path/link validation
and preservation of user data. The index test includes a third-party manifest
containing forged first-party delimiters.

Device validation must additionally cover an update from v0.0.25, a second cold
start, the ready-marker/geometry probe, and opening the Android-backed panels.
An APK build or passing JVM tests alone does not establish a working desktop.
See [pinned-desktop-validation.md](pinned-desktop-validation.md) for the recorded
4.6.0-rc1 results and scope limits. Current final-release host/build evidence and
the dependency landing order are in [release-4.6.0-catchup.md](release-4.6.0-catchup.md).

The shell explicitly loads `default/fonts/omarchy/omarchy.ttf` from the pinned
payload. Its logo is U+E900; falling back to Nerd Font renders a COBOL icon at
that codepoint. The CLI also resolves its own symlink before scanning commands,
so `/usr/local/bin/omarchy` sees newly added commands in the updated source tree.
