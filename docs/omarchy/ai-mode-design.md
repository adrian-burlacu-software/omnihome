# TensorFold mode: a headless Omdroid for local inference

Proposal. Nothing here is implemented; `0.0.28-alpha` carries only the manual demo
([`tech-demos/qwen/`](tech-demos/qwen/README.md)).

## The idea

Two products out of one codebase:

1. **TensorFold mode inside Omdroid** — a launch mode that boots the guest with no desktop at all
   (no cage, no Hyprland, no Quickshell) and runs `vulkan_tf serve` with a chosen model. The app shows
   a native picker and a chat surface. Same APK, same guest image.
2. **A standalone APK** — the same mode with a slim image (no desktop stack, engine baked in, engine
   and models downloaded on first run), for people who want a local LLM app rather than a Linux desktop.

The reason to start with (1): it reuses the image that already ships, so the risky parts — Vulkan on
Adreno, the KGSL watchdog, the thermal envelope — are already proven. (2) is a packaging exercise once
(1) is real.

## Why headless, in numbers

| | desktop mode | headless |
|---|---|---|
| boot before first token | Hyprland + shell ≈ 13 s, plus `start.sh` ≈ 6 s | guest start plus weight upload, ~5-10 s measured |
| idle cost | 13.8 % of a core (Hyprland 4.0, tracer 3.8, app+Xlorie 2.5, cage 1.9) | proot tracer plus the idle engine |
| resident | desktop stack plus the model | the model plus the engine |
| GPU | shared with a compositor that redraws at 120 Hz (`vfr = false`) | the engine owns it |

On a 12 GB phone with 5.2 GiB of weights, giving the desktop back is the difference between ~1 GB of
headroom and a comfortable margin. It also removes the compositor from the thermal budget, which
matters because the GPU is clamped for most of a sustained run.

## Model selector

The selector lists only checkpoints that can actually run here, and says why the others do not.

Verified on Adreno 840 (this project):

| Model | Weights | Measured | Status |
|---|---|---|---|
| Qwen3.5-2B, MLX 4-bit | ~1.4 GiB | not run in the guest yet | expected first choice: fast, safe |
| Qwen3.5-9B, MLX 4-bit | 5.57 GiB (5,194 MiB on GPU) | 4.1 tok/s decode, 7.8 tok/s prefill, 5.24 GiB peak RSS | shipped as the demo |

Candidates that need a decision before they are offered:

- **Gemma 4 12B** (6.3 GB text weights): would leave too little for Android on a 12 GB phone; offer only
  with an explicit "will evict everything" warning, or hide on devices under 16 GB.
- **Any MoE** (LFM2.5-24B-A2B, Qwen3.6-35B-A3B): weights exceed available RAM; hide.
- Everything else in TensorFold's catalogue is Metal/CUDA-only or larger than the device.

Rules for the selector, so it cannot lie:

- Each entry carries arch, weight size, measured-or-estimated peak RSS, and a status of
  **verified on this device** / **expected** / **untested**.
- The start button is gated on free RAM ≥ weights + 1.5 GiB, computed at launch, not a static list.
- Licences are shown before download (Apache-2.0 for Qwen3.5; others vary).

## Architecture

```
LauncherActivity ──► TensorFoldMode (new)
                        │  no cage / Hyprland / Quickshell
                        ▼
                 guest: omdroid-ai.sh
                        │  picks the model, exports VK_ICD_FILENAMES,
                        │  VULKAN_TF_PREFILL_CHUNK=8, NO_VISION=1
                        ▼
                 vulkan_tf serve 127.0.0.1:8080
                        ▲
        WebView (native) ─┘  chat page served on 8081 by the same proxy as the demo
```

- The chat UI stays a WebView over the existing proxy — it already works in Brave, so the app only has
  to host it, and the same page can be opened from a desktop browser over the mesh later.
- The guest script is a new entry point beside `start.sh`, not a flag buried in it: no compositor, no
  `fit-x11`, no watcher, no plugin index.
- Foreground service and wake lock as today: the session must survive the screen turning off, which is
  the normal case for a long generation.

## Milestones

**M1 — TensorFold mode in the existing app** (worth doing first, small)
- guest script `omdroid-ai.sh`: env, model path, `vulkan_tf serve` in the foreground with its log
  captured to a file the app can show.
- app: a launch mode that skips the desktop, serves `/v1/models` status, and shows the chat page plus the
  last log lines.
- acceptance: on the fold, cold start to first token, peak RSS, decode tok/s, and battery/thermal over a
  60 s generation — with the desktop mode's numbers beside it for comparison.

**M2 — model manager**
- download with size check, resume, sha256, licence prompt, and delete.
- storage location in the guest, not in the APK.

**M3 — standalone APK**
- image without cage/Hyprland/Quickshell/aquamarine/pixman, engine baked in at a pinned commit.
- new package id, own release train, no desktop settings.
- size target: state it only after measuring a stripped image; the current image is 1.1 GB with the
  desktop in it.

## Risks

- **KGSL watchdog**: a single submit longer than ~3-4 s hangs the GPU; the prefill chunk of 8 is what
  keeps serving alive. Any model change must re-check this.
- **Thermals**: 93 °C junction before the governor clamps, sustained decode settling near 4 tok/s. A
  "this phone will get hot" notice belongs in the UI, not just the docs.
- **Memory pressure**: the Android low-memory killer will take background apps; the foreground service
  plus a clear RSS readout is the mitigation.
- **Model licensing and download size**: 5.6 GB over a phone connection is a real decision; default to
  the 2B, offer the 9B explicitly.
- **Two UIs to maintain** if the standalone app forks the chat page; keep one page, served from the
  guest, so both shells render the same thing.

## Open questions

1. Should TensorFold mode live in this APK, or wait for the standalone one? (Proposal: both, M1 first.)
2. Do we want the desktop reachable from TensorFold mode — e.g. a "show desktop" toggle — or is a
   headless appliance the point?
3. Model download inside the guest over the app's network, or on the host pushed in over adb? The
   former is the product; the latter is what the demo does today.
