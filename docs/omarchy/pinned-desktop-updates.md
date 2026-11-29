# Pinned desktop updates

An APK update now updates the extracted Omarchy desktop on its next cold start.
The user installs the APK and opens Omdroid; no uninstall or reset is needed.

## Build

`rootfs/desktop.lock.json` pins Omarchy 4.6.0-rc1 by commit and archive SHA-256.
The existing v0.1.1 Android base bundle and graphics packages keep their pins.
The tested Termux bootstrap is reused from the checksum-pinned Omdroid v0.0.25
APK; its native helper libraries remain tracked in this repository.

```bash
python3 rootfs/fetch-pinned-host.py  # --apk /path/to/cached/omdroid-0.0.25-alpha.apk
./rootfs/package-omarchy-rootfs.sh
```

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
It verifies the compressed payload checksum, extracts into a sibling staging
directory, validates paths and links, and swaps only `/usr/share/omarchy`.
The previous tree and a transaction marker remain until the guest reports a
drawn desktop. An update requires that marker; a compositor socket alone does
not confirm a successful update.

A killed process or failed boot leaves the previous tree available. At the
next cold start the app restores it before retrying the APK's payload. Extraction
or checksum failures leave the existing desktop intact and display an error.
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
4.6.0-rc1 results and scope limits.

The shell explicitly loads `default/fonts/omarchy/omarchy.ttf` from the pinned
payload. Its logo is U+E900; falling back to Nerd Font renders a COBOL icon at
that codepoint. The CLI also resolves its own symlink before scanning commands,
so `/usr/local/bin/omarchy` sees newly added commands in the updated source tree.
