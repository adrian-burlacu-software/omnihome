# Tech Demo: Qwen3.5-9B on TensorFold (Vulkan / Adreno 840) Inside Omdroid

**Verdict: Working on GPU (Vulkan / Mesa Turnip).** Qwen3.5-9B (4-bit MLX affine) runs end-to-end inside an unmodified Omdroid Arch Linux ARM proot guest on a 12 GB Galaxy Z Fold (`SM-F976B`, Qualcomm Adreno 840) using TensorFold's standalone `engines/vulkan_tf` engine with a small 5-file Adreno/Turnip patch ([tensorfold-vulkan-tf-adreno.patch](patches/tensorfold-vulkan-tf-adreno.patch)).

On device, from a `foot` terminal inside Omdroid and over `vulkan_tf serve` (`127.0.0.1:8080`), Qwen3.5-9B delivers **4.9–7.8 tok/s prompt prefill**, **5.0–5.4 tok/s burst decode** settling to **3.8–4.0 tok/s sustained** under thermal throttling, at **5.24 GiB peak process RSS** (`5.73–6.02 GB` Android KGSL GPU total) with **0.87–1.18 GB `MemAvailable`** remaining on Android.

No changes were made to Omdroid's APK, guest scripts, desktop configuration, or pacman packages.

---

## 1. Stack & Pinned Versions

| Component | Details |
|---|---|
| Device | Galaxy Z Fold (`SM-F976B`, `qcom`/`canoe`), Android 16 (`6.12.58-android16-6-p6761fb9-abogkiF976BXXU3AZJ8-4k aarch64`) |
| Memory & storage | `MemTotal: 11,351,448 KiB` (10.83 GiB physical RAM), `SwapTotal: 12,582,908 KiB` (12.00 GiB ZRAM), 119 GiB free on `/data` |
| Guest userspace | Omdroid Arch Linux ARM under proot, `glibc 2.43` (`2.43+r22+g8362e8ce10b2-2`), zero packages installed or upgraded |
| GPU & Vulkan ICD | Qualcomm `Adreno (TM) 840` (`0x5143 / 0x44050a31`), Vulkan `1.4.359` via Mesa Turnip (`Mesa 26.3.0-devel (git-98f3d6229d)`), `/dev/kgsl-3d0` (`crw-rw-rw-`), `VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json` |
| Engine | `ashhart/TensorFold` commit `62352c0d500c793b533e9e51511329e924012934`, standalone `engines/vulkan_tf` (`0.1.0`) + [patches/tensorfold-vulkan-tf-adreno.patch](patches/tensorfold-vulkan-tf-adreno.patch) |
| Compiler | Zig `0.17.0` cross-compiling on x86_64 Linux (`-Dtarget=aarch64-linux-gnu.2.35 --release=fast`, 62 MiB ELF) |
| Model checkpoint | `lmstudio-community/Qwen3.5-9B-MLX-4bit` pinned at `b455506b0f574c74616dbcd56879bde38fafcff3` (4-bit affine `group_size=64` quantization of `Qwen/Qwen3.5-9B` commit `c202236235762e1c871ad0ccb60c8ee5ba337b9a`) |

### Model Geometry (`qwen35_hybrid`)

- Architecture: `qwen3_5` hybrid dense model — **32 layers** (24 Gated DeltaNet / GDN linear-attention layers + 8 Grouped-Query Attention / GQA full-attention layers)
- Dimensions: `hidden_size=4096`, `intermediate_size=12288`, `vocab_size=248320`, `tie_word_embeddings=false`
- Full attention: `num_attention_heads=16`, `num_key_value_heads=4`, `head_dim=256`
- Linear attention (GDN): `linear_num_key_heads=16`, `linear_num_value_heads=32`, `linear_key_head_dim=128`, `linear_value_head_dim=128`
- Quantization: MLX affine 4-bit (`bits=4`, `group_size=64`, `mode=affine`), 5,977,086,288 bytes (**5.57 GiB** on disk across two safetensors shards + tokenizer files; **5,194.0 MiB** text-only weights loaded into GPU memory)

---

## 2. Feasibility Analysis

### Why `engines/vulkan_tf` (and not main `-Dvulkan=true` or ARM CPU)

Inspecting `ashhart/TensorFold` (`docs/supported-models.md`, `docs/device.md`, `docs/conformance-ledger.md`, `zig/src/families/qwen3_5/`, and `engines/vulkan_tf/`) established that TensorFold ships two separate Vulkan codepaths:

1. **Main repo `-Dvulkan=true` (`zig/src/native/vulkan.zig`, `zig/src/families/qwen3_5/config.zig`)**: Hard-coded exclusively to Qwen3.5-2B (`hidden=2048, layers=24, intermediate=6144, linear_heads=16, query_heads=8, kv_heads=2`). Loading a 9B checkpoint fails immediately with `error.UnsupportedQwenGeometry`.
2. **ARM CPU path (`zig/src/families/ling/`)**: Only implements Ling-3.0-tiny GGUF. `zig/src/families/qwen3_5/cpu_kernels.zig` is a Metal-parity host test oracle, not a serving engine.
3. **Standalone `engines/vulkan_tf`**: Fully dimension-driven for `qwen35_hybrid` (already proven upstream on Qwen3.5 0.8B, 2B, and 27B). It loads MLX affine 4/8-bit safetensors, BF16 safetensors, TFQ3 (`.tffpw`), and standard dense GGUF (not hybrid GDN GGUF).

### Vulkan & Adreno 840 Capability Probe Inside Omdroid

Inside the Omdroid proot guest, `/dev/kgsl-3d0` is visible and writable (`crw-rw-rw-`), and Omdroid's bundled Mesa Turnip ICD works directly once `VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json` is exported:

```text
GPU Name        : Adreno (TM) 840
Vendor / Device : Qualcomm (0x5143 / 0x44050a31)
Vulkan API      : 1.4.359 (driver 0x6802063)
Memory Topology : UMA=true | ReBAR=false | ExtHostMem=false (align=4096 B)
VRAM / Heaps    : device_local=8.12 GiB | host_vis_local=8.12 GiB | host_cached=8.12 GiB | max_alloc=4.00 GiB
Compute Caps    : subgroup=64 (ctrl=true, range=64..64) | BF16=false | ExecProps=true | RayQuery=true
Hardware WMMA   : FP16xFP16+F32=false | FP16xFP16+F16=false | I8xI8+I32=false
Queue Families  : compute=0 (queues=1) | transfer=shared | ts_period=52.083 ns
```

Every core feature `vulkan_tf` requires (`bufferDeviceAddress`, `timelineSemaphore`, `shaderFloat16`, `storageBuffer16BitAccess`, `storageBuffer8BitAccess`, `VK_EXT_subgroup_size_control`) is present. `VK_KHR_cooperative_matrix` (WMMA) and `VK_EXT_external_memory_host` are absent, so prefill uses `vulkan_tf`'s non-WMMA SIMD Q4 GEMM path.

### Disk & Memory Margin on a 12 GB Fold

| Budget Item | Size | Notes |
|---|---:|---|
| Upstream `Qwen/Qwen3.5-9B` (BF16) | ~18.0 GiB | Cannot fit on a 12 GB phone |
| `Qwen3.5-9B-MLX-4bit` on disk | 5.57 GiB | Fits easily in 119 GiB free on `/data` |
| Text-only GPU weights (`--no-pack`, no ViT) | 5.07 GiB (5,194.0 MiB) | Split per-tensor well under 4.00 GiB `maxMemoryAllocationSize` |
| FP16 KV cache (8 GQA layers, 4 KV heads, `hd=256`, `max_context=2048`) | 64 MiB | Scales linearly with `--max-context` |
| FP32 GDN recurrent state (24 GDN layers) | 50 MiB | Constant w.r.t. context length |
| Measured `vulkan_tf` peak RSS (`VmHWM`) | **5.24 GiB** | Steady `VmRSS` 4.74 GiB (`4,974–4,976 MiB`) |
| Measured Android KGSL `GpuTotal` | **5.73–6.02 GB** | Up from 0.31 GB baseline (Android compositor + Turnip buffers) |
| Measured Android `MemAvailable` during active inference | **0.87–1.18 GB** | Positive margin after Android evicts cached background apps |

Note: `free -m` inside the guest reads Omdroid's bind-mounted fake `/proc/meminfo` (reporting 7,812 MB total); real host memory headroom must be read from Android's `/proc/meminfo` and the process's `/proc/$PID/status`.

---

## 3. Adreno / Turnip Patch & Microbenchmark Verification

Running upstream `vulkan_tf bench` unmodified on Adreno 840 failed **9 of 15** active compute benchmarks (`max_err` between `2.59e-2` and `2.17e1`), while every 1D-workgroup op check (`RMSNorm`, `SwiGLU`, `GDN Step`, `GPU Argmax`, `SIMD FP16 GEMM`) passed to `~1e-7`.

### Root Cause

Every failing shader emitted a **2D local workgroup** of `(32, 4, 1)` or `(32, 8, 1)` and performed wave-32 reductions with `OpGroupNonUniformShuffleXor` (masks `16, 8, 4, 2, 1`), assuming row-major subgroup assignment (`subgroupLocalInvocationId = (y * 32 + x) % subgroupSize`). Under the Vulkan specification, mapping a 2D/3D workgroup to subgroup lanes is implementation-defined; Adreno's `ir3` backend tiles 2D compute workgroups into quads, causing `shfl.xor.u32` to mix lanes from different `localIdY` rows.

### Patch Summary ([patches/tensorfold-vulkan-tf-adreno.patch](patches/tensorfold-vulkan-tf-adreno.patch))

Five files (`+72 / -42` lines) inside `engines/vulkan_tf/src/`:

1. **1D workgroup subgroup fix** (`kernels_math.zig`, `kernels_ops.zig`, `kernels_pack.zig`): Converted the 10 affected wave-32 kernels (`buildGemvF16`, `buildGemvBf16`, `buildGemvQ4`, `buildGemvQ8`, `buildGemmQ4`, `buildGemvTfq3`, `buildGqaAttnImpl`, `buildGemvQk4Ex`, `buildGemvQk4Row2Ex`, `buildGemmQk4M8`, `emitGemvTfqBits`) from `(32, wy, 1)` to 1D `(32 * wy, 1, 1)` with `lid = localIdX()`, `lane = lid & 31`, `wy = lid >> 5`. Under 1D workgroups, linear subgroup lane order is portable across AMD RDNA, Apple Honeykrisp, NVIDIA, and Qualcomm Adreno.
2. **Prefill chunk override** (`model.zig`): Added `VULKAN_TF_PREFILL_CHUNK` env override for `max_rows` (default `256`). Setting `VULKAN_TF_PREFILL_CHUNK=8` keeps each prefill `vkQueueSubmit` around `1.0–1.5 s`, safely under Android KGSL's `~3–4 s` single-submit GPU hang watchdog.
3. **Optional vision-encoder skip in `serve`** (`main.zig`): Added `VULKAN_TF_NO_VISION=1` in `cmdServe` so text-only serving on 12 GB phones avoids loading the ~0.8–1.5 GiB ViT encoder automatically.

Host unit tests (`zig build test`) passed 184/186 (1 skipped GPU-only; 1 test explicitly asserts the pre-patch `local_size_x == 32` header on `gemv_qk4_row2`, which is intentionally `128` after the fix).

### `vulkan_tf bench` on Adreno 840 (Before vs. After Patch)

| Benchmark | Unpatched (`max_err` / status) | Patched Time | Patched Throughput | Patched `max_err` / status |
|---|---:|---:|---:|---:|
| `[1]` FP16 GEMV (`8192x8192`) | `1.42e1` FAIL | `4.334 ms` | `31.0 GB/s` | `1.91e-6` **PASS** |
| `[2]` BF16 GEMV (`8192x8192`) | `1.11e1` FAIL | `3.494 ms` | `38.4 GB/s` | `2.86e-6` **PASS** |
| `[3]` Q4 Affine g64 GEMV (`8192x8192`) | `1.64e1` FAIL | `2.129 ms` | `17.8 GB/s` raw (`63.0 GB/s` FP16-eq) | `2.38e-6` **PASS** |
| `[3b]` QK4 Packed GEMV (`8192x8192`) | `1.99e1` FAIL | `1.880 ms` | `20.1 GB/s` raw (`71.4 GB/s` FP16-eq) | `2.38e-6` **PASS** |
| `[3c]` QK4 Small-M GEMM (`8x8192x8192`) | `2.17e1` FAIL | `9.616 ms` | `4.0 GB/s` raw / `0.11 TFLOPS` | `4.29e-6` **PASS** |
| `[4]` TFQ3 + FWHT-128 GEMV (`8192x8192`) | `1.44e1` FAIL | `1.648 ms` | `20.4 GB/s` raw (`81.5 GB/s` FP16-eq) | `1.91e-6` **PASS** |
| `[5]` SIMD FP16 GEMM (`2048^3 NT`) | `7.63e-6` PASS | `32.316 ms` | `0.53 TFLOPS` | `7.63e-6` **PASS** |
| `[6a]` Q4 Prefill GEMM (`64x4096x4096`) | `1.11e1` FAIL | `18.708 ms` | `0.11 TFLOPS` | `1.97e-6` **PASS** |
| `[7b]` DMA Transfer Copy (`64 MiB`) | — | `2.037 ms` | `65.9 GB/s` (R+W) | — |
| `[8a]` Op Check RMSNorm (`4x1024`) | `2.38e-7` PASS | — | — | `2.38e-7` **PASS** |
| `[8b]` Op Check SwiGLU (`4096`) | `9.54e-7` PASS | — | — | `9.54e-7` **PASS** |
| `[8c]` Op Check RoPE+KV+GQA (`8h/2kv, T=16`) | `7.30e-1` FAIL | — | — | `4.86e-4` **PASS** |
| `[8d]` Op Check GDN Step (`2k/4v, dk=64`) | `1.79e-7` PASS | — | — | `1.79e-7` **PASS** |
| `[8e]` Op Check GPU Argmax (`vocab=65536`) | exact PASS | — | — | exact **PASS** |
| `[8f]` GQA Decode Wave32 (`8h/2kv, hd=256, T=512`) | `2.59e-2` FAIL | `0.096 ms` | `11.1 GB/s` KV (`43.5 GB/s` head) | `1.49e-8` **PASS** |
| **Summary** | **FAILED (9 failures)** | | | **ALL PASSED (0 failures)** |

`[3d]` WMMA QK4, `[5a]` WMMA FP16, and `[7a]` ExtHostMem ZeroCopy are skipped because Adreno Turnip does not expose `VK_KHR_cooperative_matrix` or `VK_EXT_external_memory_host`.

---

## 4. End-to-End Qwen3.5-9B Measurements

All runs used `VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json`, `VULKAN_TF_NO_PACK=1`, `VULKAN_TF_PREFILL_CHUNK=8`, `--no-pack --max-context 2048 --temp 0` (greedy deterministic decoding), and `VULKAN_TF_NO_VISION=1` for `serve`.

### Summary Table

| Run & Mode | Load Time | Prompt Tok | Prompt Rate | TTFT | Decode Tok | Decode Rate | Peak RSS (`VmHWM`) |
|---|---:|---:|---:|---:|---:|---:|---:|
| CLI smoke (`generate`) | `7,810 ms` | 25 | `7.0 tok/s` | `3,569.1 ms` | 7 | `5.0 tok/s` | `4.76 GiB` (`4,994,072 KiB`) |
| Live Omdroid `foot` Prompt A (`generate`, screenshotted) | `4,519 ms` | 32 | `6.6 tok/s` | `4,884.9 ms` | 15 | `3.6 tok/s` | — |
| Live Omdroid `foot` Prompt B (`generate`, screenshotted) | `8,203 ms` | 31 | `4.9 tok/s` | `6,354.2 ms` | 160 | `4.2 tok/s` | — |
| OpenAI SSE Prompt 1 (short factual, `serve`) | *persistent* | 32 | `7.81 tok/s` | `4,098.1 ms` | 15 | `5.4 tok/s` server (`3.59 tok/s` client SSE) | `5.24 GiB` (`5,492,388 KiB`) |
| OpenAI SSE Prompt 2 (~200-word tech explanation, `serve`) | *persistent* | 53 | `5.22 tok/s` | `10,152.0 ms` | 256 | `4.77 tok/s` client SSE (`4.5 tok/s` server) | `5.24 GiB` (`5,492,388 KiB`) |
| OpenAI SSE Prompt 3 (88 s sustained thermal test, `serve`) | *persistent* | 66 | `5.74 tok/s` | `11,503.8 ms` | 350 | `3.96 tok/s` client SSE (`4.0 tok/s` server) | `5.24 GiB` (`5,492,388 KiB`) |

*Notes:*
- For short completions (15 tokens), `vulkan_tf serve`'s server-side `usage.tok_per_sec` (`5.4 tok/s`) measures internal GPU decode steps, while client-side SSE timing (`3.59 tok/s`) includes HTTP/JSON chunk framing overhead across the 14 inter-token intervals (`3,894.4 ms`). On longer runs (256–350 tokens), both metrics agree (`4.77` vs `4.5`, and `3.96` vs `4.0`).
- During the `serve` run (launched while Omdroid was backgrounded on Android), GPU weight upload finished in ~10 s (`GpuTotal` `0.31 GB -> 5.75 GB`), while total readiness took `79.2 s` due to Android background CPU throttling during tokenizer initialization. In the foreground `foot` terminal, full cold/warm `generate` startup was **4.5–8.2 s**.
- Steady `serve` memory after load and across all three prompts remained flat: `VmSize = 5,933,860 KiB` (5.66 GiB), `VmHWM = 5,492,388 KiB` (5.24 GiB), `VmRSS = 4,974,172–4,975,696 KiB` (4.74 GiB).

### Sustained Thermal Throttling Curve (88.1 s Continuous Decode / ~155 s Cumulative GPU Load)

Prompt 3 (`max_tokens=350`) started immediately after Prompt 2 (which had already run the GPU at 99% busy for 63.6 s). Early in Prompt 2, Adreno 840 ran uncapped (`thermal_pwrlevel=0`) until GPU junction temperature hit **93.0 °C**, at which point Qualcomm's KGSL thermal governor engaged (`thermal_pwrlevel=5..6`), clamping junction temp to `61–68 °C`.

At the start of Prompt 3's decode, the governor briefly relaxed `thermal_pwrlevel` to `0`, allowing a short `5.0–5.2 tok/s` burst and a `78.3 °C` excursion before stepping up to `thermal_pwrlevel=6..8` (`58.9–65.1 °C`), where throughput dipped to a **3.2 tok/s trough (-38%)** at 30–35 s and then stabilized at **3.8–4.0 tok/s** for the rest of the 88 s run:

| Decode Window (s) | Tokens | SSE Decode (tok/s) | GPU Temp (°C) | `thermal_pwrlevel` | Battery Temp (°C) | Android `MemAvailable` (MiB) |
|---|---:|---:|---:|---:|---:|---:|
| Idle baseline (pre-load) | — | — | 37.6 | 0 | 33.6 | 5,720 |
| Prompt 2 peak burst (prior run) | — | ~4.8 avg | 93.0 -> 61.2 | 0 -> 5 -> 6 | 33.5 -> 35.3 | 851–1,160 |
| `0.0 – 5.0` | 26 | **5.20** | 65.5 – 67.4 | 4 -> 3 | 35.5 – 35.7 | 947 – 990 |
| `5.0 – 10.0` | 25 | **5.00** | 65.1 -> 78.3 | 4 -> 0 | 35.7 | 947 – 1,016 |
| `10.0 – 15.0` | 25 | **5.00** | 67.8 | 5 | 35.8 | 1,139 |
| `15.0 – 20.0` | 20 | **4.00** | 65.1 – 64.3 | 6 | 35.8 | 857 – 953 |
| `20.0 – 25.0` | 18 | **3.60** | 64.3 – 63.2 | 6 -> 7 | 36.0 | 957 – 964 |
| `25.0 – 30.0` | 18 | **3.60** | 61.6 | 7 | 36.0 | 1,011 |
| `30.0 – 35.0` | 16 | **3.20** *(trough)* | 60.1 – 60.8 | 8 -> 7 | 36.0 – 36.2 | 1,055 – 1,073 |
| `35.0 – 40.0` | 17 | **3.40** | 60.1 | 7 | 36.2 | 1,003 |
| `40.0 – 45.0` | 18 | **3.60** | 59.7 – 58.9 | 8 | 36.2 – 36.3 | 918 – 971 |
| `45.0 – 50.0` | 17 | **3.40** | 59.7 | 7 | 36.3 | 928 |
| `50.0 – 55.0` | 19 | **3.80** | 60.1 – 60.5 | 7 | 36.3 – 36.5 | 874 – 934 |
| `55.0 – 60.0` | 19 | **3.80** | 60.5 – 61.6 | 7 -> 6 | 36.5 | 889 – 900 |
| `60.0 – 65.0` | 19 | **3.80** | 61.2 | 7 | 36.6 | 877 |
| `65.0 – 70.0` | 20 | **4.00** | *(telemetry ended at +65 s)* | — | — | — |
| `70.0 – 75.0` | 20 | **4.00** | — | — | — | — |
| `75.0 – 80.0` | 20 | **4.00** | — | — | — | — |
| `80.0 – 85.0` | 20 | **4.00** | — | — | — | — |
| `85.0 – 88.1` | 13 | **4.23** | — | — | — | — |

Over ~155 s of back-to-back 99% GPU compute, battery temperature climbed **+3.1 °C** (`33.5 °C -> 36.6 °C`) and battery level ticked down 1% (`34% -> 33%`).

---

## 5. Verbatim Transcripts Captured on the Fold

### Live Terminal Inside Omdroid (`foot`, captured via `adb exec-out screencap`)

```text
The capital of France is Paris, which is situated on the Seine River.
==========
Device: Adreno (TM) 840 (arch=qwen35_hybrid, wmma=false, uma=true, qk4=0, tfq3=false, weights=5194.0 MiB, zero_copy=0.0 MiB)
Load: 4519 ms | Prompt: 32 tok (6.6 tok/s, 4884.9 ms) | Decode: 15 tok (3.6 tok/s, 3940.0 ms)

$ vulkan_tf generate ~/models/Qwen3.5-9B-MLX-4bit --no-pack --max-context 2048 --temp 0 --max-tokens 180 -p "Explain how Vulkan compute shaders execute matrix-vector multiplication on Qualcomm Adreno in one concise paragraph."

On Qualcomm Adreno GPUs, Vulkan compute shaders execute matrix-vector multiplication by leveraging the hardware's dedicated matrix units (MMUs) through the `glsl450` or `glsl460` compute pipeline, where the driver translates GLSL `mat4x4` and `vec4` operations into efficient, fused multiply-accumulate (FMA) instructions that bypass scalar ALUs; the execution model utilizes a workgroup-based parallelism where each thread or thread group processes a specific row of the matrix against a vector, allowing the GPU to dispatch thousands of concurrent work items that saturate the vector processing units (VPUs) and utilize shared memory for coalesced data access, thereby maximizing throughput for dense linear algebra tasks without requiring explicit driver-level matrix instruction translation for every operation.
==========
Device: Adreno (TM) 840 (arch=qwen35_hybrid, wmma=false, uma=true, qk4=0, tfq3=false, weights=5194.0 MiB, zero_copy=0.0 MiB)
Load: 8203 ms | Prompt: 31 tok (4.9 tok/s, 6354.2 ms) | Decode: 160 tok (4.2 tok/s, 38015.9 ms)

=== DONE ===
[omarchy@localhost ~]$
```

*(A verified 1080x2520 PNG screenshot of this `foot` session inside Omdroid was captured via `adb exec-out screencap` and kept out of git.)*

### OpenAI HTTP/SSE Server (`vulkan_tf serve`, `127.0.0.1:8080`)

**Prompt 1 (short factual, `max_tokens=64, temperature=0`):**
> **User:** What is the capital of France, and which river runs through it? Answer in one concise sentence.
>
> **Qwen3.5-9B:** The capital of France is Paris, which is situated on the Seine River.

**Prompt 2 (~200-word technical generation, `max_tokens=256, temperature=0`):**
> **User:** Explain how Vulkan compute shaders execute matrix-vector multiplication on a mobile GPU like Qualcomm Adreno, covering workgroups, subgroups, shared memory, and memory bandwidth. Write about 200 words.
>
> **Qwen3.5-9B:** On Qualcomm Adreno GPUs, Vulkan compute shaders execute matrix-vector multiplication (MVM) by leveraging a hierarchical parallel model optimized for mobile constraints. The developer partitions the matrix dimensions into **workgroups**, where each group processes a subset of the output vector. On Adreno, the hardware often supports **subgroups** within these workgroups, allowing threads to cooperate efficiently without full group synchronization, which is crucial for reducing latency on mobile devices.
>
> Inside the shader, the matrix is typically stored in **shared memory** (local memory) to minimize expensive global memory accesses. Since Adreno architectures have limited shared memory capacity compared to desktop GPUs, developers must carefully tile the matrix to fit within this constraint, often processing small blocks (e.g., 4x4 or 8x8) at a time. Threads within a subgroup load specific rows of the matrix and the corresponding vector elements into shared memory, performing the dot product locally.
>
> **Memory bandwidth** is the primary bottleneck on mobile GPUs. To mitigate this, the kernel is designed for high arithmetic intensity, ensuring that the number of FLOPs per byte fetched is maximized. By coalescing global memory accesses and utilizing the GPU's dedicated compute units, Adreno can achieve high throughput for small-tiled MVM operations

**Prompt 3 (sustained 88 s generation, `max_tokens=350, temperature=0`, opening excerpt):**
> **User:** Write a detailed step-by-step technical guide to building a minimal HTTP/1.1 server from scratch in C on Linux, covering TCP sockets, bind, listen, accept, parsing request headers, handling partial reads and writes, and sending framed responses with clean error handling.
>
> **Qwen3.5-9B:** `# Building a Minimal HTTP/1.1 Server in C: A Step-by-Step Technical Guide` — produced 350 clean markdown/C tokens covering prerequisites, project setup, POSIX socket headers (`sys/socket.h`, `netinet/in.h`, `arpa/inet.h`, `netdb.h`, `errno.h`, `signal.h`, `ctype.h`), and global state setup before hitting `max_tokens=350`.

---

## 6. Exact Commands to Reproduce

### Prerequisites on Development Host

- Zig `0.17.0` on `PATH`
- Hugging Face CLI (`hf`)
- `adb` (Android platform-tools) connected to the Fold; set `export TABLET_SERIAL=<fold-serial>` (from `adb devices`)

### 1. Build Patched `vulkan_tf` for Linux aarch64

```bash
git clone https://github.com/ashhart/TensorFold.git /tmp/TensorFold
git -C /tmp/TensorFold checkout 62352c0d500c793b533e9e51511329e924012934
git -C /tmp/TensorFold apply "$(pwd)/docs/omarchy/patches/tensorfold-vulkan-tf-adreno.patch"

(
  cd /tmp/TensorFold/engines/vulkan_tf
  zig build -Dtarget=aarch64-linux-gnu.2.35 --release=fast
)
```

### 2. Download Pinned Checkpoint on Host

```bash
hf download lmstudio-community/Qwen3.5-9B-MLX-4bit \
  --revision b455506b0f574c74616dbcd56879bde38fafcff3 \
  --local-dir /tmp/qwen35-9b-mlx4
```

### 3. Stage Binary and Weights Into Omdroid Guest

```bash
export TABLET_SERIAL=<fold-serial>

# Push binary
docs/omarchy/tools/gx.sh 'mkdir -p ~/.local/bin ~/models/Qwen3.5-9B-MLX-4bit'
docs/omarchy/tools/gpush.sh /tmp/TensorFold/engines/vulkan_tf/zig-out/bin/vulkan_tf \
  /home/omarchy/.local/bin/vulkan_tf
docs/omarchy/tools/gx.sh 'chmod +x ~/.local/bin/vulkan_tf'

# Push model files via /data/local/tmp + run-as (avoids pipe truncation on 5 GB shards)
adb -s "$TABLET_SERIAL" shell 'mkdir -p /data/local/tmp/qwen35-9b-mlx4'
adb -s "$TABLET_SERIAL" push /tmp/qwen35-9b-mlx4/. /data/local/tmp/qwen35-9b-mlx4/
adb -s "$TABLET_SERIAL" shell '
  run-as com.phoshdroid.app sh -c "
    cp -f /data/local/tmp/qwen35-9b-mlx4/* \
      files/usr/var/lib/proot-distro/installed-rootfs/omarchy/home/omarchy/models/Qwen3.5-9B-MLX-4bit/
  " && rm -rf /data/local/tmp/qwen35-9b-mlx4
'
```

### 4. Verify Vulkan Kernels and Run Inside Omdroid

Inside a terminal (`foot`) open in Omdroid — or via `docs/omarchy/tools/gx.sh`:

```bash
export VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json
export VULKAN_TF_NO_PACK=1
export VULKAN_TF_NO_VISION=1
export VULKAN_TF_PREFILL_CHUNK=8

# 1) Verify Adreno 840 device & kernel parity (expect: ALL PASSED (0 failure(s)))
~/.local/bin/vulkan_tf info
~/.local/bin/vulkan_tf bench

# 2) One-shot CLI generation
~/.local/bin/vulkan_tf generate ~/models/Qwen3.5-9B-MLX-4bit \
  --no-pack --max-context 2048 --temp 0 --max-tokens 64 \
  -p "What is the capital of France, and which river runs through it? Answer in one concise sentence."

# 3) OpenAI-compatible HTTP/SSE server
~/.local/bin/vulkan_tf serve ~/models/Qwen3.5-9B-MLX-4bit \
  --host 127.0.0.1 --port 8080 --name qwen3.5-9b \
  --no-pack --max-context 2048 --no-prefix-cache
```

### 5. Capture a Clean Screenshot on Multi-Display Android 16

On the Fold, pass `-d <display-id>` (from `adb shell dumpsys SurfaceFlinger --display-id`) so Android does not prepend a multi-display warning before the PNG header:

```bash
DISPLAY_ID=$(adb -s "$TABLET_SERIAL" shell dumpsys SurfaceFlinger --display-id | awk '/Display / {print $2; exit}')
adb -s "$TABLET_SERIAL" exec-out screencap -d "$DISPLAY_ID" -p > /tmp/omdroid-qwen35-demo.png
```

---

## 7. What Did Not Work

1. **Default Vulkan ICD discovery in the guest**: Plain `vulkaninfo` failed with `Found no drivers!` because `/opt/omarchy-android/mesa/root/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json` references `/usr/lib/libvulkan_freedreno.so` (which does not exist in the guest), and software-rendered/non-GPU shells do not export `VK_ICD_FILENAMES`. Explicitly exporting `VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json` resolved it immediately.
2. **Main TensorFold `-Dvulkan=true` binary and CPU fallback**: Hard-coded to Qwen3.5-2B (`error.UnsupportedQwenGeometry` for 9B), and TensorFold has no Qwen3.5 ARM CPU serving engine. Switching to `engines/vulkan_tf` resolved both.
3. **Unpatched `vulkan_tf` on Adreno/Turnip**: 2D `(32, 4, 1)` / `(32, 8, 1)` compute workgroups with wave-32 `OpGroupNonUniformShuffleXor` failed 9/15 benchmarks on Adreno's quad-tiled subgroup mapping. Converting those 10 shaders to 1D workgroups fixed all 9.
4. **Default `.vktf` QK4 repacking cache**: On first load without `--no-pack`, `PackContext.writer` buffers all ~5 GiB of packed QK4 tiles in host RAM while GPU weight buffers are simultaneously resident (~10 GiB peak), which threatens OOM on a 12 GB phone. Running with `--no-pack` / `VULKAN_TF_NO_PACK=1` keeps peak RSS at 5.24 GiB (at a ~13% microbenchmark trade-off: `17.8` vs `20.1 GB/s` raw Q4 GEMV).
5. **Default `max_prefill_chunk=256` on prompts >~25 tokens**: Without WMMA, all 32 layers of a single 45–66 token prefill `vkQueueSubmit` exceed Android KGSL's ~3–4 s GPU hang watchdog, causing `VK_ERROR_DEVICE_LOST` (`error.SubmitFailed`). Setting `VULKAN_TF_PREFILL_CHUNK=8` splits prefill into ~1–1.5 s submits and eliminated all `SubmitFailed` errors up through 66-token prompts and 350-token decodes.
6. **Unconditional VisionEncoder load in `vulkan_tf serve`**: `cmdServe` previously loaded Qwen3.5's ViT weights automatically, adding ~178 s of startup and ~1.5 GiB of GPU memory (`GpuTotal` 6.71 GB, `MemAvailable` down to 578 MB). Adding `VULKAN_TF_NO_VISION=1` brought `serve` down to the same 5.24 GiB footprint as `generate`.
7. **Streaming large files through `adb exec-in` / `gx.sh` curl**: Direct `curl` inside `gx.sh` returned empty responses in this environment, and `tar | adb exec-in` silently truncated `vocab.json`. Downloading on the host via `hf download` and transferring via `adb push` + `run-as cp` was reliable and fast.
8. **Bare `adb exec-out screencap -p` on a foldable**: Android 16 prints a 347-byte `[Warning] Multiple displays were found...` banner to stdout before the `\x89PNG` signature unless `-d <display-id>` is passed, corrupting naive PNG redirects.

---

## 8. Risk Notes

- **RAM pressure vs. Android LMK (highest operational risk):** Loading Qwen3.5-9B 4-bit consumes ~5.24 GiB process RSS / ~5.75–6.02 GB KGSL total out of 10.83 GiB physical RAM. Android's `lmkd` immediately evicts cached background apps to keep `MemAvailable` in the **0.87–1.18 GB** band. While Omdroid and `vulkan_tf` survived every test run cleanly, any additional memory pressure — enabling the vision encoder (`+1.5 GiB`), enabling `.vktf` repacking (`+5 GiB` transient), raising `--max-context` aggressively, or launching heavy desktop apps (e.g., Chromium) alongside the model — will push `MemAvailable` below 600 MB and risk an LMK kill of either `vulkan_tf` or Omdroid itself.
- **Thermal throttling & skin temperature:** Adreno 840 spikes to **93 °C** junction temperature within ~10 s of uncapped 99% compute before KGSL throttles clocks (`thermal_pwrlevel=5..8`), holding junction temp around **59–68 °C**. Expect decode throughput to drop from **~5.0–5.2 tok/s** burst to a **3.2 tok/s** transient trough (-38%) and settle at **3.8–4.0 tok/s** steady state, while battery temperature rises ~3 °C in 2.5 minutes and the phone body becomes noticeably warm.
- **Battery consumption:** Continuous 99% GPU inference drew ~1% battery per 2–3 minutes during benchmarking. Extended interactive sessions should be run on AC power.
- **Patch & upstream drift:** The demo relies on [patches/tensorfold-vulkan-tf-adreno.patch](patches/tensorfold-vulkan-tf-adreno.patch) against TensorFold `62352c0d`. The 1D workgroup subgroup fix is strictly Vulkan-spec-compliant and a clean candidate to upstream; the two env knobs (`VULKAN_TF_PREFILL_CHUNK`, `VULKAN_TF_NO_VISION`) could equally be exposed as CLI flags upstream.
