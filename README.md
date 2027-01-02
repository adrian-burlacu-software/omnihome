<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/omdroid-logo-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/brand/omdroid-logo-light.svg">
    <img src="docs/brand/omdroid-logo-dark.svg" width="440" alt="Omdroid">
  </picture>
</p>

<p align="center">
  <strong>Mixed Android and Arch Linux for high-end unrooted Android devices: one launcher for Android apps,
  standalone Linux windows, a touch-first terminal, Steam games, local AI, and the full
  <a href="https://omarchy.org">Omarchy</a> 4.6.3 desktop.</strong>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/omdroid-suite-dark.svg">
    <source media="(prefers-color-scheme: light)" srcset="docs/brand/omdroid-suite-light.svg">
    <img src="docs/brand/omdroid-suite-dark.svg" width="520" alt="Omdroid unified four-app icon suite: Omdroid, Desktop, Games, and Agent">
  </picture>
</p>

<p align="center">
  <a href="#hardware-support--requirements">Hardware Support</a> ·
  <a href="#download">Download</a> ·
  <a href="#omdroid-home">Home</a> ·
  <a href="#standalone-linux-apps">Linux Apps</a> ·
  <a href="#dock-terminal">Terminal</a> ·
  <a href="#steam-games">Steam Games</a> ·
  <a href="#omarchy-desktop--docking">Desktop &amp; Docking</a> ·
  <a href="#omdroid-agent-local-ai">Local AI</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="#troubleshooting">Troubleshooting</a>
</p>

> [!IMPORTANT]
> **Recommended for higher-end Android devices only.**
> Omdroid runs a full Arch Linux ARM userland, nested Wayland/X11 compositor, Steam + Box64/FEX/Proton,
> and local LLMs inside an unrooted Android app. It is built and recommended for **flagship ARM64 phones
> and tablets with 12 GB+ RAM and fast UFS storage** — ideally **Qualcomm Snapdragon 8-series (Adreno GPU)**
> for full GPU acceleration. High-end non-Adreno flagships (Dimensity, Exynos, Tensor) and 8 GB devices
> work in compatibility mode; budget and mid-range phones (< 8 GB RAM) are not recommended.
> Check **Home settings → Device & hardware** inside the app for your device's live capability tier.

Pin Calculator, Files, Foot, or Write right beside your Android apps, switch between them in Recents,
scrub commands in the gesture-driven dock terminal, launch Steam games in private Wayland windows
(with an opt-in ARM64 seccomp-BPF native game runtime and Apex SR 2 upscaling), run private local AI,
or plug into a monitor for the full Omarchy 4.6.3 desktop. Everything runs locally on Arch Linux ARM
inside an ordinary Android app: no root, no unlocked bootloader, no Magisk, no virtual machine, no account.

<p align="center">
  <img src="docs/screenshots/home-launcher.jpg" width="48%" alt="Omdroid Home on Xiaomi Pad 8 Pro showing mixed Android and Linux pins, clock, numbered pages, and the four-pillar dock">
  <img src="docs/screenshots/desktop.jpg" width="48%" alt="Full Omarchy 4.6.3 desktop running at 3200x2136 on Xiaomi Pad 8 Pro with Tokyo Night wallpaper, top bar, and dock">
</p>
<p align="center">
  <img src="docs/screenshots/home-apps.jpg" width="32%" alt="Omdroid All Apps drawer filtered to Linux applications and Steam games">
  <img src="docs/screenshots/terminal.jpg" width="32%" alt="Omdroid Dock Terminal running Arch Linux ARM with Tokyo Night theme sync, gesture mode chip, and thumb-zone extra-keys bar">
  <img src="docs/screenshots/home-library.jpg" width="32%" alt="Omdroid Games library showing installed Steam titles The Witcher 3 and Transistor">
</p>

*Real hardware captures from a Xiaomi Pad 8 Pro (Snapdragon SM8750P, 12 GB RAM, 3200×2136).*

The repository builds three APKs from one codebase:

- **Omdroid** (`com.phoshdroid.app`) is the default all-in-one app: the mixed Android / Omarchy Home
  launcher, standalone Wayland Linux windows, touch-first dock terminal, Steam games, local AI Agent,
  and the full [Omarchy](https://omarchy.org) desktop (embedded Termux:X11 →
  [cage](https://github.com/cage-kiosk/cage) → [Hyprland](https://hyprland.org) → Quickshell, with no
  systemd anywhere). An optional `-PhomePreview=true` flag builds under `com.phoshdroid.home` for
  existing preview installs.
- **Omdroid Games** (`com.phoshdroid.games`) is an optional lightweight companion window that Android
  recognises as `CATEGORY_GAME` for Game Mode. It pairs with either `com.phoshdroid.app` or
  `com.phoshdroid.home` from the same signer and carries no Linux assets of its own.
- **Omdroid Agent** (`com.phoshdroid.tensorfold`) is a standalone headless local-AI APK: no compositor
  and no desktop, just enough Arch to run [llama.cpp](https://github.com/ggml-org/llama.cpp) (streaming
  a 35B-parameter MoE model from flash) and [TensorFold](https://github.com/ashhart/TensorFold) behind
  a local WebView chat UI.

Everything here is experimental. Read [Known limits](#known-limits) before installing anything, and
expect a phone-shaped Linux to break in interesting ways.

> [!WARNING]
> **Keep a backup outside the app.** The guest lives in the app's private storage.
> Uninstalling the app or clearing its data deletes the guest, your saves, downloaded weights,
> and everything inside it. Before updating in place, save your work, quit games, let Steam Cloud
> finish syncing, and close Desktop.

## Hardware support & requirements

Omdroid is designed for **higher-end ARM64 Android phones, foldables, and tablets** (Android 12 / API 31
through Android 17 / API 37). Every bundled host and guest native library (all 21 `.so` files in the APK)
is **16 KiB ELF LOAD-aligned** for modern Android 15–17 devices.

### Device tiers

| Tier | Hardware profile | Recommendation |
| --- | --- | --- |
| **Recommended (Flagship)** | **12 GB+ RAM**, native `arm64-v8a`, **Qualcomm Snapdragon 8-series** (Adreno 6xx/7xx/8xx with usable `/dev/kgsl-3d0`), 4 KiB pages, fast UFS 3.1/4.0 storage | **Best experience.** Full GPU-accelerated Desktop, DXVK/VKD3D Steam games, Native game runtime, Apex SR 2, and both local AI backends. |
| **High-end Compatible** | **8 GB+ RAM**, native `arm64-v8a` — including **MediaTek Dimensity** (Mali / Immortalis), **Samsung Exynos** (Xclipse), **Google Pixel Tensor** (Mali / PowerVR), **16 KiB-page kernels**, or **8 GB Snapdragon** flagships | **Supported with clear per-pillar limits.** Standalone Linux apps use Android's host GLES 3 on every GPU; Desktop and Steam fall back automatically to software rendering (`llvmpipe` / WineD3D) when KGSL is absent. |
| **Not Recommended** | **< 8 GB RAM**, Android Go / low-RAM devices, slow eMMC storage, or x86 / 32-bit devices | **Not recommended.** Omdroid applies automatic low-memory defaults (half resolution, 60 Hz cap, smaller caches) if launched on 4–6 GB ARM64 devices, but heavy apps, Steam, and large AI models will hit Android's low-memory killer. 32-bit and x86-primary devices are unsupported. |

### Hardware compatibility matrix by pillar

| Platform / Hardware | Home & Standalone Linux Apps | Dock Terminal | Omarchy Desktop & Docking | Steam Games | Local AI (Agent) |
| --- | --- | --- | --- | --- | --- |
| **Snapdragon 8-series (Adreno KGSL, 4 KiB pages, 12 GB+)** | Full (Android GLES 3) | Full | Full GPU accelerated (KGSL) | Full (DXVK/VKD3D, Native runtime, Apex SR 2) | Full (TensorFold Vulkan + llama.cpp CPU MoE) |
| **Snapdragon Adreno (16 KiB pages, Android 15–17)** | Full (all 21 `.so` 16 KiB aligned) | Full | Full GPU accelerated (KGSL) | Full (Native runtime tested on 4K & 16K kernels) | TensorFold Vulkan only (`llama.cpp` pager needs 4 KiB) |
| **MediaTek Dimensity (Mali / Immortalis, 4 KiB pages, 12 GB+)** | Full (Android GLES 3) | Full | Software `llvmpipe` (auto half-res) | Compatibility (WineD3D software · 2D/indie titles) | `llama.cpp` CPU MoE supported (TensorFold hidden) |
| **Samsung Exynos (Xclipse, 4 KiB pages, 12 GB+)** | Full (Android GLES 3) | Full | Software `llvmpipe` (auto half-res) | Compatibility (WineD3D software · 2D/indie titles) | `llama.cpp` CPU MoE supported (TensorFold hidden) |
| **Google Pixel Tensor (Mali / PowerVR)** | Full (Android GLES 3) | Full | Software `llvmpipe` (auto half-res) | Compatibility (WineD3D software · 2D/indie titles) | `llama.cpp` CPU on 4 KiB kernels; hidden on 16 KiB |
| **Foldables, Tablets & External Monitors** | Full live unfold/rotate/resize | Full live resize | Auto mobile/desktop layout; USB-C/HDMI DP, Samsung DeX, Ready For, Workstation | Full private 720p/540p window + Gamepad support | Full (docked runs up to 6 fast-core threads) |

### Storage & Android version requirements

- **Android 12 (API 31) or newer, native `arm64-v8a`.**
- **Android 12 (API 31) before QPR3:** Android caps child processes at 32 regardless of the developer
  toggle. Raise it once over adb (`docs/omarchy/tools/install.sh` does this automatically on API 31):
  `adb shell device_config set_sync_disabled_for_tests persistent && adb shell device_config put activity_manager max_phantom_processes 2147483647`.
- **Storage headroom:**
  - **Omdroid (Home & Desktop):** at least **6.5 GB** free in app private storage (the APK is ~1.2 GB
    and expands the zstd guest image to ~3.5 GB; the app refuses to extract with less headroom).
  - **Steam games:** allow ~4 GB for Steam + GE-Proton ARM64 setup, plus 20–100 GB+ for PC games.
  - **Omdroid Agent:** ~3 GB free for the standalone guest (~980 MB extracted), ~290 MB for the baked
    prefix seed, plus model weights (1.4 GB to 23.4 GB).
- **No account, no telemetry, no cloud inference.** Outbound traffic is only what you explicitly request
  (Steam, model downloads, package installs, or web shortcuts).

## Download

Release APKs are attached to [GitHub Releases](https://github.com/zweck/omdroid/releases).
There is no store listing: the full APK is about 1.2 GB, outside Play Store size limits.

| Package | Android package | What you get |
| --- | --- | --- |
| **Omdroid** (default) | `com.phoshdroid.app` | Mixed Android / Omarchy Home launcher, standalone Linux windows, touch-first terminal, Steam games, local AI, and the full Omarchy desktop in one APK. |
| **Omdroid Games** (optional) | `com.phoshdroid.games` | Lightweight Android Game Mode window companion; requires Omdroid from the same signer. |
| **Omdroid Agent** (standalone AI) | `com.phoshdroid.tensorfold` | Separate headless Arch environment dedicated to on-device AI. |

<details>
<summary>Latest published GitHub release checksums</summary>

| Package | Release | File | Size | sha256 |
| --- | --- | --- | --- | --- |
| **Omdroid** | [`v1.0.0`](https://github.com/zweck/omdroid/releases/tag/v1.0.0) | `omdroid-1.0.0.apk` | 1,231,033,179 bytes (1,174 MiB) | `96d95edf24a58596ab288097c3ccd1ffada793b909f5497f44a68917ec2b61d4` |
| **Omdroid Agent** (local AI) | [`v0.1.12-alpha`](https://github.com/zweck/omdroid/releases/tag/v0.1.12-alpha) | `omdroid-agent-0.1.12-alpha.apk` | 349,571,140 bytes (333 MiB) | `c391366277635597c53aa68bbc955835ea248ad242bd880bf9d844057e01cd89` |

</details>

Install with `adb install <file>.apk`, or open the APK from a file manager on the device. HyperOS and
MIUI refuse `adb install`; `docs/omarchy/tools/install.sh` works around that via `/data/local/tmp`,
grants the permissions Omdroid needs (`POST_NOTIFICATIONS`, `WRITE_SECURE_SETTINGS`, storage access),
and raises the Android 12 phantom-process limit on API 31. App data and your extracted guest survive an
in-place update with a compatible signature (note: `v1.0.0` switches from the alpha debug keystore to a
dedicated release certificate, so upgrading from `0.0.x-alpha` requires backing up external files and
reinstalling once; future `1.0.x+` releases update in place).

Omdroid began as Phoshdroid (postmarketOS + Phosh under the same package id). Uninstall Phoshdroid
before installing Omdroid.

## Omdroid Home

1. Open **Omdroid** from your existing launcher — **Omarchy Desktop** appears as a second launcher icon
   for the same installation. Linux guest extraction waits until your first Linux app, Terminal, Game,
   Agent, or Desktop launch.
2. Tap **All apps** to filter **All**, **Android**, **Linux**, and **Games** together, drag apps onto
   numbered pages or the dock, and use **+** for Android widgets. Type anywhere on Home or press
   **Ctrl+/** for instant search and commands.
3. Customise the look in **Home settings**: choose from all **24 Omarchy 4.6 themes** (with live
   **Sync theme with Desktop**), frosted glass blur, icon packs, custom photo wallpapers, **Dock & DeX**
   controls, and the live **Device & hardware** capability summary.
4. To make Omdroid your Android home screen, open **Home settings → Choose default home app**. Export
   and restore your layout under **Home settings → Launcher settings → Layout backup**.

## Standalone Linux apps

Open **Calculator**, **Files**, **Foot**, **Write**, **Media Player**, or **App Store** right alongside
Android apps and switch between them in Recents. Each Linux app runs in its own private Wayland window
(`HomeWindowActivity`, backed by an in-process Wayland server and `libwlbridge.so` on Android GLES 3,
so it works on every GPU vendor) while sharing one Linux home directory. Long-press any Linux app and
choose **Open in Omarchy Desktop** for apps that need X11 or full-desktop services.

- **Auto-IME & window controls:** Interactive terminals (**Foot**, **Neovim**) open Android's soft
  keyboard automatically and reopen it on tap. Tap with two fingers or press **Ctrl+Alt+Space** for
  **Toggle keyboard**, **Next window**, and **Close window**.
- **Cold standalone audio:** Media apps (**Media Player / mpv**, **Omacut**, **Omaview**) acquire and
  release the shared PulseAudio server on their own so video playback has audio even with Desktop closed
  and keeps playing if Desktop exits, while silent tools stay lightweight.
- **Document sharing:** Choose **Omdroid** in the Android document picker to browse `/home/omarchy`;
  standalone media tools receive a temporary read-only copy up to 256 MiB.

## Dock terminal

The persistent **Terminal** button in the dock opens a touch-first Arch Linux ARM shell (`WorkspaceTerminalActivity`)
backed by a shared PTY relay (tap **Take** or open Phone Terminal in Desktop to share the same shell and
working directory):

- **Canvas gestures:** Swipe in 4 directions for continuous stepped **arrow keys (`← → ↑ ↓`)** with
  axis-lock hysteresis (respecting `Ctrl`/`Alt`/`Shift` latches so `Ctrl` + swipe jumps word-by-word);
  **double-tap for `Tab`** completion; **two-finger drag** for scrollback; **two-finger tap for `Esc`**;
  **two-finger pinch** to resize font (`8sp–28sp`, persisted). Native long-press copy/paste and
  hardware mouse events pass straight through.
- **Thumb-zone extra-keys bar:** Sits directly above the soft keyboard (`2 rows` / `1 row` / `Hidden`
  in `⋮`) with sticky/locked `Ctrl`/`Alt`/`Shift`, swipe-up alternates (`~`, `⇤`, `^C`, `^D`, `Home`,
  `PgDn`, `PgUp`, `End`, `^Z`, `^L`, `^A`, `\`, `_`, `&`, `` ` ``), and a **`✛` thumb trackpad**.
- **Live Omarchy theme sync:** Renders in bundled JetBrains Mono and tracks all 24 Omarchy themes in
  Day and Night modes live, adapting cleanly across foldable cover/inner swaps, rotation, and DeX resize.
- **Fake root (`sudo`):** `sudo` talks to the companion root broker over a private socket so package
  installs and admin tasks work without real Android root.

## Steam games

1. **Browse & Connect.** Open **Games → Library** to read Steam's local cache, or **Store** to browse
   public listings on Android with Desktop closed. Choose **Connect** to sign in to Valve's ARM64 client
   in Omarchy.
2. **Download.** Return to **Library → Sync**, choose **Download**, and track progress under
   **Downloads** (leave Desktop running while transfers run; closing Desktop interrupts downloads).
3. **Controller.** Pair a physical Xbox/PlayStation/USB/Bluetooth controller in Android, tap the gamepad
   icon, and enable **Controller → Steam Input** before launching a game. Short `<60 ms` first button
   taps are preserved and replayed cleanly if Steam stays silent, while internal tablet pens, keyboard
   covers, and OEM uinput daemons are filtered out so they never falsely prompt as controllers.
4. **Play.** Launch directly from Home or Games. On Adreno, **Automatic** mode enables Omdroid's
   portable PE reader, `PROTON_ENABLE_WAYLAND=1`, and persistent VKD3D shader caching across all Windows
   Steam titles (both in private game windows and Desktop Steam), with a one-tap **GE-Proton ARM64**
   setup prompt for Windows manifests. If automatic KGSL compositor startup fails on an unfamiliar GPU,
   private game windows fall back once to software rendering automatically.

- **Graphics & Apex SR 2:** Under **Manage → Graphics**, pick **1280 × 720 · Standard** or
  **960 × 540 · Performance**, choose a frame limit, toggle DXVK HUD, and configure **Apex SR 2**
  spatial upscaling with live sharpness preview.
- **Opt-in Native game runtime (`libomdroid-native.so`):** Private game windows default to PRoot and can
  opt into Omdroid's in-process ARM64 seccomp-BPF + `SIGSYS` loader under **Games menu → Game runtime**
  after a live `--probe` (`OMDROID_NATIVE_OK`) passes — sharing the exact same Omarchy rootfs without
  `ptrace` syscall overhead.
- **Optional Android Game Mode:** Install the matching **Omdroid Games** (`com.phoshdroid.games`) APK
  and toggle **Games → sliders → Android game mode → Use Omdroid Games**.
- **Save and quit in-game** and let Steam Cloud finish before closing the window.

Detailed guides live in `docs/omarchy/home-drag.md`, `docs/omarchy/home-wayland.md`, and
`docs/omarchy/home-steam.md`.

## Omarchy desktop & docking

Arch Linux ARM with [Omarchy](https://omarchy.org) 4.6.3 — Hyprland plus the Quickshell-based Omarchy
shell — drawn into an Android window: Android surface → embedded Termux:X11 (`DISPLAY=:0`) →
`cage` (pixman renderer) → `Hyprland` → Omarchy shell.

<img src="docs/media/omdroid-demo.gif" width="800" alt="Seventeen seconds of the running session: the Omarchy desktop with bar and wallpaper, three terminals opening and tiling, and the Omarchy menu">

### Docking & external monitors

Plug a flagship phone or tablet into a USB-C / HDMI monitor and the running desktop moves onto the
monitor in `desktop` UI; unplug it and the session stays alive while Android returns to normal, with
your open windows waiting when you reopen Desktop. Works across **USB-C DisplayPort / HDMI docks**,
**Samsung DeX**, **Android Desktop Mode**, **Motorola Ready For / Smart Connect**, and **Xiaomi
Workstation**:

- **Live layout & scale recomputation:** Moving between a phone screen and an external monitor
  recomputes Termux:X11 resolution mode, display scale, and guest `ui-scale` together, restarting only
  the shell (~2.4 s, windows untouched). Configure automatic dock opening in **Home settings → Dock & DeX**.
- **Mobile UI & interface pin:** On handheld screens without a keyboard, Desktop loads a touch-friendly
  mobile shell built from five vendored [Omamobile](https://github.com/derekross/omamobile) plugins
  (44 px bar, quick settings, dock, edge-swipe back, recent-apps switcher). Override auto-switching via
  **Desktop settings → Interface Mode** (`auto` / `desktop` / `mobile`).
- **Touch, hardware keyboards & soft keyboard:** Direct multi-touch reaches Hyprland as `wl_touch` via
  patched `aquamarine`; physical keyboards are intercepted by Termux:X11's `KeyInterceptor` accessibility
  service (so `SUPER`, `Alt+Tab`, and `Esc` reach Hyprland); Android's soft keyboard resizes the desktop
  without restarting the shell.

<p align="center">
  <img src="docs/screenshots/mobile-desktop.jpg" width="48%" alt="Omarchy mobile UI home screen with 44 px bar and touch dock">
  <img src="docs/screenshots/mobile-quicksettings.jpg" width="48%" alt="Expanded mobile quick settings sheet">
</p>

### Shared storage

- **Android → Linux (`~/Phone`):** Bind-mounts `/sdcard` at `/home/omarchy/Phone` (on by default; full
  tree requires Android's All Files Access grant).
- **Linux → Android (Files app):** Exposes `/home/omarchy` in Android's Files app and document pickers
  via `OmdroidDocumentsProvider` (symlink-checked so nothing outside `/home/omarchy` escapes).

## Omdroid Agent: local AI

Available both from the **Agent** dock button inside Omdroid and as the standalone **Omdroid Agent** APK
(`com.phoshdroid.tensorfold`), Agent runs private on-device inference with no account, no API key, and
no telemetry:

<p align="center">
  <img src="docs/screenshots/agent.jpg" width="800" alt="Omdroid Agent model picker on Xiaomi Pad 8 Pro showing Qwen3.5-2B, Qwen3.5-9B, and Qwen4-35B-A3B (llama.cpp) with live RAM and voice controls">
</p>

- **`llama.cpp` MoE expert pager (CPU, all 4 KiB ARM64 flagships):** Runs `Qwen4-35B-A3B` (`UD-IQ2_XXS`,
  23.4 GB across two GGUF shards) by keeping ~4.5 GiB resident and demand-paging experts from flash over
  mmap. Measured **8.8 tok/s generation and 10.2 tok/s prompt evaluation** on a 12 GB Galaxy Z Fold. Works
  on both Adreno and non-Adreno flagships (Dimensity, Exynos, Tensor) as long as the kernel uses 4 KiB pages.
- **TensorFold Vulkan compute (Adreno KGSL):** Serves `Qwen3.5-2B` (1.4 GiB) and `Qwen3.5-9B` (5.57 GiB)
  on Adreno GPUs; cleanly hidden and guarded on non-Adreno devices so users are never prompted to
  download a model whose Vulkan backend cannot run.
- **Baked & cached instruction prefix state:** Saves the 982-token system prompt KV slot to disk (and
  optionally bakes a 290 MB seed into the standalone APK), cutting cold readiness from **95.2 s** to
  **6.27 s**.
- **Hardware guards:** `PageSizeGuard` hides `llama.cpp` MoE models on 16 KiB-page kernels,
  `GpuBackendGuard` hides `TensorFold` Vulkan models when Adreno KGSL is unavailable, and `RamGate`
  checks free and total RAM before launching.

## What is measured

Measurements below come from flagship Snapdragon hardware: a **Xiaomi Pad 8 Pro** (`25091RP04G`,
Android 16/17 HyperOS, Snapdragon SM8750P, Adreno GPU, 3200×2136, 12 GB RAM) and a **Samsung Galaxy Z
Fold** (`SM-F976B`, Snapdragon SM8850, 12 GB RAM).

| Pillar / Claim | How it was measured | Result |
| --- | --- | --- |
| Cold desktop handover | `coldstart.sh 5`; tablet live pillar run (`06d32a7`) | `VERDICT: PASS` (`3200×2136@120 Hz`, scale 2, `gpu=kgsl`, all 4 layers fit, ready marker written) |
| Seven screen sizes (phone to tablet, odd heights) | `screen.sh` display overrides | 7/7 PASS, X root matches prediction |
| Live size change / rotation / docking | Guest watcher log & real 3440×1440 USB-C dock | Shell restarts in ~2.4 s, open windows untouched |
| Direct multi-touch & mobile swipes | `wl_touch` layer log + `uinput` multi-touch | 8/8 taps within 1 px, 2-finger tracked, 7/7 swipes |
| Hardware keyboard & soft-keyboard resize | `uhid` HID keyboard + text-focus sensor | `SUPER`/`Alt+Tab`/`Esc` reach Hyprland; IME resize in 133 ms without shell restart |
| Dock Terminal gestures & `sudo` broker | Live tablet pillar run (`06d32a7`) | PTY shell, `sudo id` → `uid=0(root)`, swipe-up history recall, double-tap Tab completion |
| Standalone Linux apps + Foot auto-IME | Live tablet pillar run (`06d32a7`) | `omacalc` & `foot` render in private Wayland windows; Foot opens Android IME (`mInputShown=true`) |
| Native game runtime probe | `libomdroid-native.so --probe` on Android 17 / API 37 | `OMDROID_NATIVE_OK` (exit 0); all 21 APK `.so`s 16 KiB aligned |
| `OmdroidDocumentsProvider` & `~/Phone` | `content query` on tablet | Root advertised cleanly (`available_bytes=50.1 GB`) |
| Local AI (`Qwen4-35B-A3B` + baked prefix seed) | Real `llama-server` + proxy on Galaxy Z Fold | 8.8 tok/s gen, 10.2 tok/s prefill; readiness 95.2 s → 6.27 s with shipped seed |

Full round reports and logs live in `docs/omarchy/`.

![Cold starts at six screen sizes, drawn to the same scale](docs/screenshots/screen-sizes.jpg)

## Branding

Omdroid ships a unified four-app icon family (**Omdroid**, **Desktop**, **Games**, **Agent**) plus a
bold rectilinear slab wordmark (`OMDROID`), all generated deterministically from ASCII bitmaps by
`docs/brand/build_brand.py`. Every icon shares the same 32×32 chamfered square frame with a single
bottom-right portal break on flat Tokyo Night obsidian (`#1a1b26`, zero gradients), paired with a
distinct high-contrast accent (Emerald `#3ddc84`, Sapphire `#7aa2f7`, Amber `#ff9e64`, Violet `#bb9af7`),
WCAG AA/AAA contrast checks on dark and light lockups, Android 108×108 safe-zone validation, and pure
white monochrome layers for Material You themed icons.

```text
▄███████▄  ██████   ██████  ███████▄   ███████▄   ▄███████▄  ███  ███████▄
███▀▀▀███  ███ ███ ███ ███  ███▀▀▀███  ███   ███  ███▀▀▀███  ███  ███▀▀▀███
███   ███  ███  █████  ███  ███   ███  ███▀███▀   ███   ███  ███  ███   ███
███▄▄▄███  ███   ███   ███  ███▄▄▄███  ███  ███   ███▄▄▄███  ███  ███▄▄▄███
▀███████▀  ███   ███   ███  ███████▀   ███   ███  ▀███████▀  ███  ███████▀
```

## Build from source

```bash
git clone --recursive https://github.com/zweck/omdroid.git
cd omdroid
git config core.hooksPath .githooks     # optional: pre-push runs unit tests
```

Set `OMDROID_GRAPHICS_PACKAGE`, `OMDROID_GRAPHICS_KEY`, and `OMDROID_GRAPHICS_FINGERPRINT` to the
reviewed signed graphics artifact and public key before packaging (see
[rootfs/graphics-runtime/README.md](rootfs/graphics-runtime/README.md)).

```bash
./rootfs/package-omarchy-rootfs.sh                    # desktop guest -> rootfs.bin
./rootfs/package-omarchy-rootfs.sh --variant agent    # agent guest -> rootfs-agent.bin
./rootfs/build-bootstrap.sh                           # Termux prefix + jniLibs + bootstrap.bin
./gradlew :app:assembleOmdroidDebug                   # default Omdroid (com.phoshdroid.app)
./gradlew :games:assembleDebug                        # optional Omdroid Games (com.phoshdroid.games)
./gradlew :app:assembleTensorfoldDebug                # standalone Omdroid Agent (com.phoshdroid.tensorfold)
./gradlew -PhomePreview=true :app:assembleOmdroidDebug # preview package ID (com.phoshdroid.home)
```

Toolchain: JDK 17, Gradle 9.5.0, AGP 9.3.3, Kotlin 2.4.21, `compileSdk` 37.2, `targetSdk` 35, `minSdk`
31, host NDK `27.2.12479018` (`termux-x11` uses NDK 29). Delete the old APK before re-assembling after
an asset change (`docs/omarchy/tools/build-chain.sh` handles the full repack, verify, assemble, and test
flow). CI runs `./gradlew :app:lintDebug :games:lintDebug :app:test`, submodule unit tests, native
runtime checks, Apex SR 2 checks, and guest Python harnesses (CI does not assemble the 1.2 GB APK).

## Developing and debugging on a device

Device helper scripts live in `docs/omarchy/tools/` and require `TABLET_SERIAL` (the adb serial) so a
second attached device is never targeted by accident. Cold starts re-sync `/etc/phoshdroid/` from the
APK automatically (`GuestOverlay`).

| Tool | What it does |
| --- | --- |
| `probe.sh` | Verifies X root, cage window, Hyprland monitor, layer surfaces, clients, and ready marker (`VERDICT: PASS` / `FAIL`). |
| `coldstart.sh` | Cold-starts Desktop like the launcher icon, times handover, and screenshots each run. |
| `screen.sh` | Tests alternate display resolutions/rotations via Android `wm` overrides. |
| `hc.sh` / `sx.sh` / `gx.sh` | Runs `hyprctl` in the live session, a shell command in the live session, or an offline guest command. |
| `install.sh` | Installs via `/data/local/tmp` `pm install -r -t` (HyperOS-safe), grants permissions, lifts API 31 phantom limit, and verifies sha256. |
| `build-chain.sh` | Repacks guest image, verifies overlay, deletes old APK, assembles, and runs unit tests. |
| `docs/brand/build_brand.py` | Regenerates all unified SVGs, PNGs, contact sheets, and staged Android adaptive-icon XMLs deterministically. |

## Project layout

- `app/` — Kotlin & C++ app: Omdroid Home launcher, in-process Wayland server (`dev/omalauncher/wayland/`),
  GLES 3 / Apex SR 2 renderer (`app/src/main/cpp/homewindow/`), touch-first terminal (`WorkspaceTerminalActivity`,
  `TerminalGestures`, `TerminalTheme`), Steam library/controls/pad, desktop bootstrap, hardware capability
  probes (`DeviceHardware`, `GpuMode`, `GpuBackendGuard`, `PageSizeGuard`, `RamGate`), storage provider,
  and local AI Agent UI.
- `games/` & `game-window/` — Optional `com.phoshdroid.games` Android Game Mode companion and shared AIDL
  surface/input bridge.
- `rootfs/` — Guest packager (`package-omarchy-rootfs.sh`), ARM64 seccomp-BPF native game loader
  (`rootfs/native-runtime/`), Steam/Wine controller helpers (`rootfs/steam-runtime/`), signed graphics
  cohort builder (`rootfs/graphics-runtime/`), and `/etc/phoshdroid/` guest overlay.
- `termux-x11/` & `termux-app/` — Submodules on the `phoshdroid-integration` branch.
- `docs/omarchy/` — Architecture, launch contract (`launch-contract.md`), guides, round reports, and
  test harnesses; `docs/brand/` — deterministic brand generator, unified suite assets, and contact sheets.

## Known limits

**Hardware & General**

- **High-end hardware strongly recommended:** Budget/mid-range phones (< 8 GB RAM) and non-Adreno GPUs
  cannot match flagship Snapdragon performance; 3D Steam games and TensorFold Vulkan AI require Adreno KGSL.
- The default package ID remains `com.phoshdroid.app` so `1.0.x+` releases upgrade cleanly in place
  (upgrading once from `0.0.x-alpha` requires reinstalling for the new release signing certificate).
  Preview installs (`com.phoshdroid.home`) continue updating via `-PhomePreview=true`.
- `libomdroid-native.so` applies only to private game windows; Desktop, Terminal, Agent, the broker, and
  ordinary Linux windows stay on PRoot.
- On Samsung Galaxy Z Fold, Android recognises `com.phoshdroid.games` as a game while Samsung's vendor
  game service does not; a Game Mode FPS boost remains unverified.

**Agent**

- Voice capture/TTS cadence has been verified via test harnesses and stand-ins rather than long live
  hardware runs.
- `Qwen4-35B-A3B` is a 23.4 GB download; on 16 KiB-page kernels the `llama.cpp` MoE pager is cleanly
  hidden (`PageSizeGuard`), and on non-Adreno GPUs TensorFold Vulkan entries are cleanly hidden
  (`GpuBackendGuard`).

**Desktop**

- No systemd inside the guest (`systemctl`, NetworkManager, polkit, and idle screen lock are unavailable).
- `sudo` is fake root via a companion PRoot broker; operations requiring real Android kernel root still fail.
- Do not run a full `pacman -Syu` / bare `yay` upgrade inside the guest; `/opt/omarchy-android` graphics
  builds are ABI-pinned against the guest image (the `yay` shim and root broker guard against accidental
  upgrades).
- Chromium/Electron apps require `--no-sandbox` under PRoot (applied automatically for Brave).
- `/proc/stat`, `meminfo`, `loadavg`, `uptime`, and `cpuinfo` are static stand-ins where Android SELinux
  blocks app access.

## Troubleshooting

- **Desktop exits with 137 when opening a browser (Android 12):** Raise Android 12's 32-process phantom
  limit via adb (see [Storage & Android version requirements](#storage--android-version-requirements)).
- **`adb install` fails with `INSTALL_FAILED_USER_RESTRICTED` (HyperOS / MIUI):** Use
  `docs/omarchy/tools/install.sh`.
- **Games shows "Waiting for Steam":** Tap **Show Steam** to complete sign-in, Steam Guard, or Cloud
  prompts, or use **Downloads → Connect**.
- **Agent lists no models or hides a model:** Check **Home settings → Device & hardware** — TensorFold
  models require Adreno KGSL Vulkan, and the `llama.cpp` MoE pager requires a 4 KiB-page kernel.
- **Empty bar / no wallpaper in Desktop:** Ensure the session started via Omdroid so
  `omarchy-plugin-index.sh` builds the Quickshell plugin index cleanly.

## Coding agents

In `desktop` UI mode, the native Omarchy agents bar widget can show Codex usage and launch its standalone
CLI in the guest (local command execution requires explicit consent because Codex's Linux sandbox cannot
run under PRoot). See [docs/omarchy/agents.md](docs/omarchy/agents.md).

## Credits

Omdroid is built on open-source work from many projects:

- **Home & standalone windows:** [**Omalauncher**](https://github.com/SimonSchubert/omalauncher) (MIT,
  in-process Android Wayland server; notice in `app/src/main/assets/home-licenses/omalauncher.txt`).
- **Desktop & graphics:** [**Omarchy**](https://github.com/basecamp/omarchy) (MIT),
  [**BlackFireAlex/omarchy-android**](https://github.com/BlackFireAlex/omarchy-android) (MIT),
  [**Hyprland**](https://hyprland.org) (BSD-3-Clause), [**aquamarine**](https://github.com/hyprwm/aquamarine)
  (BSD-3-Clause + touch patches), [**Quickshell**](https://quickshell.org) (LGPL-3.0) on
  [**Qt 6**](https://www.qt.io/), [**Mesa**](https://mesa3d.org) via
  [**lfdevs/mesa-for-android-container**](https://github.com/lfdevs/mesa-for-android-container) (MIT / BSD-3-Clause),
  and [**Omamobile**](https://github.com/derekross/omamobile) (MIT).
- **Local AI:** [**llama.cpp**](https://github.com/ggml-org/llama.cpp) (MIT),
  [**smolmaxxing**](https://github.com/hyperionaidev/smolmaxxing) (MIT),
  [**TensorFold**](https://github.com/ashhart/TensorFold) (Apache-2.0), **Qwen3.5 / Qwen4-35B-A3B**
  (Apache-2.0), [**nlohmann/json**](https://github.com/nlohmann/json) (MIT), and
  [**cpp-httplib**](https://github.com/yhirose/cpp-httplib) (MIT).
- **Host / Guest bridge:** [**Termux:X11**](https://github.com/termux/termux-x11) (GPL-3.0, fork
  [`zweck/termux-x11`](https://github.com/zweck/termux-x11)),
  [**Termux**](https://github.com/termux/termux-app) (GPL-3.0 / Apache-2.0),
  [**PRoot**](https://proot-me.github.io/) (GPL-2.0),
  [**cage**](https://github.com/cage-kiosk/cage) & [**wlroots**](https://gitlab.freedesktop.org/wlroots/wlroots)
  (MIT), and [**Arch Linux ARM**](https://archlinuxarm.org).

Omdroid is not affiliated with Omarchy, Hyprland, Termux, Valve/Steam, llama.cpp, or any upstream project
listed above.

## Licence

Omdroid is source-available under the [MIT + No Capture License (MITNC-1.1)](LICENSE)
(`LicenseRef-MITNC-1.1`), covering Omdroid code, documentation, and assets owned by Phil Hauser.

[`NOTICE`](NOTICE) preserves the MIT terms for earlier contributions by other authors. Third-party
components retain their own licences.
