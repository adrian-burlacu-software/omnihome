<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/omdroid-logo-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/brand/omdroid-logo-light.svg">
    <img src="docs/brand/omdroid-logo-dark.svg" width="440" alt="Omdroid">
  </picture>
</p>

# Omdroid

**Mixed Android and Arch Linux on unrooted Android: one launcher for Android apps,
standalone Linux windows, Steam games, local AI, and the full [Omarchy](https://omarchy.org) desktop.**

Pin Calculator, Files, the App Store, or a Linux terminal right beside your Android
apps, switch between them in Recents, launch Steam games in private Wayland windows
(with an opt-in seccomp-BPF native game runtime and Apex SR 2 upscaling), or plug
into a monitor for the full Omarchy 4.6.3 desktop. Everything runs locally on Arch
Linux ARM inside an ordinary Android app: no root, no unlocked bootloader, no Magisk,
no virtual machine, no account.

[Download](#download) · [Get started](#mixed-android-and-omarchy-home) · [Apps](#android-and-linux-apps) · [Games](#steam-games) · [Docking & DeX](#docking) · [Desktop](#omdroid-the-desktop) · [Local AI](#omdroid-agent-local-ai-with-no-account) · [Build](#build-from-source) · [Troubleshooting](#troubleshooting)

<p align="center">
  <img src="docs/screenshots/home-launcher.png" width="30%" alt="Omdroid Home with numbered pages, pinned Linux apps, dock and search">
  <img src="docs/screenshots/home-apps.png" width="30%" alt="All apps with filters for Android, Linux and Games">
  <img src="docs/screenshots/home-library.png" width="30%" alt="Games library with Play, Manage and Download actions">
</p>

*Omdroid Home on a simulated phone. The library uses sample titles and transfer data.*

The repository builds three APKs from one codebase:

- **Omdroid** (`com.phoshdroid.app`) is the default all-in-one app: the mixed
  Android / Omarchy Home launcher, standalone Wayland Linux windows, Steam games,
  a persistent terminal, local AI Agent, and the full [Omarchy](https://omarchy.org)
  desktop (embedded Termux:X11 -> [cage](https://github.com/cage-kiosk/cage) ->
  [Hyprland](https://hyprland.org) -> Quickshell, with no systemd anywhere).
  An optional `-PhomePreview=true` build flag keeps `com.phoshdroid.home` as a
  package-ID override for existing preview installs.
- **Omdroid Games** (`com.phoshdroid.games`) is an optional lightweight companion
  window that Android recognises as `CATEGORY_GAME` for Game Mode. It pairs with
  either `com.phoshdroid.app` or `com.phoshdroid.home` from the same signer and
  carries no Linux assets of its own.
- **Omdroid Agent** (`com.phoshdroid.tensorfold`) is a standalone headless local-AI
  APK: no compositor and no desktop, just enough Arch to run
  [llama.cpp](https://github.com/ggml-org/llama.cpp) and serve a chat UI to a
  local WebView, streaming a 35B-parameter MoE model from flash instead of holding
  it in RAM.

Everything here is experimental. Read [Known limits](#known-limits) before
installing anything, and expect a phone-shaped Linux to break in interesting ways.

> [!WARNING]
> **Keep a backup outside the app.** The guest lives in the app's private storage.
> Uninstalling the app or clearing its data deletes the guest, your saves, the
> weights you downloaded and everything you did inside it. Before updating in place,
> save your work, quit games, let Steam Cloud finish syncing and close Desktop.

## Download

Pre-release APKs are attached to [GitHub Releases](https://github.com/zweck/omdroid/releases).
There is no store listing: the full APK is about 1.2 GB, which is outside Play's reach.

| Package | Android package | What you get |
| --- | --- | --- |
| **Omdroid** (default) | `com.phoshdroid.app` | Mixed Android / Omarchy Home launcher, standalone Linux windows, Steam games, local AI and the full Omarchy desktop in one APK. |
| **Omdroid Games** (optional) | `com.phoshdroid.games` | Lightweight Android Game Mode window companion; requires Omdroid from the same signer. |
| **Omdroid Agent** (standalone AI) | `com.phoshdroid.tensorfold` | Separate headless Arch environment dedicated to on-device AI. |

<details>
<summary>Latest published GitHub release checksums</summary>

| Package | Release | File | Size | sha256 |
| --- | --- | --- | --- | --- |
| **Omdroid** | [`v0.0.39-alpha`](https://github.com/zweck/omdroid/releases/tag/v0.0.39-alpha) | `omdroid-0.0.39-alpha.apk` | 1,254,951,436 bytes (1,197 MiB) | `5bea8f75470667610c7b53918699bc1c34fbb6b54ced0de3cc0c83ed4f272ced` |
| **Omdroid Agent** (local AI) | [`v0.1.12-alpha`](https://github.com/zweck/omdroid/releases/tag/v0.1.12-alpha) | `omdroid-agent-0.1.12-alpha.apk` | 349,571,140 bytes (333 MiB) | `c391366277635597c53aa68bbc955835ea248ad242bd880bf9d844057e01cd89` |

</details>

Install with `adb install <file>.apk`, or open the file from a file manager on
the device. HyperOS and MIUI refuse `adb install`; the installer in
`docs/omarchy/tools/install.sh` works around that, grants the permissions
Omdroid needs, and raises the Android 12 phantom-process limit on API 31. App
data survives an in-place update with a compatible signature, so installing over
an existing Omdroid is an upgrade, not a wipe.

Omdroid began as Phoshdroid, which ran postmarketOS with Phosh under the same
package id. Uninstall Phoshdroid before installing Omdroid; installing over it
has not been tested.

## Mixed Android and Omarchy Home

1. Use an **ARM64 device running Android 12 or later** with at least **6.5 GB**
   free for the Linux guest (plus room for the APK, host runtime and anything you
   install). Linux setup waits until your first Linux app, game, or Desktop launch.
2. Open **Omdroid** from your existing launcher — **Omarchy Desktop** appears as
   a second launcher icon for the same installation. Tap **All apps** to browse
   Android, Linux and Games together, drag apps onto numbered pages or the dock,
   and use **+** for Android widgets. Type `>` in search or press **Ctrl+/** for
   commands.
3. Customise the look in **Home settings**: choose from all **24 Omarchy 4.6
   themes** (with live **Sync theme with Desktop**), frosted glass blur, icon
   packs, custom photo wallpapers, and **Dock & DeX** display controls.
4. To make Omdroid your Android home screen, open **Home settings → Choose
   default home app**. Switch back through Android's **Default apps → Home app**
   at any time. Export your layout with **Home settings → Launcher settings →
   Layout backup → Save layout to file**.

## Android and Linux apps

Try **All apps → Linux → Calculator** or **App Store**, then open an Android app
and switch between them in Recents. Each supported Linux app runs in its own
private Wayland window (`HomeWindowActivity`, powered by an in-process Wayland
server and `libwlbridge.so`) while sharing the same Linux home directory. Hold
any Linux app and choose **Open in Omarchy Desktop** for programs that need X11
or other full-desktop services. Web shortcuts open in your Android browser.

- Tap with two fingers or press **Ctrl+Alt+Space** for **Toggle keyboard** and
  **Close window** (**Next window** appears when the app has several windows).
  Back dismisses the keyboard or hides the task; use **Close window** so apps
  can save cleanly.
- Choose **Omdroid** in the Android document picker to access Linux files.
  Standalone media tools receive a temporary read-only copy of a selected file
  up to 256 MiB. See [Shared storage](#shared-storage).
- If a newly installed Linux app is missing from Home, open Desktop once (or
  install via the standalone **App Store**) to refresh the catalog.

## Steam games

1. **Browse.** Open **Games → Library** to read Steam's local cache, or
   **Store** to browse public listings on Android with Desktop closed.
2. **Connect.** Choose **Connect Steam** and sign in to Valve's ARM64 client in
   Omarchy (allow ~4 GB free for setup, plus space for compatibility tools, games
   and saves).
3. **Download.** Return to **Library → Sync**, choose **Download** and confirm.
   Check **Downloads** for actual progress; you can leave Desktop in the
   background while transfers run (**closing Desktop interrupts downloads**).
4. **Controller.** Pair a controller in Android, tap the gamepad icon, and enable
   **Controller → Steam Input** before launching a game or starting Desktop.
5. **Play.** Launch directly from Home (choose **Exit Steam and play** if
   prompted). For Windows titles, use **Manage → Windows compatibility → Set up
   GE-Proton ARM64** and select it in Steam. Hardware acceleration requires
   usable Adreno KGSL.

- **Graphics & Apex SR 2.** Under **Manage → Graphics**, pick **960 × 540 ·
  Performance** or **1280 × 720 · Standard**, set a frame cap, and toggle
  **Apex SR 2** spatial upscaling with live sharpness preview.
- **Opt-in Native game runtime (`libomdroid-native.so`).** Private game windows
  default to PRoot and can opt into Omdroid's in-process ARM64 seccomp-BPF +
  `SIGSYS` loader under **Games menu → Game runtime** after a live `--probe`
  check passes. Games share the exact same Omarchy rootfs and `.l2s` hardlink
  store without `ptrace` syscall overhead, while Desktop, Terminal, Agent, the
  broker, and regular Linux windows stay on PRoot.
- **Optional Android Game Mode.** Install the matching **Omdroid Games**
  (`com.phoshdroid.games`) APK and enable **Games → sliders → Android game mode
  → Use Omdroid Games**. It presents the same game surface in a `CATEGORY_GAME`
  activity while sharing Omdroid's Steam install and saves.
- **Save and quit in-game** and let Steam Cloud finish. Swiping a game card away
  stops the game and its private Steam client, which can interrupt saves.

Detailed guides live in `docs/omarchy/home-drag.md`, `docs/omarchy/home-wayland.md`,
and `docs/omarchy/home-steam.md`.

## Docking

**Working on the tablet with a real USB-C dock, monitor, keyboard and trackpad,
and updated with Samsung DeX handoff and live scale/resolution recomputation.**
Plug the device into a monitor and the desktop moves there in the `desktop` UI;
unplug it and the session keeps running while Android returns to normal, with
the same windows waiting when you reopen Desktop. Nothing restarts: the monitor
is just where the X surface is drawn, and the guest's UI mode is a file the
shell re-reads in place.

- **Plug & DeX.** Android reports the external display, the app writes `desktop`
  into `~/.config/omdroid/ui`, the watcher re-applies the UI script and plugin
  index and restarts only the shell (~2.4 s, windows untouched), and the single
  X activity moves onto the monitor with live half-resolution and scale
  recomputation. The extra-key bar stays hidden while docked, and on Android
  16.1+ the window asks for keyboard capture so SUPER reaches Hyprland. In
  Samsung DeX, Android owns window placement and focus. Configure automatic
  dock opening and display options in **Home settings → Dock & DeX**.
- **Unplug.** Android migrates the window back to the built-in display, the app
  writes `mobile`, and the shell switches back in place.
- **The pin.** The dock decides by default; **Desktop settings → Interface Mode**
  (or writing `desktop`, `mobile`, or `auto` to `~/.config/omdroid/ui-pin`)
  overrides it.
- **Keyboard and mouse outside DeX.** On devices whose Android has no desktop
  mode, Omdroid's accessibility service routes physical keyboards and pointers
  to the external monitor while docked; undocking, locking the screen, or
  entering DeX hands everything back to Android immediately.

The host/guest display contract is in `docs/omarchy/launch-contract.md` §5 and §8.

## Omdroid: the desktop

Arch Linux ARM with [Omarchy](https://omarchy.org) 4.6.3 -- Hyprland plus the
Quickshell-based Omarchy shell -- drawn into an Android window. It is not a
native compositor and not a virtual machine. The chain is: Android surface ->
the X server embedded in the app (`DISPLAY=:0`) -> cage on the pixman renderer ->
Hyprland -> the shell and your windows.

<img src="docs/media/omdroid-demo.gif" width="800" alt="Seventeen seconds of the running session: the empty Omarchy desktop with its bar and wallpaper, three terminals opening and tiling (fastfetch, the session's processes and theme list, the kernel and Hyprland versions), then the Omarchy menu opening and closing">

The recording was taken on the test tablet from inside the session, through
Hyprland's own screencopy at about 3.6 frames per second
(`docs/omarchy/tools/demo-capture.sh`), so it shows what the compositor draws.
Android's side -- the splash and the extra-key bar under the desktop -- is not in
it; the screenshots below are Android's own.

Three constraints shape the stack, and they explain most of the odd decisions in
this repository:

- **No DRM node.** An Android app gets no `/dev/dri`, so a VRAM-backed compositor
  cannot start, and Hyprland has no X11 backend. Something has to be Hyprland's
  parent and speak X11 to the app: that is cage.
- **No SysV shared memory.** weston's X11 backend dies on `shmget`, so cage
  presents through the X Present extension instead, on the pixman renderer.
- **No systemd.** proot cannot be PID 1, so Hyprland is exec'd directly under
  `dbus-run-session` with a restricted session bus, and the Omarchy user units
  never start. NetworkManager, polkit and every `systemctl` call fail; the
  desktop, the bar and the wallpaper do not depend on them.

The launch is a handshake, not a timer. The app wipes the guest's
`XDG_RUNTIME_DIR`, starts the X server and the proot guest with
`/etc/phoshdroid/start.sh`, which builds the shell's plugin index and execs
`cage -- session-child.sh`; that waits, bounded and with no fixed sleep, until
cage's window equals the X root, then execs Hyprland. A watcher writes a ready
marker once Hyprland answers and the bar and background layers fit the monitor,
and only then does the app bring the display to the front -- with a 25 s fallback
for an older guest image, a hard cap of 120 s, and an immediate give-up if the
session process died.

The X root is the only authority on the screen size; the app's prediction is a
hint the guest never trusts. An odd root is normal (3200x1971 on the tablet,
because the extra-key bar takes the rest), and the guest rounds each side down to
even for cage's window. Rotation and folding change the root while the session
runs: no session restart and no user action, only the shell restarts, which
blinks the bar and the wallpaper for two or three seconds.

![Cold starts at six screen sizes, drawn to the same scale](docs/screenshots/screen-sizes.jpg)

**Touch.** A finger reaches the guest as an X11 touch event, and cage forwards it
to Hyprland as a Wayland touch device through Omdroid's patched aquamarine
backend (see `rootfs/graphics-runtime/README.md`). A tap lands within one screen
pixel of the finger, swipes and long presses arrive as `wl_touch`, and two
fingers arrive as two points.

**Keyboard.** A hardware keyboard is intercepted before Android sees it by
Termux:X11's accessibility service, which the app enables itself at launch. The
one thing it needs from outside is `WRITE_SECURE_SETTINGS`, which `install.sh`
grants. Every key is sent to the guest as a scancode, so the guest's keymap owns
layout and repeat, and SUPER, Alt+Tab and Esc reach Hyprland instead of Android's
drawer, recents and back gesture.

**Soft keyboard.** Android's keyboard is raised when a guest text field takes
focus and hidden when it loses it, and the desktop shrinks rather than being
overlaid: the app applies the inset at the start of Android's animation, and the
guest's helpers follow the new X root, re-laying out the bar and panels without
restarting the shell. Focus is detected by a Wayland input-method client, an
AT-SPI accessibility watcher and a Hyprland cursor-shape plugin, so Wayland,
GTK/Qt and X11 apps each have a path. The X11 path is the newest and least proven
part.

## Mobile UI

Inside Omarchy Desktop, the guest ships a phone-shaped touch UI built from five
plugin trees vendored from [Omamobile](https://github.com/derekross/omamobile)
(MIT; upstream commit and every local change in
`rootfs/overlay/etc/phoshdroid/omamobile/SOURCE.md`): a 44 px status bar, a
pull-down quick-settings sheet, a dock with an app drawer and a home pill, an
edge-swipe back gesture that sends Escape to the focused window, and a recent-apps
switcher. Type is 16 px (stock 12), controls are 44 px (stock 28), windows tile
with no gaps, and the pointer hides after a touch.

Choose **Desktop settings → Interface Mode** (or write `mobile`, `desktop`, or
`auto` to `~/.config/omdroid/ui-pin`) to follow the display/keyboard or pin one
mode. Under proot the switcher's cards show each app's icon and window title
rather than live window copies, because live copies need a dmabuf version
Hyprland does not offer here. Quick settings reads Android's own Wi-Fi and
Bluetooth state, dims hardware backends the guest lacks with their reason, and
drives volume, Do Not Disturb, dark theme, clipboard (text), screenshot,
rotation, autorotate and stay-awake.

<img src="docs/screenshots/mobile-desktop.jpg" width="800" alt="The mobile UI's home screen on the tablet: the 44 px bar with a clock and a Wi-Fi-off icon, the wallpaper, and the Search apps dock above Android's extra-key bar">
<img src="docs/screenshots/mobile-quicksettings.jpg" width="800" alt="The expanded quick-settings sheet: three columns of tiles on page one, every missing backend dimmed with its reason, and the notification shade">

## Shared storage

Files cross between Android and the guest in both directions, through two
separate mechanisms.

- **Android to desktop (`~/Phone`).** When storage sharing is on, the host
  bind-mounts `/sdcard` at `/home/omarchy/Phone` in the guest. At session start
  the guest pins `file:///home/omarchy/Phone` in the file manager's bookmarks as
  **Omdroid Phone**, and removes that line when sharing is turned off unless you
  edited it. Sharing is **on by default** (Settings -> Storage -> *Share Android
  storage*).
- **Desktop to Android (Files app).** The guest home `/home/omarchy` appears in
  Android's Files app and any system document picker as a storage root called
  **Omdroid** (or **Omdroid Home** on `-PhomePreview=true` installs), served by
  `OmdroidDocumentsProvider`. It supports reading, writing, creating, deleting
  and renaming, resolves symlinks in guest space so nothing outside
  `/home/omarchy` can be reached, and needs no switch and no grant.
- **The grant.** Full access to `/sdcard` requires `MANAGE_EXTERNAL_STORAGE`,
  which `install.sh` grants over adb. Without it, mode `on` still binds `/sdcard`
  but the guest sees only the app's own directories plus `Android/data` and
  `Android/obb`. To allow the full tree by hand, use Android Settings -> Special
  app access -> All files access.

The binds, the mode rule and the provider's path rules are in
`docs/omarchy/launch-contract.md` §10.

## Omdroid Agent: local AI with no account

Available both as the **Agent** tile inside Omdroid and as the standalone
**Omdroid Agent** APK (`com.phoshdroid.tensorfold`), Agent ships a headless Arch
runtime with Python 3, bash, the Vulkan loader and the freedreno driver, a
`llama-server` build from llama.cpp `b12977` (aarch64) with
[smolmaxxing](https://github.com/ashhart/smolmaxxing)'s MoE expert pager, a small
chat proxy, and a WebView UI. Nothing leaves the device for inference: the engine
listens on a unix socket inside the guest, the proxy serves the UI on loopback,
and there is no account, no key and no telemetry.

**What it runs today.** Qwen4-35B-A3B at `UD-IQ2_XXS` from
[`unsloth/Qwen4-35B-A3B-GGUF`](https://huggingface.co/unsloth/Qwen4-35B-A3B-GGUF),
23.4 GB across two GGUF shards, through llama.cpp's `qwen4exp` architecture. The
model is far larger than the phone's RAM, which is the point: the pager keeps a
small pool of experts resident and demand-loads the rest from flash, so the
server holds about 4.5 GiB while the 23.4 GB file stays on its mmap. On a Galaxy
Z Fold that measured **8.8 tokens/s generation and 10.2 tokens/s prompt
evaluation**, with a cold load of about seven minutes. The weights live in the
app's own storage, `files/models/agent/<dir>/`, which binds read-only into the
guest at `/home/omarchy/models` for the session; a copy dropped inside the guest's
own `~/models` is moved there once, at the next start. Download the entry from the
model picker (it is a 23.4 GB download; use Wi-Fi). The app checks the exact byte
size of each shard before it offers the model.

The same app also carries the smaller TensorFold backend, which serves the
Qwen3.5 models in the catalogue (1.4 and 5.6 GiB) through a Vulkan compute engine
rather than llama.cpp, for when a big MoE is the wrong tool.

**The chat & voice.** The agent's window draws in JetBrains Mono with numbered
turns, hairline rules instead of bubbles, streaming answers with a stats line
(`tok/s`, `ttft`, token count), search (`Ctrl/Cmd K`), new chat (`Ctrl/Cmd Shift O`),
and optional microphone dictation with sentence-by-sentence spoken replies and
hands-free mode (requesting `RECORD_AUDIO` only when you tap the mic).

**Saved & baked instruction prefix state.** Prefilling the agent's 982-token
instruction prefix was 93 % of startup wait. The proxy saves that slot to disk
after warm-up with a content-addressed key + sha256 sidecar, and the standalone
Agent APK can also ship a pre-baked 290 MB seed from `rootfs/prefix-seed/`. On
the owner's foldable, first-start engine readiness fell from **95.2 s** (5.57 s
weights + 89.5 s prefill) to **6.27 s** with the shipped seed (5.29 s load +
restored state + 0.45 s tail).

Two things about the plumbing are worth knowing because they look like bugs:

- **The engine talks over a unix socket, not a port.** Loopback TCP to a listener
  started inside the guest hangs on Android; `llama-server` listens on
  `/run/user/1000/omdroid-llama.sock` and the proxy connects over `unix:`.
  (`OMDROID_AI_ENGINE_TRANSPORT=tcp` restores TCP for Linux desktop testing.)
- **The llama.cpp backend needs 4 KiB memory pages.** The expert pager overlays
  experts at 4 KiB boundaries and aborts on a 16 KiB-page kernel; the app hides
  llama.cpp entries on 16 KiB kernels while TensorFold models remain available.

## What is measured

Most rows below were measured on one tablet: a Xiaomi Pad 8 Pro, Android 16/17
with HyperOS, Snapdragon SM8750P with an Adreno GPU, a 3200x2136 panel and 12 GB
of RAM. The keyboard rows and the agent's rows were measured on the owner's
Samsung Galaxy Z Fold.

| Claim | How it was measured | Result |
| --- | --- | --- |
| A cold start hands over to the desktop by itself, five times in a row | `coldstart.sh 5` | unaided 5/5 at 2.9-3.0 s, desktop drawn at 2.4-2.5 s, no restart |
| A clean install extracts the guest in 14.5 s and hands over by itself | uninstall, `install.sh`, one cold start | bootstrap 4.3 s, rootfs 10.2 s, ready marker 25.1 s |
| A cold start opens no Android settings page | every activity on top during five runs | only `LauncherActivity`, then the X activity |
| Seven screen sizes, from a small phone to the native panel, odd height included | one cold start per row with the display overridden | 7/7 PASS, X root equal to the prediction |
| A live size change is followed by restarting only the shell | guest watcher log and layer sizes | background layer back at the new size 2.4 s later, window stayed open |
| A finger tap lands where it is put | a `wl_touch` logging layer surface, one tap per point | 8/8, each within 1 screen px (a constant -1 px from the X11 hop) |
| Two fingers reach a client as two touch points | synthetic `uinput` multi-touch, `touchlog` reading | ids 0 and 1 down at once, 42 motions, both tracked |
| The mobile gestures work as quick swipes | `input touchscreen swipe`, 100-200 ms each | 7/7 gestures |
| A hardware keyboard drives Omarchy | `uhid` HID keyboard through the key interceptor | SUPER+2/1/3 switch workspaces, SUPER+Return opens `foot`, Alt+Tab flips focus, Android never fires |
| The soft keyboard shrinks the desktop and does not restart the shell | synthetic focus record, host and guest timestamps on one clock | resize in 133 ms at animation start, desk ready in 202 ms, same Quickshell process |
| Plugging in a monitor moves the running desktop there, unplugging brings it back | Android's simulated 1920x1080 display, five cycles; then a real dock with a 3440x1440 monitor | same X activity moved, no relaunch, the open `foot` window kept throughout |
| A docked keyboard and mouse drive Omarchy | `uhid` devices with Android Settings focused; then a real keyboard and trackpad | typing and the pointer reached the monitor, not Settings |
| Standalone App Store opens as a native Home Wayland window | live launch from Omdroid Home drawer on Mi Pad (`11.28`) | first Linux frame in 850 ms, clean Escape exit |
| `sudo` runs as fake root | `sudo id` in the live session | `uid=0(root)`, `pacman -Q` exit 0 |
| `yay` builds and installs an AUR package | `yay -S cbonsai`, run it, remove it | `yay` installed itself in 1 min 28 s, then `cbonsai` built and ran |
| Qwen4-35B-A3B runs on a phone | real `llama-server` + real proxy in the guest, one streamed completion | health 200, answer streamed to the end, 8.8 tok/s generation, 10.2 tok/s prompt eval, no process left behind |
| A first start unpacks the guest image in one streaming pass | the app's own extractor classes on the Fold under `app_process`, medians of 3-7 runs | 16.2 s plus a payload copy becomes about 8.1 s (prefix 0.94 s, host runtime 0.94 s, guest image 8.07 s); in-app start PENDING |
| The agent skips the 982-token prefill after the first start | the phone's `ai.log`, `0.1.22-alpha-test` | engine ready 95.2 s (5.57 s weights, 89.5 s prefill at 11 tok/s), then 6.2 s (5.35 s load, state restored, 4-token tail in 0.46 s) |
| The instructions' prefilled state ships in the Agent APK | first start on the phone with nothing saved, `0.1.23-alpha-test`, the phone's `ai.log` and logcat | engine ready 6.27 s (5.29 s load, shipped state restored, 4-token tail in 0.45 s) against 95.2 s without it; seed copied into the guest in 0.62 s, once |

The full evidence, per row, with the log lines and the reports they come from, is
in `docs/omarchy/` -- the `r*`-report files for the desktop rounds and
`llamacpp-backend.md`, `llamacpp-unix-socket.md` and `qwen4-llamacpp.md` for the
agent.

![The tablet's screen right after a cold start: the bar, the wallpaper, Hyprland's two start-up banners, and Android's extra-key bar under the desktop](docs/screenshots/desktop.jpg)

## Requirements

- Android 12 (API 31) or newer, arm64.
- **Android 12 (API 31) before QPR3:** the platform has no
  `settings_enable_monitor_phantom_procs` switch and caps an app's child processes
  at 32 regardless of that setting. Raise the limit once over adb (the installer
  does this on API 31):
  `adb shell device_config set_sync_disabled_for_tests persistent && adb shell device_config put activity_manager max_phantom_processes 2147483647`.
  Without it, opening a Chromium web app such as X can push the session past 32
  processes and Android kills cage, Hyprland and the browser (session exit 137).
- **Omdroid (Home & Desktop):** a Qualcomm Adreno GPU for the accelerated path
  (Mesa KGSL). Without it the guest falls back to software rendering
  (`swrast`/`pixman`); there is no virgl route, because the payload contains no
  `virpipe` driver. About **6.5 GB** free in the app's private storage: the APK
  carries a zstd guest image that expands to about 3.5 GB, and the app refuses to
  extract with less room.
- **Omdroid Agent:** about **3 GB** free for the guest image (about 980 MB
  extracted), about 290 MB once for the baked instructions state described above,
  and 24 GB more for the Qwen4 weights if you download the big model. A 4 KiB-page
  kernel for the llama.cpp backend. 12 GB of RAM is the reference device.
- **No account, no telemetry, no network for local inference.** The agent's proxy
  and engine live inside the guest; outbound traffic is only what you explicitly
  request (model downloads, Steam, web shortcuts, or package installs).
- Sideloading: the full Omdroid APK is about 1.2 GB, the standalone Agent APK
  about 350–686 MB (depending on whether the baked prefix seed is included).

## Build from source

```bash
git clone --recursive https://github.com/zweck/omdroid.git
cd omdroid
git config core.hooksPath .githooks     # optional: pre-push runs the unit tests
```

The two guest images are separate artifacts, and each flavour stages only the one
it ships. Set `OMDROID_GRAPHICS_PACKAGE`, `OMDROID_GRAPHICS_KEY` and
`OMDROID_GRAPHICS_FINGERPRINT` to the reviewed signed graphics artifact and its
public key before packaging; see [the runtime build instructions](rootfs/graphics-runtime/README.md).

```bash
./rootfs/package-omarchy-rootfs.sh                    # desktop guest -> rootfs.bin (long)
./rootfs/package-omarchy-rootfs.sh --variant agent    # agent guest -> rootfs-agent.bin
./rootfs/build-bootstrap.sh                           # Termux prefix + jniLibs + bootstrap.bin
./gradlew :app:assembleOmdroidDebug                   # default Omdroid (Home + Desktop + Native games, com.phoshdroid.app)
./gradlew :games:assembleDebug                        # optional Omdroid Games companion (com.phoshdroid.games)
./gradlew :app:assembleTensorfoldDebug                # standalone Omdroid Agent (com.phoshdroid.tensorfold)
```

For existing preview devices installed under `com.phoshdroid.home`, pass
`-PhomePreview=true` to keep that package ID and update in place:

```bash
./gradlew -PhomePreview=true :app:assembleOmdroidDebug
```

`docs/omarchy/tools/build-chain.sh` is the full Omdroid build end to end: it
repacks the guest, verifies the overlay inside the image, deletes the old APK,
assembles and runs the unit tests. The toolchain is JDK 17, Gradle 9.5.0, AGP
9.3.3 and AGP's built-in Kotlin 2.4.21, with `compileSdk` 37.2, `targetSdk` 35,
`minSdk` 31 and host NDK 27.2.12479018 (used for both `libwlbridge.so` and
`libomdroid-native.so`). The embedded X11 module uses NDK 29.

Four packaging notes. The guest packager caches the upstream bundle in
`~/omarchy-payload` (override with `OMARCHY_PAYLOAD_DIR`), so it is not tied to one
machine. Only the debug variant is usable: `compressReleaseAssets` runs out of
memory on the multi-gigabyte asset, and a release build signs with the debug
keystore anyway. Delete the old APK before assembling after an asset change, or
the package step appends to it and the next APK is twice the size;
`build-chain.sh` does that for you. The build fails, by design, when a flavour's
guest image is present but wrong -- `verifyOmdroidAssets` and
`verifyTensorfoldGuestImage` read the staged tree, so a regression in the asset
staging is caught on the host, not on the phone.

The CI gate runs `./gradlew :app:lintDebug :games:lintDebug`, `./gradlew :app:test`,
embedded X11/terminal tests, native-runtime ARM64 hot-path checks, Apex SR 2
shader checks, and the guest/Home/Steam/Store script harnesses. CI does not
assemble an APK because the guest assets are too large for it.

How the pieces fit together is in `docs/omarchy/ARCHITECTURE.md`; the host/guest
interface -- which neither side changes alone -- is
`docs/omarchy/launch-contract.md`; Home guides live in `docs/omarchy/home-drag.md`,
`docs/omarchy/home-wayland.md` and `docs/omarchy/home-steam.md`; the agent's
engine, launch flags and catalogue schema are in `docs/omarchy/llamacpp-backend.md`,
with the socket decision in `docs/omarchy/llamacpp-unix-socket.md` and the sizing
research in `docs/omarchy/qwen4-llamacpp.md`.

## Developing and debugging on a device

Every script takes the device from the `TABLET_SERIAL` environment variable (its
adb serial) and stops if it is not set, so a second attached device is never
picked by accident. The scripts are in `docs/omarchy/tools/`. A cold start
re-syncs the guest's `/etc/phoshdroid` files from the APK, so a fix pushed in by
hand lasts only until the next start unless the APK carries it.

| Tool | What it does |
| --- | --- |
| `probe.sh` | One adb round trip: the X root, cage's window, the Hyprland monitor, every layer surface, the client count and the ready marker, then `VERDICT: PASS` or the link in the chain that is wrong. |
| `coldstart.sh` | Cold-starts the app the way the launcher icon does, times the hand-over and the desktop, screenshots each run. |
| `screen.sh` | Emulates other screens with Android's own overrides: `set <W>x<H> <dpi>`, `rot <0\|1\|2\|3\|auto>`, `reset`, `show`. |
| `hc.sh` / `sx.sh` / `gx.sh` | `hyprctl` against the live session; a shell command inside the live session; a shell command in the guest with no session needed. |
| `install.sh` | Tries `pm install` from `/data/local/tmp` first, falls back to the on-device installer, grants the permissions, raises the Android 12 phantom-process limit, and proves the installed APK is the local one. |
| `ai-mode-test.sh` | Runs the agent's guest scripts and the proxy against stand-ins, including the engine launch and the pager environment. |
| `test_llamacpp_backend.py` | The proxy's SSE handling, the guest script's argv and refusals, and the committed `llama-server` under qemu-user. |
| `build-chain.sh` | Repacks the guest image, checks the overlay scripts inside it, assembles the APK, runs the unit tests. |

`touchlog.c`, `shot.sh`, `bartest.py`, `focustest.py`, `xtap.py`, `pixdiff.py`,
`demo-capture.sh` and the rest are described in their own files.

## Project layout

- `app/` -- the Kotlin/C app: mixed Android/Omarchy Home launcher, in-process
  Wayland server (`dev/omalauncher/wayland/`) and EGL/GLESv3 renderer + Apex SR 2
  shaders (`app/src/main/cpp/homewindow/`), Steam library/downloads/launchers,
  desktop bootstrap, keyboard capture, asset extraction, proot service, settings,
  and the local AI agent UI. `app/src/omdroid/` holds the default Home manifest,
  starter app catalog (`home-apps.json`) and 24 theme wallpapers;
  `app/src/homePreview/` keeps the thin `-PhomePreview=true` override.
- `games/` & `game-window/` -- the optional `com.phoshdroid.games` Android Game
  Mode companion and its shared AIDL surface/input contract.
- `rootfs/` -- the guest packager `package-omarchy-rootfs.sh`, the ARM64
  seccomp-BPF native game loader (`rootfs/native-runtime/`), Steam/Wine gamepad
  helpers (`rootfs/steam-runtime/`), the signed graphics cohort builder
  (`rootfs/graphics-runtime/`), and the overlay copied into the guest: `start.sh`,
  `session-child.sh`, `fit-x11.py`, `omarchy-watch.py`,
  `omarchy-plugin-index.sh`, `omdroid-ui.sh`, `ai/`, `omamobile/`, `complete/`
  (including standalone Home windows and Steam helpers), `lib/` and `fake-proc/`.
- `termux-x11/` -- the X server; `termux-app/` -- emulator and shared libraries.
  Both are submodules on the `phoshdroid-integration` branch.
- `docs/omarchy/` -- architecture, the launch contract, Home/Steam guides, the
  round reports and the tools; `docs/brand/` -- the logo generator and its outputs.

## Branding

The mark is an Android-style head with two antenna stubs inside a square frame
that has a single break in its bottom edge, next to a heavy block wordmark.
Everything is generated from ASCII bitmaps by `docs/brand/build_brand.py`, which
writes the SVGs, the PNGs, the contact sheets, the staged Android icon resources
and the terminal version:

```
▄███████▄  ██████   ██████  ███████▄   ███████▄   ▄███████▄  ███  ███████▄
███▀▀▀███  ███ ███ ███ ███  ███▀▀▀███  ███   ███  ███▀▀▀███  ███  ███▀▀▀███
███   ███  ███  █████  ███  ███   ███  ███▀███▀   ███   ███  ███  ███   ███
███▄▄▄███  ███   ███   ███  ███▄▄▄███  ███  ███   ███▄▄▄███  ███  ███▄▄▄███
▀███████▀  ███   ███   ███  ███████▀   ███   ███  ▀███████▀  ███  ███████▀
```

## Known limits

**General**

- The default Android package id is still `com.phoshdroid.app`, the name it had
  as Phoshdroid, so existing Omdroid installs upgrade cleanly in place into the
  mixed Home + Desktop app. Preview installs on `com.phoshdroid.home` keep
  separate storage and can continue updating via `-PhomePreview=true`.
- The opt-in Native game runtime (`libomdroid-native.so`) applies only to private
  game windows (`HomeWindowService` for Steam titles and The Powder Toy); Desktop,
  Terminal, Agent, the broker, and regular Linux windows remain on PRoot.
- On the tested Galaxy Z Fold, Android recognised `com.phoshdroid.games` as a
  game, while Samsung's own game service did not; a Game Mode performance boost
  remains unverified.

**Agent**

- **Voice has not been judged on a phone.** The r20 chat has run on the owner's
  foldable (`0.1.22-alpha-test` and `0.1.23-alpha-test`), but the voice bridge's
  chunking ran against a harness and a stand-in bridge; real microphone capture,
  the recogniser's cadence, text-to-speech and the splash's motion have not been
  judged on hardware.
- **The Qwen4 numbers come from one device.** 8.8 tok/s generation, 10.2 tok/s
  prompt evaluation and a seven-minute cold load were measured on a Galaxy Z Fold
  with 12 GB of RAM. A slower phone, a hotter phone or less free RAM changes all
  three, and the low-memory killer ends a run with exit 137 rather than a slow one.
- **The model is 23.4 GB on disk and the download is unglamorous.** There is no
  resume across a cancelled download, and the app verifies the shard sizes, not
  their contents, when it decides whether the model is installed.
- **A 16 KiB page size hides the llama.cpp backend entirely** (see above). This is
  a deliberate refusal, not a bug.
- The pager's `O_DIRECT` reopen of the GGUF under proot on encrypted storage is the
  part most likely to break on hardware other than the reference device; it fails
  loudly (`Exited (134)` with the log tail) rather than hanging.
- The TensorFold backend's models are older and smaller; the catalogue entry for
  the 2B model is expected-but-untested, and a model is only listed once it
  generates coherent text on a device.

**Desktop**

- No systemd inside the guest: `systemctl` fails, NetworkManager and polkit are
  absent, and the Omarchy user units never start.
- `sudo` exists and never asks for a password, but it is fake root: a second proot
  of the same guest runs as root behind a unix socket and everything still runs as
  the Android app's uid inside its private storage. Anything needing real root
  still fails, `systemctl` above all.
- Do not upgrade the guest. A bare `yay` means `yay -Syu`, and a full upgrade
  breaks the desktop, because its Hyprland, aquamarine and Mesa in `/opt` are
  custom builds pinned against the image's libraries. The `yay` shim and the root
  broker refuse it (`OMDROID_ALLOW_UPGRADE=1` overrides); the repair for a broken
  upgrade is a fresh guest.
- Browsers and Electron apps cannot use a setuid sandbox under proot, because
  nothing in the guest can be root-owned. Brave gets a flags file with
  `--no-sandbox` from the session hook, and every Chromium-family browser or
  Electron app needs the same treatment.
- Tools that walk `/sys/devices` do not run, and `/proc/stat`, `meminfo`,
  `loadavg`, `uptime` and `cpuinfo` are static stand-ins, so load and memory
  figures read from them are not live.
- A change of display density while the app runs keeps the bottom gap computed at
  launch: a black strip stays between the desktop and the extra-key bar until the
  next launch.
- Every start shows two Hyprland warning banners for a few seconds. They are in
  every cold-start screenshot above and are not yet silenced.
- Soft-keyboard focus detection for X11 apps is the least proven part of the input
  path: the cursor-shape plugin loads and writes its record, but no X11 client has
  flipped it on hardware yet, and accessibility coverage of Chromium is
  unconfirmed. `OMDROID_TEXT_FOCUS_CURSOR=0` in `~/.config/omdroid/session.env`
  disables the plugin.
- An existing install that explicitly stored `auto` for storage sharing keeps
  `auto` rather than switching to `on`; with all-files access held the behaviour is
  identical.
- The idle lock fires and nothing locks: under proot the lock timer runs
  `omarchy-system-lock`, it exits 0, and the shell never reports a locked session.

## Troubleshooting

**The desktop session stops unexpectedly with exit 137 when a browser or web app opens (Android 12).**
Android 12 before QPR3 enforces its 32-child-process limit in `PhantomProcessList`
even when `settings_enable_monitor_phantom_procs=false` is already set. Run the
following from a computer with USB debugging on, then restart the app:
`adb shell device_config set_sync_disabled_for_tests persistent && adb shell device_config put activity_manager max_phantom_processes 2147483647`.
`adb shell device_config get activity_manager max_phantom_processes` should return
`2147483647`. `docs/omarchy/tools/install.sh` runs this on API 31.

**Games shows Waiting for Steam.** Open Steam to check for a sign-in or install
prompt. Use **Downloads → Connect** if the background client stopped, and check
the active queue before requesting the game again.

**The bar is empty and there is no wallpaper.** In proot mode Quickshell reads a
plugin index file instead of scanning the filesystem, and upstream only writes
that file when `uname -r` mentions PRoot, which proot-distro does not. The session
script builds it before the shell starts. A plugin installed during a session does
not appear until the next session, because the index is built once per start.

**`adb install` says `INSTALL_FAILED_USER_RESTRICTED`.** HyperOS and MIUI refuse
adb installs. Use `docs/omarchy/tools/install.sh`, which tries `pm install -r -t`
from `/data/local/tmp` first and falls back to Android's own package installer.

**The agent's engine never becomes ready.** The app's readiness poll waits for the
proxy to answer `/api/status` with a 200, which only happens when the engine answers
over the socket. Check `~/.local/state/omdroid/ai.log` in the guest for the launch
line, the load progress and the pager statistics, and check `getconf PAGESIZE` in
the guest: anything but 4096 cannot run the llama.cpp backend.

## Coding agents

In `desktop` UI mode, the native Omarchy agents bar widget can show Codex usage and
launch its standalone CLI in the guest. The default `mobile` UI uses `omamobile.bar`,
which hosts no widget panels; set `~/.config/omdroid/ui` and
`~/.config/omdroid/ui-pin` to `desktop` to use the panel. Local command execution
requires explicit consent, because Codex's Linux sandbox cannot run under Android
PRoot. See the [coding agents guide](docs/omarchy/agents.md) for setup, the access
boundary, and how to revoke consent or disable the integration.

## Credits

Omdroid is glue around other people's open source work. The projects it is built
on, and the licence each is distributed under:

**Home & standalone windows**

- [**Omalauncher**](https://github.com/SimonSchubert/omalauncher) -- the
  in-process Android Wayland server adapted for Omdroid's standalone Linux and
  Steam windows. MIT, with the upstream notice packaged in
  `app/src/main/assets/home-licenses/omalauncher.txt`.

**The desktop**

- [**Omarchy**](https://github.com/basecamp/omarchy) -- the desktop itself: the
  shell, themes, menus, commands and Hyprland configuration the guest runs. MIT
  (notice in `app/src/omdroid/assets/home-licenses/omarchy.txt`).
- [**BlackFireAlex/omarchy-android**](https://github.com/BlackFireAlex/omarchy-android)
  -- the work that made Omarchy run under proot on Android at all: the Arch Linux
  ARM guest image, the proot compatibility fixes, and the patched Hyprland,
  aquamarine and Mesa builds Omdroid ships in its guest. MIT.
- [**Hyprland**](https://hyprland.org) -- the Wayland compositor, run
  nested. BSD-3-Clause.
- [**aquamarine**](https://github.com/hyprwm/aquamarine) -- Hyprland's backend
  library. BSD-3-Clause; Omdroid ships it with patches adding the Wayland touch
  device.
- [**Quickshell**](https://quickshell.org) -- the QML shell toolkit the Omarchy
  shell is built on. LGPL-3.0, on [**Qt 6**](https://www.qt.io/) (LGPL-3.0 /
  GPL-3.0).
- [**Mesa**](https://mesa3d.org), through
  [**lfdevs/mesa-for-android-container**](https://github.com/lfdevs/mesa-for-android-container)
  -- the Turnip/freedreno GPU drivers that talk to the Adreno GPU through KGSL. MIT
  and BSD-3-Clause.
- [**Omamobile**](https://github.com/derekross/omamobile) -- the phone bar, quick
  settings, launcher, back gesture and recent-apps switcher of the mobile UI. MIT;
  five plugin trees are vendored, with the local changes listed in
  `rootfs/overlay/etc/phoshdroid/omamobile/SOURCE.md`.

**The local AI**

- [**llama.cpp**](https://github.com/ggml-org/llama.cpp) -- the inference server
  the agent runs, `b12977` for aarch64. MIT, with the licence texts beside the
  binary in `rootfs/overlay/etc/phoshdroid/ai/bin/licenses/`.
- [**smolmaxxing**](https://github.com/hyperionaidev/smolmaxxing) -- the MoE expert
  pager that makes a 23.4 GB model runnable in 4.5 GiB of RAM. MIT.
- [**TensorFold**](https://github.com/ashhart/TensorFold) -- the Vulkan compute
  engine (`vulkan_tf`) behind the smaller models in the catalogue. Apache-2.0,
  with a local Adreno patch in `docs/omarchy/patches/`.
- **Qwen4-35B-A3B** (`unsloth` GGUF builds) -- the model itself. Apache-2.0.
- [**nlohmann/json**](https://github.com/nlohmann/json) and
  [**cpp-httplib**](https://github.com/yhirose/cpp-httplib) -- linked into
  `llama-server`. MIT.

**Between Android and the desktop**

- [**Termux:X11**](https://github.com/termux/termux-x11) -- the X server embedded
  in the app, with its touch, keyboard and key-interceptor code. GPL-3.0. Omdroid
  builds a fork, [`zweck/termux-x11`](https://github.com/zweck/termux-x11)
  (`phoshdroid-integration` branch).
- [**Termux**](https://github.com/termux/termux-app) -- the terminal emulator and
  shared libraries the app uses. GPL-3.0 only, with Apache-2.0 parts. The app's own
  Termux prefix comes from
  [**termux-packages**](https://github.com/termux/termux-packages), each package
  under its own licence.
- [**PRoot**](https://proot-me.github.io/) (Termux's build) -- runs the whole guest
  as an unprivileged user inside the app, with no root needed. GPL-2.0.
- [**cage**](https://github.com/cage-kiosk/cage) on
  [**wlroots**](https://gitlab.freedesktop.org/wlroots/wlroots) -- the kiosk
  compositor that turns the X server's window into a Wayland output for Hyprland.
  Both MIT.
- [**Arch Linux ARM**](https://archlinuxarm.org) -- the guest distribution; every
  package in the guest keeps its own licence (texts under `/usr/share/licenses` in
  the guest).

**History**

- Omdroid began as Phoshdroid, which ran [**postmarketOS**](https://postmarketos.org)
  with [**Phosh**](https://gitlab.gnome.org/World/Phosh/phosh) the same way; the
  launcher and the proot setup grew out of that work.

Omdroid is not affiliated with Omarchy, Hyprland, Termux, llama.cpp or any of the
projects above.

## Licence

Omdroid is source-available under the [MIT + No Capture License (MITNC-1.1)](LICENSE)
(`LicenseRef-MITNC-1.1`). This licence covers the Omdroid code, documentation and
assets owned by Phil Hauser.

[`NOTICE`](NOTICE) preserves the MIT terms for earlier contributions by other
authors. The [third-party components](#credits), including the Termux submodules,
guest packages, models and inference engines, retain their own licences.
