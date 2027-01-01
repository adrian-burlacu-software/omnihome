# The Powder Toy in Omdroid Games

Home can run one reviewed standalone Linux game through its per-game compatibility settings. Choose **The Powder Toy** in Games, keep **Auto** and choose **Play** to open a [private game window](home-steam.md#playing-in-a-game-window). **Open in Desktop** is also available. The first launch downloads about 22 MB over HTTPS. Allow 80 MB of free space for unpacking, plus the usual Omarchy installation. Later launches check the local files and can play offline.

The game is the [developer's Linux x86-64 +steam build](https://github.com/The-Powder-Toy/The-Powder-Toy/releases/tag/v100.1.400), version 100.1.400. It is launched directly through [Box64 for ARM64](https://deb.debian.org/debian/pool/main/b/box64/) with a private x86-64 maths library from [Arch glibc](https://archive.archlinux.org/packages/g/glibc/). This path requires no Valve credentials, Steam client or library entitlement. It does not authenticate, modify Steam, install Steam depots or run Windows games. Launching an installed title through a separate Steam client follows the normal client route and gets no untested game-specific overrides.

## What Auto does

1. Serialize launches with a per-game lock. Reuse each verified file. Fetch missing or damaged components from fixed URLs with a size limit and check the pinned SHA-256 before unpacking. Copy only exact members through libarchive, verify the executable and library hashes again, and publish each file atomically. Interrupted downloads can be retried. No package scripts, root access, system-wide libraries or command strings from Android are needed.
2. Check the desktop's GPU setting. A readable and writable KGSL node and positive Wayland EGL renderer identification are both required for the Adreno path. Without that evidence the automatic desktop setting uses software graphics. A desktop driver chosen explicitly remains in force. On software graphics the default is SDL software rendering, with OpenGL ES 2 via Mesa as the alternate. **OpenGL ES 2 alone does not imply GPU acceleration.**
3. Prefer the last confirmed selection for the same game and device configuration. The fingerprint includes content hashes, kernel and page size, selected GPU settings, the probed GPU name, launch display dimensions and driver file metadata. Platform, graphics stack or game changes can invalidate the hint. Manual renderer selection tries only that renderer. Return to Auto for retry behaviour.
4. Start Box64 with the game's own libmvec path, Wayland, a private working directory and the game's offline flag. Auto tries another eligible combination if the process exits before a window appears, even when Box64 returns success. Startup waits up to 90 seconds per attempt before checking for a stalled launch. If a window has already appeared or the compositor cannot answer, leave the process alone.
5. Match the game process to its mapped Hyprland window and check for visibility and input acceptance across 1.5 seconds. Save the profile only when the latest SDL renderer creation message also matches the request. An unknown or changed renderer leaves the last confirmed profile intact and clears the reported profile. This confirms startup. Gameplay and performance require separate tests. No screen capture or synthetic input is used during normal play.

## Support and verification

Files live under `~/.local/share/omdroid/games/1148350/` inside this app's guest. The `saves/` working directory is kept between runs. `game.log` describes the latest attempt and `last-good.json` records the last confirmed renderer. The session status goes to `$XDG_RUNTIME_DIR/steam-play.json`. Desktop notifications report progress and errors. Omdroid's existing guest network sync sets up IPv4 DNS from Android and refreshes it on network changes. If a download fails, reconnect and retry. A verification failure must be resolved by reviewing the upstream release and updating the pinned inputs or restoring the original bytes.

Run the offline tests from the repository root with Python 3.11 or newer.

```sh
python3 -B docs/omarchy/tools/test_steam_play.py
```

To check the actual downloads and a second pass with all downloader and unpack commands disabled, use the optional live check inside a disposable guest with working DNS, curl and bsdtar. It installs under a temporary directory, then removes the temporary files without running the downloaded programs.

```sh
python3 -B docs/omarchy/tools/test_steam_play.py --check-downloads
```

To exercise the same command from a terminal inside an active Omdroid desktop, use one of the following. Each command waits for the game to exit.

```sh
python3 /etc/phoshdroid/complete/steam_play.py auto
python3 /etc/phoshdroid/complete/steam_play.py software
python3 /etc/phoshdroid/complete/steam_play.py opengles2
```
