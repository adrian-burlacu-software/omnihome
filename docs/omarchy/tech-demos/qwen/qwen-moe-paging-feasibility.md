# A 35B-total / 3B-active MoE on the Fold, paging experts from flash

Design study for Omdroid. Research and arithmetic only: no model downloads, no GPU runs, no device
commands. Every figure is tagged **[measured]** (observed on hardware), **[cited]** (published, URL
given), **[computed]** (arithmetic on the two above, method stated) or **[assumed]**.

## Verdict

**Viable only under conditions.** On-demand expert paging is not speculative any more: a third-party
engine reports, decoding Qwen MoE on a **12 GB Android phone**, output byte-identical to the resident
model: **~1.6-1.7 tok/s with no cache**, **3.98 tok/s at the best fixed expert cache**, and **5.23 tok/s
with a capped-auto cache** (**5.01** at k=6) **[cited: github.com/Helldez/BigMoeOnEdge,
docs/benchmarks.md, "Benchmarks - Android (12 GB test phone)"; read directly, not from a summary]**.
The conditions, all of which matter:

1. **4-bit only.** Q4_K_M (0.648 bytes/param) or MLX affine 4-bit g64 (0.531). 8-bit is ~44 GB and
   cannot page at a useful rate even in principle.
2. **A large expert cache, pinned or anonymous, not the page cache.** The read figures are the ones to
   plan against: **480 MiB/token at a 2 GB cache (53 % hit) falling to 225 MiB at 4 GB (76 % hit)**
   **[cited: BigMoeOnEdge]**. `mmap`-only is a trap in the aggregate - its median rate looks fine at
   2.76 tok/s while aggregate throughput collapses to 0.36 on the model that cannot hold the cache
   **[cited: idem]**. Plain `mmap` of the 22.3 GB file collapses to
   **0.1 tok/s** on this model **[cited: idem]** — the page cache is the wrong eviction policy.
3. **Dense weights resident** (1.42 GB at Q4_K_M **[computed]**). They must not be re-read per token;
   keeping them out of the page cache was worth **3.2×** on a 5× RAM model **[cited: idem]**.
4. **Explicit large reads with intra-layer overlap**, not 4 KiB demand faults. O_DIRECT reads at
   ~1 MiB through 4 lanes, prefetched while the previous layer computes **[cited: idem]**.
5. **Do not trim top-k.** k=8 is the lossless setting; k=6 measured 5.8 tok/s vs 5.0 but changes the
   output **[cited: idem]**.
6. **Engine work in tensorfold, but less than "dense-only" suggests.** The shipped binary already carries
   MoE kernels - `MoeWmma`, `MoeWmmaTiledQk`, `MoeGuSituQk`, `MoeDownCombineQk`, `MoeBucketGemvDownF`,
   `MoeBucketGemvGuSituF` - plus top-k gating and expert handling **[measured: `strings` over
   `rootfs/overlay/etc/phoshdroid/ai/bin/vulkan_tf`]**, and its architecture table names `qwen3_moe`.
   So the routing math exists. What does not exist is a loader path proven against a sharded `qwen3_moe`
   checkpoint, and the expert pager itself: cache, prefetch, intra-layer overlap. That is streaming
   work on an existing kernel set, not a new kernel.
   *(An earlier draft called the engine dense-only; the binary contradicts that.)*
7. **Thermal honesty.** The Fold's GPU settles at **3.8–4.0 tok/s** after ~90 s on the 9B
   **[measured: tech-demo-qwen35.md]**. A 3B-active model does ~3.5× less work per token, so ~5 tok/s
   sustained is plausible — but it is the same order as the phone's demonstrated sustained ceiling.

What would change the verdict to plain *viable*: a 24 GB phone (Q4_K_M resident, no paging, ~14 tok/s
compute-bound) or 2-bit weights plus a 4 GB cache (I/O ceiling ~8.6 tok/s, quality risk).

## 1. What actually exists

| checkpoint | status | shape | licence |
|---|---|---|---|
| **Qwen4-35B-A3B** | **not a product.** A withdrawn AMD SGLang PR (30 Nov 2026) reconstructed the spec from deleted commits: hidden 2048, **40 layers**, **256 routed experts, top-8**, 512-wide MoE intermediate, 512-wide shared expert, head_dim 256, 2 KV heads, 1,048,576 ctx, 105 GB BF16 **[cited: orcarouter.ai/blog/qwen4-35b-a3b-leak]** | 35B/3B-class | unknown (unreleased) |
| **Qwen3.6-35B-A3B** | **real, on the Hub**, same expert geometry; 40 layers of which 30 are Gated DeltaNet linear attention and 10 full attention; vocab 248,320; 262,144 ctx; multimodal (ViT) **[cited: huggingface.co/Qwen/Qwen3.6-35B-A3B/config.json]** | 34.40 B total / 2.69 B active **[computed]** | Apache-2.0 **[cited: same card]** |
| **Qwen3-30B-A3B** | real; 48 layers, 128 experts top-8, 768-wide intermediate **[cited: huggingface.co/Qwen/Qwen3-30B-A3B/config.json]** | 30.5 B / 3.3 B | Apache-2.0 |

So: "Qwen 4 35B A3B" in the brief is a **premise, not a product**. The numbers below describe
**Qwen3.6-35B-A3B**, the shipping checkpoint with the identical expert geometry — which is what the
phone benchmarks actually ran. Qwen4-Max, the only shipped "Qwen4", is a closed-weight 2.4T hosted
model **[cited: orcarouter.ai, same article]** and is irrelevant to on-device work.

Parameter accounting from the config (all **[computed]**): routed experts 32.21 B (256 experts × 3
matrices × 2048 × 512 × 40 layers), shared experts 0.126 B, attention 1.02 B (0.27 full + 0.75
linear), lm_head 0.51 B, embeddings 0.51 B, router gates 0.02 B → **34.40 B total**; per token
8/256 of the experts (1.007 B) + shared + attention + lm_head = **2.69 B active**. The "35B-A3B"
name checks out.

## 2. Weight footprint

Bytes per parameter: Q4_K_M **0.648** (derived from the measured 22.3 GB file for this 34.40 B model
**[cited]**), MLX affine 4-bit group-64 **0.531** (4 bits + one fp16 scale per 64 **[computed]** from
the format the repo already loads), 2-bit **~0.35 [assumed]**.

| quantisation | total | dense / non-expert (must stay resident) | expert pool (pageable) | routed experts read per token, cold |
|---|---:|---:|---:|---:|
| Q4_K_M | 22.3 GB | 1.42 GB | 20.9 GB | **652 MB** |
| MLX 4-bit g64 | 18.3 GB | 1.16 GB | 17.1 GB | **535 MB** |
| 2-bit | 12.0 GB | 0.77 GB | 11.3 GB | **352 MB** |

Expert set: **256 experts per layer, 8 selected per token (3.125 %)**, one 512-wide shared expert per
layer always active, no per-expert shared split **[cited: config]**. A single expert is
3 × 2048 × 512 = 3.15 M parameters ≈ **2.0 MB at Q4_K_M [computed]** — a natural read granularity for
1–6 MiB O_DIRECT requests.

## 3. Bytes touched per token — the decisive number

Two measured anchors, same engine, same class of phone:

| model | cache | flash read / token | cache hit | tok/s |
|---|---:|---:|---:|---:|
| Qwen3-30B-A3B Q4_K_M | none | **1051 MiB** | — | 1.7 |
| Qwen3-30B-A3B Q4_K_M | 2 GB | 480 MiB | 53 % | 2.4 |
| Qwen3-30B-A3B Q4_K_M | 4 GB | 225 MiB | 76 % | 4.0 |
| Qwen3-30B-A3B Q4_K_M | auto ≤4 GB | 225 MiB | 76 % | **5.2** |
| Qwen3.6-35B-A3B Q4_K_M | 2 GB | 206 MiB | 56 % | 4.3 |
| **Qwen3.6-35B-A3B Q4_K_M** | **3 GB** | **144 MiB** | **65 %** | **5.0** |

All **[cited: BigMoeOnEdge docs/benchmarks.md]**; 30B rows are 256-token best-of, 35B rows a single
96-token run, which the authors flag as indicative rather than protocol-comparable.

The cold figure cross-checks the architecture: 30B-A3B's active routed experts are 1.81 B parameters
× 0.648 = 1.17 GB ≈ the measured 1051 MiB **[computed]**. For 35B-A3B the same arithmetic gives
**652 MB/token cold** — *less* than the 30B despite the larger total, because 8-of-256 is 3.125 %
where 8-of-128 is 6.25 %. That is the entire argument for sparse-by-total-dense-by-active MoE: the
bigger model is cheaper to stream.

Cache skew is what makes it work: a 3 GB cache is 14 % of the 20.9 GB expert pool yet serves **65 %**
of routed reads **[computed from measured hit rate]** — routing is heavily Zipf-distributed. The
always-read dense set (attention + lm_head, 1.42 GB) is resident and excluded from the per-token
number.

## 4. Storage bandwidth and the ceiling

Interface class of the device (SM-F976B = Galaxy Z Fold8 Ultra): **UFS 4.x**, LPDDR5X at 84.8 GB/s
**[cited: gsmarena/neoteo spec listings]**.

| figure | value | source |
|---|---:|---|
| UFS 4.0 peak sequential read | 4,200 MB/s | [cited: jonesconsortium.com/ufs-4-storage-architecture-mobile] |
| measured sequential read, flagship UFS 4.0 | 3,450–4,200 MB/s (SLC hit) | [cited: jonesconsortium.com/mobile-storage-speed-benchmark] |
| random 4 KiB read, QD32 | 92–120 K IOPS ≈ 0.38–0.49 GB/s | [cited: idem] |
| random 4 KiB read, QD1 latency | 62–78 µs | [cited: idem] |
| **effective in-engine read, cold 30B** | **1.79 GB/s** (1051 MiB × 1.71 tok/s) | [computed from measured] |
| **effective in-engine read, 35B @ 56 % hit** | **0.89 GB/s** (206 MiB × 4.3) | [computed from measured] |
| **effective in-engine read, 35B @ 65 % hit** | **0.72 GB/s** (144 MiB × 5.0) | [computed from measured] |

The ceiling is `tok/s ≤ bandwidth / bytes-per-token`. Cold, that is 1.79 GB/s ÷ 652 MB = **2.7 tok/s**
**[computed]**; at the 3 GB operating point the engine reads 151 MB/token and achieves 5.0 tok/s, so
the effective rate has fallen to 0.72 GB/s — fewer, more scattered reads are less efficient, and at
that point I/O is no longer what binds (see §5).

This repo has no storage-bandwidth measurement to cross-check against. Its only relevant measured
figure is the dense 9B running at 4 tok/s from **5.07 GiB of weights per token**, i.e. ~20 GB/s of
raw 4-bit bytes **[computed from measured: tech-demo-qwen35.md]** — and those weights are mmapped and
served from DRAM/page cache, not flash.

## 5. Compute and thermal

Measured on this project's Fold, Adreno 840, 4-bit GEMV `8192×8192`
**[measured: docs/omarchy/tech-demo-qwen35.md]**:

| kernel | time | raw bandwidth | FP16-equivalent |
|---|---:|---:|---:|
| Q4 affine g64 GEMV | 2.129 ms | 17.8 GB/s | 63.0 GB/s |
| QK4 packed GEMV | 1.880 ms | 20.1 GB/s | 71.4 GB/s |
| TFQ3 + FWHT-128 GEMV | 1.648 ms | 20.4 GB/s | 81.5 GB/s |
| DMA transfer copy (64 MiB) | 2.037 ms | 65.9 GB/s (R+W) | — |

In-RAM decode ceiling for 2.69 B active parameters at 0.531 B/param = 1.43 GB read per token → **14.3
tok/s** at 20.4 GB/s, **~10.6 tok/s** after the measured throttled ratio (see below) **[computed]**.
The CPU path is slower: **6.2 tok/s** in-RAM on the benchmark phone for the 30B, i.e. 0.16 s of compute
per token **[cited: BigMoeOnEdge, "infinite cache would only reach 1/compute ≈ 6.2 tok/s"]**.

Thermal, measured on this device: Adreno 840 hits **93.0 °C** junction within ~10 s of uncapped 99 %
load, then KGSL's governor clamps to `thermal_pwrlevel=5..8` holding **59–68 °C**; 9B decode falls
from **5.0–5.4 tok/s** burst through a **3.2 tok/s** trough to **3.8–4.0 tok/s** sustained (−25 %)
**[measured: tech-demo-qwen35.md]**. At 5 tok/s a 35B-A3B token costs ~1.43 GB of compute reads plus
~150 MB of flash reads; the GPU is still busy most of each 200 ms token, so expect the same class of
clamp. Storage adds its own power draw, which the 9B demo never paid.

**Which binds:** I/O below ~4 tok/s, compute above ~5. The I/O ceiling at the 3 GB cache (4.8 tok/s
at 0.72 GB/s) and the measured 5.0 tok/s agree within noise, and the engine's own split says compute
(0.161 s) and I/O (0.127 s serial) are nearly balanced, with overlap hiding the I/O down to a 0.058 s
stall **[cited: BigMoeOnEdge]**. So the phone sits right at the crossover: no single lever is worth
much more than 20 %, and any engine that does not overlap loses ~25 %.

## 6. The kernel side

What Android actually allows, measured on a 12 GB Android 16 phone by the same project
**[measured: BigMoeOnEdge docs/android-memory.md]**:

| lever | verdict |
|---|---|
| `mlock` / `mlockall` / `MAP_LOCKED` | **dead**: `RLIMIT_MEMLOCK` = **65,536 bytes soft and hard** (AOSP `init.rc`); raising it needs `CAP_IPC_LOCK` |
| cgroup `memory.min`/`low` | absent (memcg v1 on these devices) |
| MGLRU | vendor-disabled (`/sys/kernel/mm/lru_gen/enabled = 0x0000`) |
| `MADV_HUGEPAGE` | no-op (THP `[never]`) |
| `MADV_COLD` / `MADV_PAGEOUT` | the one unprivileged reclaim lever: choose your own victims |
| **dma-buf via `AHardwareBuffer`** | **the one real pin**: pages stay because a device may DMA them; **1.00× anon read bandwidth** (59.0 GiB/s at 4 threads), **+17.9 % decode**, capped at **2047 MiB per buffer** |

Consequences for a paging design:

- **Page granularity and alignment.** 4 KiB pages; an O_DIRECT expert read wants 4 KiB alignment and
  1 MiB+ request sizes. A demand-fault path yields one 4 KiB read per fault — the engine measures a
  per-token stream of sixteen 4 KiB reads as "under 1 % of a decode step", i.e. negligible only
  because the dense weights are already resident **[cited: idem]**.
- **`mmap` vs explicit reads.** `mmap` makes eviction free but re-read; the kernel's LRU is content-
  blind, so a 22.3 GB mapping on 11.3 GB of RAM becomes a fault storm (measured: 0.1 tok/s, single
  tokens of 8.15 s on the 30B) **[cited]**. O_DIRECT plus an app-owned LRU is the proven shape. It
  also keeps the rest of the system alive: `mmap`-only forces the kernel to evict other apps, which
  the token rate hides and the user feels.
- **Android page cache is not a plan.** `lmkd` never reclaims, it kills; it early-returns while
  `SwapFree ≥ 10 %`, and these devices carry 12 GB of zram swap, so nothing protects your pages and
  nothing warns you before the kill. 4-bit weights are high-entropy and store near-uncompressed in
  zram **[cited: idem]**.
- **Filling Vulkan buffers without a copy.** Vulkan has no file-backed buffer. Two routes: (a) `pread`
  into a host-visible buffer — one DRAM copy at 65.9 GB/s measured **[measured: this repo's DMA
  microbenchmark]**, cheap relative to a 0.72 GB/s flash budget; or (b) import the `mmap`ed file
  directly with `VK_EXT_external_memory_host` (`minImportedHostPointerAlignment` typically 4096;
  buffers only) **[cited: docs.vulkan.org VK_EXT_external_memory_host]**. Adreno 840 support for (b)
  is **unverified** and must be probed before it is designed in **[assumed]**. Either way, the expert
  buffer must be one of the 2047 MiB-capped dma-bufs if it is to be pinned.
- **Dense weights: already solved in this repo.** The 9B runs from 4.8 GiB available because its
  weights are mmapped and Android evicts caches under pressure **[measured: docs/omarchy/r20-report.md]**.
  For a paging engine that trick stops working at 2× RAM; the dense 1.42 GB should go in a pinned
  dma-buf and stay there.

## 7. Prior art elsewhere

| system | hardware | result | source |
|---|---|---|---|
| **BigMoeOnEdge** | 12 GB phone, UFS 4.x | 30B-A3B 1.7 → 5.2 tok/s (cache 0 → 4 GB); 35B-A3B **5.0 tok/s** @ 3 GB, 0.1 tok/s on mmap | [cited: github.com/Helldez/BigMoeOnEdge] |
| **GimmeMoE** | Galaxy S25-class 12 GB (SM-S938B) | Qwen3-30B-A3B Q4_K_M: mmap **1.01** vs 2 GiB-cache streaming **0.57** tok/s (median of 5) — streaming is not automatically a win | [cited: github.com/nightowl2626/gimmemoe] |
| llama.cpp `mmap` on a >RAM MoE | 12 GB phone | means of ~2 tok/s but a 0.15 tok/s worst token and 8.15 s stalls; Gemma-4-26B collapses to 0.36 tok/s aggregate | [cited: BigMoeOnEdge benchmarks.md] |
| Ollama `use_mmap` | 12 GB phone | MoE models are always loaded into RAM; `use_mmap` ineffective; users fall back to llama.cpp (30B "faster than I can read", gpt-oss-120b ~2 tok/s) | [cited: github.com/ollama/ollama/issues/12615] |
| SSD-LLaMA | NVMe 9 GB/s, consumer PC | trillion-param MoE at 1+ tok/s; explicitly a bandwidth-roofline problem | [cited: arxiv.org/html/2609.18110] |
| Apple "LLM in a flash" / PowerInfer | phone/laptop | the canonical storage-sparsity argument; PowerInfer-2 puts hot neurons on-device and the rest elsewhere | [cited: arxiv.org/html/2610.36564v1 §7] |
| DeepSpeed-Inference / ktransformers | desktop GPU + CPU | expert offload to **CPU RAM**, not flash; ktransformers holds experts in RAM. No phone result | [cited: arxiv.org/html/2609.18110 §2] |

**TensorFold "Living Weights" is not prior art for paging.** Read on this box
(`~/Development/pentatonic/TensorFold/docs/living-weights.md`, 405 lines), `--slide` is a *fact
learner*: it writes learned facts into the model's own 4-bit weights and persists them to safetensors,
with snapshots and rollback. What it actually achieved: 5.3 s clone-snapshot / 2.6 s check / 5.6 s
rollback of an 18.5 GB checkpoint on an M3 Ultra (35 s / 2.6 s / 58–91 s on a GB10's ext4), **~16 %
slower decode with 21 facts in the pocket**, and 90 % supplied-recall / 90 % earlier-fact-retention
gates **[measured: that doc]**. It is a desktop-class weight-*writing* mechanism; it never pages
weights from storage. The repo's actual paging-adjacent prior art is the measured fact that the 9B's
weights are mmapped and Android evicts caches around them (`docs/omarchy/r20-report.md`), plus the
`.vktf` QK4 repack cache (a 5 GiB transient that already threatens OOM on 12 GB
**[measured: tech-demo-qwen35.md]**).

## Scenario table

`bytes/token` is flash read per decoded token (dense resident). `I/O ceiling` =
effective flash bandwidth ÷ bytes; `compute ceiling` = 1.43 GB of 4-bit active weights ÷ 20.4 GB/s
raw, ×0.74 for the measured thermal ratio. Measured rows come from the cited phone benchmark.

| scenario | bytes/token | eff. flash BW | I/O ceiling | compute ceiling | measured tok/s | binds first |
|---|---:|---:|---:|---:|---:|---|
| Q4_K_M, no cache (cold) | 652 MB [computed] | 1.79 GB/s [computed] | 2.7 | ~10.6 | 1.7 (30B analogue) [measured] | **I/O** |
| Q4_K_M, 2 GB cache | 206 MiB (216 MB) [measured] | 0.89 GB/s [computed] | 4.1 | ~10.6 | 4.3 [measured] | I/O-led, near balance |
| **Q4_K_M, 3 GB cache** | **144 MiB (151 MB)** [measured] | **0.72 GB/s** [computed] | **4.8** | ~10.6 | **5.0** [measured] | **compute (at balance)** |
| Q4_K_M, 3 GB, k=6 (lossy) | 91 MiB (95 MB) [measured] | 0.55 GB/s [computed] | 5.8 | ~10.6 | 5.8 [measured] | compute |
| MLX 4-bit, 3 GB cache | ~124 MB [computed: 535 MB × the measured 22 % byte ratio] | 0.72–1.8 GB/s | 5.8–14 | 14.3 burst / 10.6 sustained [computed] | none yet | compute |
| 2-bit, 3 GB cache | ~81 MB [computed: 352 MB × the same 22 % ratio] | ~0.7 GB/s | ~8.6 | ~14 | none | compute; quality risk |
| mmap only, no streaming | page faults | ~0.65 GB/s at 48 KiB × 1 [cited, Mac SSD] | 0.1–2.0 unstable | — | 0.1 (35B) / 2.0 mean 30B [cited] | page-cache thrash |
| **24 GB phone, Q4_K_M resident** | 0 (no paging) | — | — | ~14 burst / ~10.6 sustained | hypothetical | compute |

Reading the table: the lossless operating point on this RAM class is **Q4_K_M + 3 GB expert cache**,
worth **5.0 tok/s**, and it is where the two ceilings cross. Everything above it is compute work
(better kernels, or k=6 at a quality cost); everything below it is storage.

## What Omdroid would have to build

1. MoE routing in tensorfold: 256-expert top-8 per layer, shared expert, sigmoid/softmax gate — the
   engine currently dispatches one dense FFN per layer.
2. An expert store: per-expert byte ranges in the MLX-format shards (2.0 MB each at 4-bit), a bounded
   LRU sized from free RAM (3 GB target), `pread`/O_DIRECT with 4 lanes, and a per-layer prefetch of
   the next layer's routed set.
3. Dense weights (attention, lm_head, embeddings, shared experts) resident — mmap is fine at this
   size, a pinned dma-buf if reclaim proves costly.
4. Overlap: issue layer L+1's expert reads while L computes. Measured worth 3.47 → 3.98 tok/s on the
   30B and a 0.058 s stall **[cited]**.
5. A RAM gate re-derived for paging: the current three-way gate assumes weights ≈ resident footprint
   (`docs/omarchy/r20-report.md`); a paging engine's footprint is dense + cache + KV, not weights.

None of this touches the X/Wayland side; it is inference-engine work plus a settings choice.

## Uncertainty

- The 35B bench rows are a **single 96-token run**, self-reported by a third-party repo
  **[cited]**, not a device measurement of ours. The 30B rows use a 256-token best-of protocol; the
  spread between sessions on the same levers was 3.98 → 5.23 tok/s, i.e. device state moves the
  number by ~30 % **[cited: idem]**.
- GimmeMoE's independent 12 GB measurement contradicts the win at a 2 GiB cache (0.57 vs mmap 1.01
  tok/s) **[cited]**. Cache size and kernel backend, not the idea, separate them; treat 5 tok/s as
  achievable-with-the-right-engine, not as a property of the model.
- Nothing here was run on the Fold. The Fold figures used are hardware specs **[cited]** and the 9B
  dense demo **[measured]**; the paging rates are cited from a Snapdragon-class 12 GB phone with UFS
  4.x.
- `VK_EXT_external_memory_host` support on Adreno 840 is **unverified**; the probe is one
  `vkGetPhysicalDeviceProperties2` call plus a `getMemoryHostPointerPropertiesEXT` on a page-aligned
  mapping.
