# Round 19 — one keyboard resize instead of four, and a 9B model on the phone GPU

## Why this round happened

Two reports from the owner, one recording and one request.

- A screen recording of the desktop flickering whenever the software keyboard appeared or went away.
- A request for Qwen3.5-9B running through TensorFold inside Omdroid as a tech demo.

## 1. IME show/hide repainted the whole desktop two to four times

### Measurement

The recording (1080x2520, the fold's cover screen, variable frame rate) was resampled to 10 fps and
each consecutive pair compared over three bands — bar, content, bottom:

| event | frames |
|---|---|
| 8.4-9.0 s | bar and content change, then **full-screen** at 8.7 (bar 83, content 114, bottom 45) and again at 9.0 (61 / 174 / 66) |
| 9.9-10.4 s | full-screen at 9.9 (51 / 72 / 138), then alternating content/bottom redraws every 100 ms |
| 12.7-13.0 s | bar at 12.7 (80), full-screen at 12.8 (80 / 108 / 166), content+bottom at 13.0 (67 / 139) |

Between events the frame delta is 0.0, so these are discrete wholesale repaints rather than tearing.

The same defect was visible in the fold's own log on the released build:

```
19:41:28.653  ime-resize bottom=0     src=anim-start
19:41:28.686  ime-resize bottom=1158  src=window-insets     (33 ms later, opposite direction)
```

with guest relayouts of 150-209 ms in the watcher log.

### Cause

`ImeResizePolicy` jumps to the animation's *target* inset at animation start, then `onAnimationEnd`
reconciles against *settled* insets. `LorieView.sendWindowChange` is a bare native call with no
dedupe, so wherever the two differ — rounding, the extra-keys bar, navigation insets, or a 33 ms
opposite-direction bounce — the guest re-lays-out again: Hyprland relayout, Quickshell bar and
background repaint, and every X client repainting at the new size.

### Change

- `IME_RESIZE_TOLERANCE_PX = 8`: a candidate within tolerance of the applied inset is ignored,
  including smaller opposite-direction retargets.
- `IME_RESIZE_SETTLE_MS = 120`: a real change inside the window is deferred to its end, latest
  candidate wins, superseded deferrals are cancelled. Cold start stays immediate.
- One log line per decision, so a recording can be checked against the log:
  `ime-resize: <w>x<h> src=… delta=… t=…` on apply, `ime-resize: ignored … reason=…` otherwise.
- A pure `WindowChangeGate` deduplicates identical `sendWindowChange` calls.

Harness results at 1080x2520, baseline (0 px, 0 ms) versus coalesced (8 px, 120 ms):

| transition | before | after |
|---|---:|---:|
| open 1100 -> settled 1096 | 2 | **1** |
| close 1100 -> 0 with a 33 ms bounce to 1158 | 3 | **1** |
| open with retargets 1150/1180, settled 1176 | 4 | **2** |
| open then cancelled mid-flight | 2 | **2** |

Gates: `ImeResizePolicyTest` 20 tests, `:app:test`, `:app:lintDebug`, `:app:assembleDebug`.

### Not fixed

The owner reports **some flashing remains**. The resize count is down to one per toggle; the single
remaining repaint has not yet been reduced, and the brief's own open question — whether the residual is
the one relayout or something else — is unanswered until the instrumentation is read on a toggle
(the device was off adb when this round closed).

## 2. Qwen3.5-9B on the Adreno GPU, inside the guest

Qwen3.5-9B (MLX 4-bit affine, 5.57 GiB) runs through TensorFold's standalone `engines/vulkan_tf`,
cross-compiled for aarch64 Linux, on the **Adreno 840** via Mesa Turnip over `/dev/kgsl-3d0`
(Vulkan 1.4.359). No app, guest script or desktop change.

Verified on the fold:

```
391
Device: Adreno (TM) 840 (arch=qwen35_hybrid, wmma=false, uma=true, weights=5194.0 MiB)
Load: 5370 ms | Prompt: 28 tok (7.8 tok/s) | Decode: 3 tok (4.1 tok/s)
WALL 9951 ms
```

- Adreno needed a real fix, not a flag: upstream's 2D workgroups assumed row-major subgroup ordering
  for `OpGroupNonUniformShuffleXor`, which failed 9 of 15 correctness tests (`max_err` to 2.17e1).
  Ten shaders move to 1D workgroups; the bench then passes at `max_err` 1.5e-8 to 4.9e-4.
- KGSL's ~3-4 s single-submit watchdog needs a prefill chunk of 8; the ViT (~1.5 GiB) is skipped;
  `.vktf` repacking is off to halve peak RAM on first load.
- Peak RSS 5.24 GiB, leaving 0.87-1.18 GB to Android. GPU touched 93 C before the governor clamped;
  sustained decode settles at 3.8-4.0 tok/s with a 38 % dip at 30-35 s.

The chat demo puts this behind a browser: `start-demo.sh` runs the engine in the foreground (the
terminal is the visible server) and serves a same-origin chat page on 8081 that proxies to the
engine's API, so Brave on the phone needs no CORS or flags. Verified: `serving tensorfold-vulkan` in
Brave, and a 45-token answer at 6.1 tok/s.

Reachability is not a special case: proot shares Android's network namespace, so the guest's listener
appears in Android's `/proc/net/tcp`, `curl` from the Android shell returns 200 and Brave renders the
guest's page.

## Files

| Area | Path |
|---|---|
| IME policy | `termux-x11/app/src/main/java/com/termux/x11/utils/ImeResizePolicy.java`, `FullscreenWorkaround.java`, `ImeResizePolicyTest.java` |
| Demo report | `docs/omarchy/tech-demo-qwen35.md` |
| Adreno patch | `docs/omarchy/patches/tensorfold-vulkan-tf-adreno.patch` |
| Demo scripts | `docs/omarchy/tech-demos/qwen/{start-demo.sh,qwen-demo-server.py,status.sh,README.md}` |
| Tooling | `docs/omarchy/tools/install-qwen-demo.sh` |

## Open

- Residual keyboard flashing: instrumentation is in the build; needs one toggle with the device on adb
  to read the resize count and relayout time.
- `status.sh` has been exercised only in the idle state — the device dropped off adb before the running
  case.
- The tablet has been off adb for the whole round; nothing here was validated on it.
- PR #72 (cursor SHM overflow + XWayland routing) still needs tablet validation; PR #71 (RC2 platform
  jump) still has its five gates open.
