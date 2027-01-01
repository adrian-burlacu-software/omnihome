# Steam in Omdroid Home

## Home Preview 11.22

**Games** in the dock, drawer or Android shortcut opens **Library** directly.
The gamepad icon opens **Controller**. The sliders open the **Games menu**.
Use **Other games** there for Android games, The Powder Toy, Vector Run and
older local shortcuts. **Advanced** contains the Linux game library, Steam
Big Picture and Steam's own download manager.

- **Library** puts installed games first. Search stays on this device.
  Tap **Installed** to filter, **All** to clear the filter, or **Sync** to
  refresh. Tapping **Play** or **Resume** opens a separate game window.
  **Manage** contains graphics, compatibility and explicit desktop actions.
- **Store** browses public Steam listings on Android. No account or running
  desktop is needed. Select a game for details or save it on this device.
  **View on Steam** opens the official listing for purchases.
- **Downloads** always shows the whole visible queue, even while a library
  search or filter is active. It distinguishes saved progress from current
  activity. **Pause all** and **Resume all** control the whole queue. Choose
  **Manage queue in Steam** for a single game or to change the order.

### Sign in and download

1. On a new installation choose **Connect Steam**. Omdroid opens Valve's
   ARM64 Steam client in Omarchy. Sign in there, approve Steam Guard privately
   and let the library load. Come back to **Games**. For later sign-ins, use
   **Games menu → Sign in or view full Steam library**.
2. For a game in the current Steam profile cache, choose **Download** in
   Library or on its Store page. If Steam is closed, **Start Steam** starts
   the managed client in the background. Existing downloads may resume.
   Home checks the current profile, game and queue before prompting again.
3. Confirm **Download** in Android to request an immediate install to Steam's
   default library. **Review in Steam** lets you check size and destination.
   After a successful request Home opens Downloads. Only Steam's transfer
   records confirm that a download started. Steam may need another prompt.
   **Dismiss local request** only clears Home's waiting indicator.

Browsing and viewing the last library snapshot run on Android. Steam's Linux
client still handles sign-in, licences and file transfers. Closing Desktop
stops those downloads. **Connect** in Downloads can restart the background
client. **Stop waiting** cancels the wait and leaves any started processes
running. For games missing from the snapshot, use **Review install in Steam**
on the Store page or open the full library in Steam. The Android UI never
treats a public listing or cover as proof of ownership.

The experimental queue controls and default-library install use fixed
[Steam client commands](https://gist.github.com/Ne3tCode/afeb2e53171069d4a64329b64a637a94).
A signed-in Xiaomi tablet on 11.9 completed an Android install of Transistor.
Steam suspended and resumed the transfer from its saved byte count for both
a required Linux runtime and the game. An individual request receipt still
cannot prove a change. Check the queue to see what Steam did.

**Reading progress**. The Mbps figure is Steam’s most recent report for the
whole client. **Files growing** shows recent measured growth in this game’s
staging files in MB/s. New files, overwrites and preallocation can be missed.
An absent rate cannot prove a stall. **Saved** shows the last percentage
Steam wrote to disk. It may lag behind either rate. Play requires a finished
installation, even if the saved percentage has reached 100%.

On 11.10, when a manifest only says an update is required or started,
a recent event from the running Steam client can distinguish an install,
download, verification or pause. A phase can revert to the saved state
after 90 seconds without a fresh event. Steam’s FEX translation tool is
excluded from game cards. These changes do not install an x86 Linux system
for FEX or enable game execution on their own.

Steam’s full library is authoritative. Android can only
name profile titles for which Steam has written usable game metadata and
at least one of a per-user cache entry, positive play history or a user tag. Cached titles can be missing or stale and
do not prove ownership. Shared installations and transfers are device-wide.
An ambiguous account selection clears profile titles. No profile is
reported as signed in just because the Steam process is open.

The preview keeps the existing PRoot installation and local game files.
The Android UI is native. Steam runs inside the ARM64 Omarchy desktop.
There is no experimental loader migration or cloud service.

## Transistor on the Xiaomi tablet

A separate [per-game profile](../../rootfs/steam-runtime/transistor/README.md)
was verified with the Linux build 19223368 of Steam app 237930 on Home 11.10.
It runs the shipped 64-bit Linux game through Box64, while keeping Steam's
own launcher and process tracking. It is an optional local installation.
The default FEX environment and other games are unchanged.

On the tablet, **Games → Steam Library → Play · Transistor** reached the
title screen in about a minute with the Adreno 830 and PulseAudio active.
Testing stopped at **Press Any Key**. To revert, clear just this game's
Launch Options field in its Steam properties before removing the profile.

## When an install does not start

**Waiting for Steam** means Android requested the install. Check Steam
for confirmation and sign-in if a download does not appear. After 90 seconds without confirmation,
**No transfer reported** offers a manual retry. These local reminders
expire after 15 minutes or if the launcher process exits.

**Preparing compatibility tools** means Steam queued the title and logged
a missing dependency before writing a game manifest. **No setup progress**
means the content log has been quiet for at least 90 seconds. A slow or
unrelated job can affect this signal. The client lock alone cannot tell
whether Steam is responsive. The first manifest takes precedence over
these hints. Other early failures may still have no status.

If Steam is frozen, save your other desktop work. Try exiting Steam normally.
**Close Desktop** in the Omdroid notification also stops every other Linux
app and download. From **Games → Library → Manage**, open **Properties
in Steam** and check **Compatibility**. If Steam chose standard Proton for
a Windows game, try a tool explicitly labelled ARM64. If Properties does
not open, use **Sign in or view full Steam library** and the game’s own Properties menu. Return
to Android to retry after choosing the tool. Steam requires a signed-in client to install the game.

## Playing in a game window

1. Finish downloads. If Steam is idle in Desktop, choose **Exit Steam and
   play** in Android to switch displays. Desktop stays open. A game, prompt,
   pending setup or ambiguous transfer can block the switch. Resolve it
   before trying again. **Stop waiting** cancels the automatic game launch.
   Steam can still finish an exit request it has already received.
2. Choose **Play** in Steam Library or tap an installed game pinned to Home.
   As with Calculator, the game has its own entry in Android Recents. Steam
   runs in this task and handles ownership, sign-in, updates, Cloud decisions
   and compatibility tools. Home covers the ordinary Steam window while
   starting. Complete prompts inside the game task. **Show Steam** reveals
   this same display on demand. If a launch fails, use **Launch settings**
   or **Retry** in the same task. Retry starts a fresh display.
3. Tap with two fingers or press **Ctrl+Alt+Space** for **Graphics**,
   **Toggle keyboard**, **Hide game** and **Request close**. Tap or drag to
   use the mouse. Held movement keys go directly to the game. Use **Toggle
   keyboard** when typing in the game. **Back** hides the task. **Resume** or Recents returns to
   it while Android keeps it alive. A hidden game can continue to run.
4. Save and quit in the game. **Request close** asks the focused game window
   to close. Respond to any prompts and give Steam time to finish syncing.
   Removing the game's own card from Android Recents normally stops its
   game window, private Steam client and audio within a few seconds. This
   can interrupt saves and Cloud sync. Desktop and other windows have separate
   lifetimes. After saving any work and finishing downloads, choose **Close
   Desktop** in the Omdroid notification to stop Desktop too. **Open in
   Desktop** is available from Manage or after a failed launch.

### Performance and frame pacing

Choose **Library → Manage → Graphics** before tapping Play. **Standard**
keeps the 1280×720 display. **Performance** uses 960×540, so a full frame
has 518,400 pixels instead of 921,600. A game may still choose its own
internal resolution. The standalone Powder Toy build stays at 720p.
Resolution changes apply at the next private launch.

**Automatic** keeps the previous 60 Hz private output. **Match display**
uses the Android display rate when Play starts. It chooses 30 FPS at 60 Hz,
45 FPS at 90 Hz or 40 FPS at 120 Hz. Other rates use Automatic. You can also
choose 30, 40, 45 or 60 FPS directly. These are targets. The two-finger
menu shows the active presentation limit. Android can ignore the refresh
request. A severe thermal report temporarily lowers presentation to 30 FPS.
Recovery at light or no thermal pressure restores the saved target.
Home fits the finished frame to the available Android area and
ignores taps in the black bars. **Graphics** shows the active scaling mode.
On supported GLES 3.1+ hardware, Apex SR 2 combines 2D edge-directed spatial
reconstruction with single-pass contrast-adaptive sharpening (RCAS-style).
It defaults to 60% sharpness, previews changes live while the Graphics dialog
is open, and applies immediately on Save. Temporal reconstruction would require
game data such as motion vectors. GLES 3.0 uses bilinear scaling. If EGL is
unavailable Home can still draw using the CPU.

The task uses the installed PRoot environment by default, or the opt-in ARM64
native loader (**Games menu → Game runtime → Use Native (experimental)**) for
private game windows only, with its own Wayland display, Xwayland, `/tmp` and
D-Bus session. Desktop, Terminal, Agent and regular Linux windows stay on PRoot.
Both modes share the Linux account, Steam installation, game files and saves.
Desktop remains the place for account setup, installing games and choosing
compatibility tools. A private task changes how a game is displayed and
controlled. Game and driver compatibility still depend on the installed runtime.

**Graphics** stores a preference per installed Steam ID on Android. Explicit
limits apply to DXVK and to VKD3D in the private game window. The GPU, FPS,
frame-time and compiler overlay requires DXVK. These changes apply on the
next launch with Omdroid GE-Proton. They do not select a GPU, benchmark a
game, force its internal resolution or guarantee a frame rate. The software path uses
WineD3D. Launch options already set for a game take priority. The launcher
refreshes only earlier unmodified Omdroid GE-Proton wrappers identified by
digest. Other tools and edited wrappers keep their own behaviour.

### Android game mode

Home works on its own. For Android game classification, install the matching
**Omdroid Games** APK alongside Home. Choose **Games menu → Android game
mode → Use Omdroid Games** before the next launch, or **Play in Omdroid
Games** from the two-finger menu of a running game. The Games launcher icon
opens Home’s existing library. Home continues to own the guest and saves.
Steam sign-in and setup prompts stay in Home.

The optional app hosts the foreground game surface in the same Recents task,
declares `android:appCategory="game"`, `android:isGame="true"` and
`android.game_mode_config` (Performance and Battery modes), and reports
`GameManager.setGameState` during active gameplay and window transitions.
Home holds the companion across brief in-game window replacements (such as a
game replacing its startup window) and automatically returns to it after a
Steam prompt finishes. Tap with two fingers or use **Ctrl+Alt+Space** to
return to Home’s controls for the keyboard, graphics or closing. Select
**Play in Omdroid Games** again to switch back. The menu shows the last
Android Game Mode reported by the companion; Battery mode caps presentation at
30 FPS until switched back. **Play in Home** in the Games menu disables
automatic handoff.

Android sees a single game package, `com.phoshdroid.games`. Each Steam title
keeps its own task. Device manufacturers control which Game Mode options or
boosting tools are offered. The guest and most rendering work stay in Home's
process, so a boost applied to the player alone may have limited effect.
See [Android’s Game Mode API](https://developer.android.com/games/optimize/adpf/gamemode/gamemode-api).

To build both debug APKs from a prepared checkout, use the same signing key for
both. The companion contains no Linux assets and pairs with both
`com.phoshdroid.app` (default) and `com.phoshdroid.home` (`-PhomePreview=true`).

```sh
./gradlew :app:assembleOmdroidDebug :games:assembleDebug
./gradlew :app:test :app:lintDebug :games:lintDebug
```

The outputs are `app/build/outputs/apk/omdroid/debug/app-omdroid-debug.apk`
and `games/build/outputs/apk/debug/games-debug.apk`.

### Automatic Windows setup after an install or update

With **Graphics → Show Windows settings → Windows launch → Automatic**, choose **Play** from
Home. For installed Windows Steam games on Adreno graphics, Home checks for
Omdroid GE-Proton and the game's Steam compatibility setting before it
starts the client (native Linux builds and games already covered by a global
or explicit per-game tool are left alone). This also works on an existing
guest after an APK upgrade.

- **Select GE-Proton and play** reuses the installed tool. An older,
  unmodified Home launcher is refreshed from the APK.
- **Install GE-Proton and play** downloads the pinned ARM64 archive
  (683 MB) only when the tool is absent. Allow 4 GB for installation plus
  room for the Windows prefix and game. The download is verified before use.
- **Use Steam settings** skips setup for this launch. Choose **Standard**
  under **Windows launch** to skip setup and the automatic fixes on later
  launches.

Steam remembers the selection for this title. To undo it, open The
Witcher 3 in Steam, choose **Properties → Compatibility** and switch back
to Default. Home leaves any explicit selection of another tool alone. If
the game already has such a selection, change it in Steam to **Omdroid
GE-Proton 11-20 ARM64** to use the Home profile. A custom or incomplete
Omdroid tool needs review in Desktop. Home never overwrites it during setup.

### Windows launch profiles

Choose **Graphics → Show Windows settings → Windows launch** for a game using Omdroid GE-Proton
ARM64 on an Adreno device. Home remembers the setting for this
Steam app ID. These settings leave the native Linux path and Desktop unchanged.

| Choice | Effect on the next Play |
| --- | --- |
| Automatic | Enable the portable file reader, Wayland driver and VKD3D shader cache on Adreno (plus the reviewed Witcher 3 DX12 launch profile when it matches). |
| Standard | Skip the additional Home profile. Existing Steam options still run. |
| Portable file reader | Ask Wine to copy private PE sections on Android storage without forcing Wayland (X11 fallback). |
| Portable file reader + Wayland | Explicitly request the portable reader and Wine's Wayland driver. |

The first automatic profile is Steam app 292030, The Witcher 3 build
26940956 in the default library. Only the default REDprelauncher command
and the checked DirectX 12 executable qualify. Home keeps Steam's session,
launch wrapper and prefix, uses Wayland and the [portable reader](../../rootfs/steam-runtime/portable/README.md),
disables Wine's blocked network interface query for this game and defaults
to a 60 FPS limit. A different build, path, command or edited tool can take
the standard route. These checks do not guarantee that a title will play.

The Xiaomi test used an earlier custom Steam Launch Options entry. That
entry still runs first and Home identifies it during startup. To test the
built-in route on that installation, save the old entry and clear only
`python3 ~/omtw3vkq.py %command%` in that game's Properties. Leave any
other launch options alone. No script entry is necessary on a clean setup.

If a launcher fails to identify its game window, try **Open in Desktop**.
The Desktop fallback can reuse the running Desktop Steam client. The old
Desktop launch overlay offers **Show Desktop** to stop automatic switching.

Run the offline checks with `python3 -B -m unittest discover -s docs/omarchy/tools -p "test_steam_*.py"`. Game window tests are in `tools/test_steam_contained.py`. Desktop integration tests are in `tools/test_steam_direct.py` and
`tools/test_steam_windows.py`. They use temporary manifests, local processes
and simulated compositor responses. A real Steam game is a separate test.

## Steam Client on this device

In Home, select **Games → Connect Steam**.
For Big Picture use **Games menu → Advanced → Steam Big Picture**.
You can also pin **Steam Client** from All apps or use the button in Desktop’s
Games library. Confirm **Open in Desktop** for Big Picture. This starts Omarchy and
runs Valve’s ARM64 Linux desktop client locally. The public Store and
the standalone Powder Toy launcher work independently.

Use Wi-Fi and leave at least 4 GB free in addition to the desktop and your games.
First setup downloads roughly 500–600 MB, including a 123 MB installer package.
Valve may change its download sizes. Keep Desktop open during setup. The installer
checks the package and updater hashes before publishing a new Steam directory.
Steam downloads, verifies and updates the rest of the client. If interrupted,
open Steam Client again. Existing Linux Steam installations and conflicting
library links are left alone. Do not delete your Steam folder to retry.

Sign in only inside Valve’s Steam window and approve Steam Guard privately.
Select a game you own from Library and review the download size before installing.
For a Windows title, see the optional compatibility tool below. Steam may
request additional game components. Driver
support, Proton and game-specific requirements can prevent a launch. A Linux
or Windows store tag alone says nothing about compatibility with this device.

Your session and games live under `~/.local/share/Steam` in the Omarchy guest.
Other apps in the same guest can access these files. Use a trusted guest and
sign out of Steam before sharing it. Home never requests a password or Guard
code. Steam's own log files may contain private account data. Keep those private.
If setup fails, check the terminal message and `logs/bootstrap_log.txt` inside
the Steam directory. To retry from a terminal in an active Desktop session run
`python3 /etc/phoshdroid/complete/steam_arm64.py`.

## Playing with a paired controller

Pair the controller in Android and open **Home → Games → Controller**.
**Android · Controller connected** means Android sees a gamepad or joystick. A paired pad
can still be idle in Home. Home 11.18 remembers your Steam Input choice
across restarts and updates. The keyboard layout still resets to Off on
process exit. Older versions kept both settings in memory.

### Steam Input (experimental)

1. Check **Steam Input** before launching a game from Home or starting Desktop.
   If you have no saved choice, a direct Steam game launch with a controller
   connected and no keyboard layout selected offers **Use Steam Input** or
   **Keep off** before starting the client. Back cancels that launch.
   For the standalone Steam Client, start a fresh Desktop with this enabled.
   If the game or Desktop was already open without it, quit normally and
   launch again. Resuming a task keeps its original controller connection.
   Input follows the focused game window, even if another view inside it has
   focus. Android keeps control in dialogs, the Home library and other apps.
2. For The Witcher 3, use the **Automatic** profile and Omdroid GE-Proton
   ARM64. Home presents one Xbox 360 pad to Steam. Your Steam settings
   determine which layout is used. The bridge supports both analogue sticks,
   both analogue triggers, the D-pad, face and shoulder buttons, stick clicks,
   Start and Select. It does not configure Steam preferences or vibration.
3. Move a stick, wait a second and tap the game with two fingers. **Steam +
   Wine attached** means both libraries opened a pad. **Steam read input**
   means the Steam adapter saw a non-neutral state. **Wine direct** means
   the Wine adapter saw Android input. **Wine received Steam output** means
   it saw a mapped state. These are milestones since launch. To verify a
   layout, check an action you deliberately remapped in the game.
4. If the game stalls or needs keyboard input, uncheck **Steam Input** and
   select **WASD**. This switches input immediately in a running game. Quit
   and relaunch with the checkbox off to restore the original Wine startup
   settings too.

The game side targets Home's managed GE-Proton launcher. Other compatibility
tools, custom launchers and native Linux games can have different input paths.
The standalone Steam Client supports menu navigation while the Android
Desktop is focused. For Windows game input, launch the game from Home.
The Powder Toy keeps its keyboard layouts. Leaving a game or disconnecting
the controller releases held controls and drops any pending tap. When Steam
first reserves an output, Wine waits up to 60 ms for a mapped frame and
replays a short first tap cleanly if Steam stays silent.

### Keyboard and mouse layouts

With Steam Input unchecked, **Arrows** suits menu navigation and games with
arrow keys. **WASD** maps the left stick to movement, the right stick to a
bounded mouse pointer, the triggers to mouse clicks, A to Space, B to Escape
and Start to Enter. Rebind controls in the game if needed. Select **Off** to
stop sending mapped keys. You can also open **Controller** from the two-finger
game menu, then press Back to return.

## Optional ARM64 tool for Windows games

1. Let Steam Client finish updating. Choose **Games → Library → Manage →
   Windows compatibility → Set up GE-Proton ARM64** and review the size before confirming. With
   Desktop already running you can stay on Android and watch setup status.
   The same option is available in the Linux game library.
   This downloads the [GE-Proton11-20 AArch64 release](https://github.com/GloriousEggroll/proton-ge-custom/releases/tag/GE-Proton11-20)
   from GitHub (683 MB). Allow 4 GB for setup plus space for your game and
   Windows prefix. Keep Desktop open while it checks and unpacks the download.
2. Fully exit Steam and reopen the ARM64 client. In Steam Library, open the
   Windows game's **Properties → Compatibility**. Enable the per-game tool
   override and choose **Omdroid GE-Proton 11-20 ARM64**. Install or play
   through Steam. To revert, turn off the override in the same menu.
3. A game shortcut in Home or Desktop uses the managed client and checks the
   current install manifest before asking Steam to run the numeric game ID.
   A stale shortcut cannot supply a custom command or launch an uninstalled game.

The installer verifies the archive against a fixed size and SHA-256, stages
the tool in the guest, and publishes it under
`~/.local/share/Steam/compatibilitytools.d/omdroid-ge-11-20-arm64`. It leaves
other tools, account settings, saves and prefixes alone. The compatibility tool
launches the bundled Wine and FEX through GE-Proton in the existing ARM64 guest.
It uses wineserver synchronization and disables Wine's hardware device probes
by default. The experimental Steam Input path enables Winebus with an SDL
controller for matching game launches. Software graphics defaults to WineD3D. The Adreno
profile leaves DXVK available. This tool is experimental. An authenticated
session, per-game compatibility and GPU rendering need separate verification.

Run `python3 -B docs/omarchy/tools/test_steam_proton.py` for offline setup,
manifest, shortcut and process launch checks using a disposable tool fixture.

## Browse

- **Store** lists Steam deals, top sellers, new releases and upcoming titles. **Games menu → Show Linux games only** filters the current results using Steam's platform metadata.
- Enter a title and tap the magnifying glass or press Enter. **All results** opens the complete search on Steam. Steam returns a limited selection of apps to the native search. Packages and bundles are excluded because their identifiers belong to different catalogues.
- From Home, type `>steam portal` and activate the result. The Games shelf also offers a search row below local matches. Home does not send keystrokes, installed titles or local file search results to Steam.
- Tap an entry to see its description, developer, release date, platform and controller information when available. On wide displays the listing stays beside the results. Ctrl+K focuses Store search. Back and Escape dismiss the detail view.
- **Save** keeps up to 100 bookmarks on this Android device. **Saved** is separate from your Steam wishlist. Saved names remain available offline, but covers and current prices need a connection. Unsave removes a bookmark. These bookmarks are excluded from Home's portable layout backup.

## Account and play

**Games menu → Steam account & purchases** links to Steam's own account page, games, wishlist, cart and store. **View on Steam** opens a game page. The web options use HTTPS. Sign-in, Steam Guard, purchases, downloads and account changes stay with Steam. Omdroid does not ask for credentials, collect tokens or hold a Steam Web API key. Prices in Home use the device locale's country code, falling back to US when unavailable. Steam's final price and availability can differ. The public listing does not include personal account preferences or ownership.

**Library** combines local installs, transfers and the last profile’s cached game list. The Powder Toy uses the [existing reviewed Linux build and renderer selector](steam-play.md). It can run in its own game window and downloads dependencies on first use. Linux Steam shortcuts and installed games come from the guest catalogue published by Desktop. Open Steam and return to the library for a fresh scan. A working guest Steam client and the correct licence are required for client-managed games. Home rechecks the local catalogue on selection. Managed games offer direct Play and a separate Desktop option. A Linux label on Steam alone cannot enable a local launch.

## Implementation

The Home-only manifest registers the internal SteamActivity without exported intents or new permissions. SteamClient reads Steam's public featuredcategories, storesearch and appdetails JSON over HTTPS. It makes no request until the user opens Steam or activates a Steam search. Live availability and response formats may change. A failed read exposes retry and the official site. Search responses stay in the activity. Featured feeds stay in process memory for up to five minutes. The in-memory artwork cache is limited to 8 MiB.

SteamStore normalises titles and validates numeric app IDs. Artwork must belong to that app on a recognised Steam CDN. Response sizes, decoded image dimensions and concurrency are bounded. Redirects are disabled for data fetches. Store strings are rendered as text. External destinations come from fixed URLs, decimal app IDs or encoded queries. An explicit install tap accepts only a numeric game ID. Store pages cannot supply guest commands. The Steam Client action uses the reserved `steam-arm64` Desktop request. The managed guest overlay implements it.


## Guest integration

The guest seeds one file from Valve's `steam_client_linuxarm64` build 1797911173.
The SHA-256 hashes cover the archive and the exact updater member. No Steam
packages, Proton, account files or games are bundled in the APK. The updater
owns its installation after first setup. Its restart code 42 triggers up to
three retries. The launcher sources missing GTK 2, libnm and IBus libraries
from the client's own ARM64 Steam Runtime for this process only. The
`-cef-disable-gpu` flag affects the client web UI. The desktop GPU selection
remains unchanged.

Run `python3 -B docs/omarchy/tools/test_steam_arm64.py` and
`python3 -B docs/omarchy/tools/test_steam_library.py` for the offline checks.
They use disposable directories and simulated downloads. A successful check
does not verify a signed-in session or Windows game compatibility.

## Fold startup status after Preview 10

The release APK alone waited before the first update log. On the test Fold,
Android returned ENOSYS for Linux SysV semaphores and shared memory. A
temporary [IPC compatibility library](../../rootfs/steam-runtime/README.md)
allowed the update to complete and verify. The three installed ARM64 executables
and libraries checked against the original packages matched. Steam then exited
with SIGSEGV in steamclient.so before sign-in. The temporary files were removed.
Reinstalling the client is unlikely to help. No game or Proton download was tried
on the phone.

Preview 11 includes an experimental follow-up for systems missing SysV
IPC. The launcher now prepares the ARM64 SDK link for Proton, checks the helper
hash, loads Xrandr and the helper for the affected client process tree, and
leaves the guest library search path unchanged for other desktop applications.
A per-user lock covers the updater and the running client so tapping again
during launch cannot create a second updater. Installed game requests can
still go to the client once its command pipe exists. A passed probe alone
does not establish that a signed-in game works on a specific Android device.


## Preview 11.2 startup repair

The Fold returned ENOSYS when Steam asked for the current thread’s robust
futex list. The compatibility library now uses the ARM64 guest’s glibc list
for that case in Steam, its web helper and Valve’s native client library
inside Proton. See the
[implementation and test](../../rootfs/steam-runtime/README.md).

For Android IPC sessions using the KGSL profile, the client uses software
graphics. This leaves the desktop profile intact. The Omdroid GE-Proton
launcher included here restores the previous driver variables for a game.
At that point installed copies of the Proton launcher stayed unchanged. Direct Play now refreshes known stock copies.

The Fold ran the client and seven web helpers using the new library in a
temporary session. The restricted ARM64 lab also reached a Steam window.
Account sign-in, a game launched by Steam and a physical controller require
a separate check on the phone.

A running client and web helpers alone do not prove that the interface
works. The ARM64 lab also displayed Steam error 0x3008 because the client
could not find `lsof`. With Valve's runtime tool, Steam Big Picture rendered
the empty sign-in form. The same form rendered when the lab forced the
[app-local socket listing](../../rootfs/steam-runtime/README.md) used on
Android guests without a readable system TCP table. The lab ran offline.
No account was used. The Fold needs a separate test with the installed update.
