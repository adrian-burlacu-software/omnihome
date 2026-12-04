# Qwen4-35B-A3B on the phone through llama.cpp in the guest

Research round `research/qwen4-llamacpp` (worktree `proot-post-llama`, cut from `origin/main` = `1358bee`).
Target: Galaxy Z Fold, Android 17, 12 GB RAM, Adreno 840 (Snapdragon 8 Elite Gen 5, Oryon CPU), Omdroid's
Arch Linux ARM guest under proot. Nothing here was run on the phone: every on-device number is an estimate
and says so. What *was* run is listed in the status table with its proof.

## STATUS TABLE

| # | Question | Status | Proof |
|---|----------|--------|-------|
| 1 | llama.cpp supports `qwen4_moe`? | **YES (text)**: PASS | PR #33626 `model: qwen4`, merged 2026-12-03 18:18:57 UTC as `74e7f44650`; on master (master 10 ahead); in tag `v1.1.1` / release `b12977`. `test-llama-archs -a '^qwen4exp$'` on the aarch64 build under qemu: `OK (0.00e+00) / OK / OK (3.56e-15)`, `all 1 test(s) passed` |
| 2 | Quant that fits 12 GB | ANSWERED (sizes measured, RSS estimated) | GGUF headers of 9 files read over HTTP range requests (16 MiB each, no weights downloaded); per-role byte counts below |
| 3 | mmap streaming in the guest | ANSWERED (published numbers + estimate) | `Helldez/BigMoeOnEdge` `docs/benchmarks.md` read raw (41,526 B, 627 lines); figures quoted below |
| 4 | Vulkan on Adreno 840 | ANSWERED: **CPU-only first**; Vulkan is an experiment | No published llama.cpp results on Turnip + Adreno 840; every Adreno 840 llama.cpp bug report is on Qualcomm's proprietary driver; ops checked in source |
| 5 | aarch64 binary for the guest | **PASS** (both routes) | Official `b12977` `ubuntu-arm64` / `ubuntu-vulkan-arm64` and a zig 0.17 cross-build: `ELF 64-bit LSB … ARM aarch64`, `Machine: AArch64`, `--version` runs under `qemu-aarch64-static` against the guest image's own glibc 2.43 |
| 6 | Token-rate estimate | ESTIMATE (not measured on device) | UD-IQ2_XXS: **~2-3 tok/s** decode, ~20-50 tok/s prompt, ~10-20 s to first token; assumptions below |

**The four answers.** llama.cpp supports Qwen4 today (text; the vision projector path exists but was not exercised).
The recommended quant is **`unsloth` UD-IQ2_XXS, 11.88 GB model shard + 11.52 GB PLE shard = 23.40 GB download**;
UD-IQ1_S (21.27 GB) is the lower-risk first run. A working aarch64 `llama-cli` / `llama-server` / `llama-bench` was
produced (zig, 15.6 / 15.5 / 9.0 MB, glibc ≥ 2.34 only) and the official release build also runs. Estimated
**~2-3 tok/s** generation with plain llama.cpp on the CPU, with multi-second stalls; Q4-class files will not be usable.

### Premise corrections

- **The model is bigger on disk than "35B" suggests.** The BF16 checkpoint is 113.6 GB (~56.8B parameters) because
  Qwen4 carries an n-gram per-layer-embedding (PLE) table of ~20.5B values (16 heads x ~10.0M rows x 128). In
  GGUF it is a separate **11.52 GB shard** (IQ4_NL in every unsloth quant up to Q4; 15.36 GB for Q5, 21.76 GB for
  Q6/Q8). llama.cpp maps it lazily (`TENSOR_READ_LAZY`), so it costs disk, not RAM.
- **The guest has glibc 2.43, not a 2.35-era glibc** (`docs/omarchy/tech-demo-qwen35.md:17`; the qemu runs below used
  the 0.0.36 image's own `libc.so.6`). It changes nothing: both builds need ≤ 2.38.
- **BigMoeOnEdge's ~1.6-1.7 tok/s is its cache-less O_DIRECT streaming** (Qwen3-30B 1.71, Gemma-4 1.61). With an
  expert cache it reaches 3.98 / 2.78 tok/s, and 5.0 tok/s on Qwen3.6-35B-A3B.
- **Per token, prompt processing is faster than generation**, not slower (~20-50 vs ~2-3 tok/s). What feels slow
  is the fixed cost every prompt pays: a sweep over all routed experts, plus compute (section 6).

## 1. Does llama.cpp support `qwen4_moe` today?

**Yes.** PR [#33626](https://github.com/ggml-org/llama.cpp/pull/33626) "model: qwen4" (ngxson), merged
**2026-12-03 18:18:57 UTC** as **`74e7f44650e264c311e777cd894e24f9847dc050`** into `master`. On 2026-12-04, master
was 10 commits ahead of it (`compare/74e7f44650...master`: `ahead`, behind 0). It is also in the tag `v1.1.1`
(`1579b02545`, 8 ahead) and in release **`b12977`**, whose binaries print `commit 1579b0254`.

How it works: Qwen4 reuses llama.cpp's existing `qwen4exp` architecture, which arrived with Qwen3.8-Flash-Next in
[#27742](https://github.com/ggml-org/llama.cpp/pull/27742) (2026-08-27). That architecture already implements:
- hyper-connections (`hc_count 4`);
- the QSA sparse-attention lightning indexer;
- the PLE n-gram table;
- Gated-DeltaNet linear attention on 30 of the 40 layers;
- the MTP head.

PR #33626 adds:
- the `Qwen4Moe*` / `Qwen4*` HF class names, mapped to `qwen4exp` in the converter;
- the `qwen4` tokenizer pre-type (Qwen3.5 hashing with `ignore_merges`);
- `LLM_TYPE_35B_A3B` for the 40-layer variant, and a dense-FFN fallback for layers with no experts;
- `templates/Qwen4-35B-A3B.jinja` and its chat-parser tests;
- `reasoning_effort: "off"` in the server.

The GGUFs carry `general.architecture = qwen4exp` with `block_count 41` (40 + the MTP block), 256 experts, top-8,
expert FFN 512, a shared expert of 512, and PLE on layer 1.

What works, precisely:
- **Text generation:** yes. The graph ran on the aarch64 CPU backend (`test-llama-archs`, section 5).
- **Vision:** the converter registers `Qwen4MoeForConditionalGeneration` with `Qwen4ExpVisionModel(Qwen3VLVisionModel)`,
  commented "the vision tower is an unmodified Qwen3-VL ViT". Both `ggml-org` and `unsloth` publish `mmproj` files
  (0.90 GB BF16). This round did **not** exercise vision; on a 12 GB phone the ViT is extra RAM anyway.
- **MTP speculative decoding:** the head is in the unsloth main shard (0.45-0.55 GiB). `ggml-org` ships it as separate
  `mtp-*.gguf` files, and `--mtp` downloads it. It is not part of the recommended setup.

## 2. Which quant fits 12 GB?

**None fits in RAM.** The smallest model shard is 9.75 GB, and a 12 GB phone running Omdroid leaves about 4.5-5 GiB
to one process: TensorFold's run on this phone peaked at a 5.24 GiB RSS and left 0.87-1.18 GB to Android (`r19-report.md`).
So every option is mmap streaming. The question becomes which quant keeps the always-read part small and the
streamed part cheap.

How the columns were measured and derived:
- Sizes and roles come from each file's GGUF header, read with HTTP range requests (`gguf_head.py` logic: tensor
  sizes from offset deltas, grouped by name; 16 MiB fetched per file).
- **Dense** = the tensors read on every token: attention, linear attention, hyper-connections, the indexer, the
  router, the shared expert and the output head.
- **Bytes/token** = dense + routed experts x 8/256.
- The token-embedding and PLE rows read per token are a few KB and are left out.

| Quant (repo) | Model shard | + PLE shard | Download | Routed experts | Dense (every token) | Bytes / token | `--no-mmap` RSS | mmap hot floor | Experts cached at 4.5 GiB | Repack trap |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| UD-IQ1_S (unsloth) | 9.75 GB | 11.52 GB | 21.27 GB | 6.89 GiB | 1.42 GiB | 1.64 GiB | ≈9.6 GiB: no | ≈1.9 GiB | 37 % | none |
| UD-IQ1_M | 10.83 GB | 11.52 GB | 22.35 GB | 7.89 GiB | 1.42 GiB | 1.67 GiB | ≈10.6 GiB: no | ≈1.9 GiB | 33 % | none |
| **UD-IQ2_XXS** | **11.88 GB** | 11.52 GB | **23.40 GB** | 8.67 GiB | 1.62 GiB | **1.89 GiB** | ≈11.6 GiB: no | ≈2.1 GiB | 27 % | none |
| UD-IQ2_M | 15.09 GB | 11.52 GB | 26.61 GB | 11.61 GiB | 1.68 GiB | 2.04 GiB | ≈14.6 GiB: no | ≈2.2 GiB | 20 % | none |
| UD-Q2_K_XL | 16.16 GB | 11.52 GB | 27.68 GB | 12.36 GiB | 1.92 GiB | 2.31 GiB | ≈15.6 GiB: no | ≈2.4 GiB | 17 % | none |
| UD-IQ3_XXS | 17.21 GB | 11.52 GB | 28.74 GB | 13.20 GiB | 2.06 GiB | 2.47 GiB | ≈16.5 GiB: no | ≈2.6 GiB | 15 % | 1.13 GiB Q4_K experts to RAM |
| UD-IQ4_XS | 20.52 GB | 11.52 GB | 32.04 GB | 16.25 GiB | 1.93 GiB | 2.44 GiB | ≈19.6 GiB: no | ≈2.4 GiB | 13 % | 5.6 GiB: OOM at load |
| UD-Q4_K_M | 23.66 GB | 11.52 GB | 35.18 GB | 18.77 GiB | 2.34 GiB | 2.93 GiB | ≈22.5 GiB: no | ≈2.8 GiB | 9 % | 16.6 GiB: OOM at load |
| Q4_K_M (ggml-org) | 36.01 GB, one file with the PLE table as Q5_0 (13.1 GiB) | – | 36.01 GB | 18.16 GiB | 1.97 GiB | 2.54 GiB | ≈20.9 GiB: no | ≈2.5 GiB | 10 % | 18.2 GiB: OOM at load |

Not listed: Q5/Q6/Q8/BF16 (42-111 GB) and the `orcarouter` abliterated Mix-31G/33G single files (30.9 / 33.1 GB).
They are all bigger than UD-Q4_K_M.

How to read the columns:
- **`--no-mmap` RSS** = the model shard read into anonymous memory, plus about 0.5 GiB for the KV cache, recurrent
  state and compute buffers. Even the smallest quant needs about 9.6 GiB, so **non-mmap loading is out for every
  Qwen4 file.** In v1.1.1 that is `--load-mode none` or `dio`; there is no `--no-mmap` flag any more. The lazy PLE
  table stays mmapped either way (`llama-model-loader.cpp:1592`).
- **mmap hot floor** = dense + about 0.5 GiB. The page cache fills the rest of the RAM Android grants, so the RSS
  floats up to about 4.5-5 GiB.
- **Experts cached at 4.5 GiB** = the share of routed-expert bytes that fit in a 4.5 GiB budget once the hot floor
  is paid.
- **Repack trap:** llama.cpp repacks Q4_0/Q4_K/Q2_K/Q5_K/Q6_K/IQ4_NL/MXFP4/Q8_0 weights, `MUL_MAT_ID` experts
  included, into anonymous RAM by default (`ggml-cpu/repack.cpp:4979-5150`, `5231`). A file with K-quant experts
  therefore copies them all into RAM at load and is killed. **Those files need `--no-repack` (`-nr`).** The unsloth
  IQ-quants keep IQ-type experts, which are not repackable, so the experts stay mmapped. Their dense tensors
  (Q4_K/Q5_K/Q6_K/Q8_0) *are* repacked into anonymous RAM. That is exactly the "dense weights out of the page cache"
  policy BigMoeOnEdge found decisive (section 3), so keep the default repack for them.

**Recommendation.**
- **First run: UD-IQ1_S.** It is the smallest model shard (9.75 GB), the closest to "fits", and the least
  memory-pressure risk, at a visible quality cost.
- **Usable: UD-IQ2_XXS** (11.88 GB + 11.52 GB = 23.40 GB). It keeps 2-bit-class experts and a 1.62 GiB dense set,
  at about 1.05x device RAM: the regime where plain llama.cpp mmap was measured to work (unstably), not the one
  where it collapses.
- **Quality step that needs an expert-streaming engine: UD-Q2_K_XL.** It has 3-bit-class experts, but at 16.2 GB it
  sits at the collapse edge for plain mmap.
- **Q4-class files (≥ 20.5 GB) are not realistic on 12 GB with plain llama.cpp.**

## 3. Will mmap streaming work in this guest?

**Mechanically yes, practically barely.** Under proot, `mmap` of a regular file and its page faults are plain kernel
work. proot's ptrace only intercepts path syscalls, so faults pay nothing extra. At load, llama.cpp:
- calls `posix_fadvise(SEQUENTIAL)` on the file;
- issues `POSIX_MADV_WILLNEED` over every non-lazy range, i.e. the whole model shard;
- sets `MADV_RANDOM` on the lazy PLE table (`src/llama-mmap.cpp:714-748`).

So the first load streams the model shard once and pushes other apps' pages out.

Published evidence: [BigMoeOnEdge `docs/benchmarks.md`](https://github.com/Helldez/BigMoeOnEdge/blob/main/docs/benchmarks.md),
read raw on 2026-12-04. The device is a 12 GB phone (MemTotal 11,366,276 kB), Snapdragon class, UFS 4.x, Android 16,
4 threads, greedy decoding, 256 tokens.

| Model (Q4_K_M) | Size, x RAM | **Plain llama.cpp mmap** (their "solo mmap"/"mmap baseline") | Their streaming engine |
|---|---|---|---|
| Qwen3-30B-A3B | 18.5 GB, 1.64x | mean **2.00 tok/s**, median 2.76, slowest token 0.15 tok/s (6.7 s), p5 0.93 | 1.71 (cache 0, 1051 MiB flash/token) to 3.98 (cache 4000 + overlap) |
| Gemma-4-26B-A4B | 17.0 GB, 1.51x | mean **0.36 tok/s**, median 0.44 | 1.61 to 2.78 |
| Qwen3.6-35B-A3B (256 experts, top-8, hybrid GDN; the closest relative of Qwen4) | 22.3 GB, ~2x | **"0.1 unstable"**: "the mmap baseline collapses into a fault storm" | 4.3 (cache 2000, 56 % hit) to 5.0 (cache 3000, 65 % hit), lossless |
| gpt-oss-120b | ~60 GB, 5.2x | 0.09 | 2.2 (k=2, lossy) |

Their reading: "`mmap`-only is a trap". Its median looks fine, but "a handful of page-cache-eviction stalls (single
tokens as slow as 8 s) dominate", and while they last "the phone is effectively unusable for anything else". The
in-RAM decode ceiling on that SoC was "1/compute ≈ 6.2 tok/s (Qwen)". Their gains come from three levers:
- a bounded expert cache read with O_DIRECT (2-4 GiB);
- intra-layer I/O/compute overlap;
- dense weights moved to anonymous memory (`--dense-weights anon`, worth 3.2x on gpt-oss).

**Verdict for plain llama.cpp in Omdroid.** Omdroid's own footprint (Termux:X11, the guest desktop) leaves less page
cache than their adb-shell runs had. Measured as model size against device RAM:

| Quant | Model shard vs device RAM | Expected plain-mmap regime |
|---|---:|---|
| UD-IQ2_XXS | 1.05x | Below the Qwen3-30B case (1.64x, which worked at ~2 tok/s mean with stalls). Workable. |
| UD-Q2_K_XL | 1.43x | Near the edge |
| UD-Q4_K_M | 2.09x | The measured Qwen3.6 collapse (~0.1 tok/s): not usable |

So plain llama.cpp is **usable for short Q&A with UD-IQ1_S / UD-IQ2_XXS, not for long chats or agent loops.**
BigMoeOnEdge's optimiser is what turns this model class into 4-5 tok/s.

Flags that matter:

| Flag | Use | Why |
|---|---|---|
| `--load-mode none` or `dio` (v1.1.1 has no `--no-mmap`; `-lm/--load-mode` replaced it) | **never** | Reads the whole model shard into RAM (≥ 9.6 GiB); OOM for every quant |
| `--load-mode mlock` / `mmap+mlock` (the old `--mlock`) | **never** | Would pin 9-22 GiB; fails or gets killed |
| `--load-mode auto` (default) / `mmap` | keep | mmap |
| `-lzm/--lazy-mode auto` (default) | keep | "auto: on, but only for tensors larger than 4 GiB": the 10.7 GiB PLE table is read row by row on demand (requires mmap) |
| repack (default on) / `-nr` | keep on for UD-IQ1/IQ2/Q2_K_XL; **`-nr` for any file with K-quant experts** | Section 2's repack trap |
| `-ngl` | `0` (CPU build has no GPU) | Vulkan in section 4 |
| `-c` | 4096-8192 is cheap | Only 10 of 40 layers keep a KV cache (2 KV heads x 256 x K+V x f16 ≈ 20 KiB/token, 80 MiB at 4096). The lightning indexer keeps at most 2048 positions per query |
| `-fa` | default `auto` | CPU flash attention is fine |
| `-t` | 4-6; measure 4/6/8 with `llama-bench` | 8 Oryon cores; more threads mean more concurrent page faults but more heat |
| `-ub` / `-b` | default 512; `-ub 1024 -b 2048` for long pastes | A larger ubatch spreads the full expert sweep over more prompt tokens |
| `-rea off` (`--reasoning off`) | yes for chat | The template thinks by default; at 2-3 tok/s a 500-token think costs 3-4 min |
| `--override-kv qwen4exp.expert_used_count=int:6` | optional, lossy | Top-8 to top-6 cuts expert reads 25 %. BigMoeOnEdge measured +22-24 % tok/s for k=6 on Qwen3/Gemma; the output changes |
| `--ple <path>` | optional | "Paths may live anywhere, including on different drives": the PLE shard can sit on slower or shared storage, since it is read ~16 small rows per token |

## 4. Vulkan on the Adreno 840

The guest's GPU stack is Mesa **Turnip** (`Mesa 26.3.0-devel`, Vulkan 1.4.359) over `/dev/kgsl-3d0`, loaded through
`VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json`. TensorFold's `vulkan_tf` ran Qwen3.5-9B on this phone
through it (`docs/omarchy/tech-demo-qwen35.md`, `r19-report.md`). llama.cpp's Vulkan backend (v1.1.1) implements every
special op `qwen4exp` builds: `LIGHTNING_INDEXER`, `DSV4_HC_POST`, `TOP_K_MASK`, `GATED_DELTA_NET`, `SSM_CONV`, `CUMSUM`
and `TOP_K` (all present in `ggml-vulkan.cpp`). So it can in principle run the model.

Published reports, none of them Turnip on an Adreno 840:
- **Adreno 840, Qualcomm proprietary driver:**
  - [#30654](https://github.com/ggml-org/llama.cpp/issues/30654): quantized `MUL_MAT` gives wrong results for n=2-9
    on q4_0…q4_K…iq4_xs (`ERR` 1.0-6.0 against a 0.0005 threshold). Closed by the stale bot, not fixed.
  - [#30653](https://github.com/ggml-org/llama.cpp/issues/30653): tq1_0 failures.
  - [#30649](https://github.com/ggml-org/llama.cpp/issues/30649): full offload crashes inside
    `vkGetDeviceFaultInfoEXT`. Still open.
- **Adreno 830, proprietary driver:**
  - [#28635](https://github.com/ggml-org/llama.cpp/issues/28635): `vkCreateComputePipelines` fails for
    `mul_mat_vec_q4_k`.
  - [#29786](https://github.com/ggml-org/llama.cpp/issues/29786): aborts at `-ngl ≥ 1`. **Turnip works with the same
    binary and arguments.**
- **Turnip on Adreno 830** ([#27191](https://github.com/ggml-org/llama.cpp/issues/27191)): the GPU clock drops between
  submissions and hurts token generation. A Mesa KGSL power-constraint patch took a small MoE from 21.0 to 31.5 tok/s.
- **GPU vs CPU on Snapdragon:**
  - snapbench sums up the scattered data as "the Adreno GPU paths are often slower than the CPU".
  - On an Adreno 830 with OpenCL, a 7B Q4_K_M gave 3.7x faster prefill but 17 % slower generation than the CPU
    (llama.cpp discussion #23736). That data is OpenCL on the vendor driver, which the guest cannot reach.
- **This phone and this driver (TensorFold):** its shaders needed a fix for subgroup ordering before they passed
  correctness, and KGSL's ~3-4 s single-submit watchdog forced prefill chunks of 8.

Two more constraints:
- **The weights cannot live on the GPU.** The GPU shares the same 12 GB of LPDDR, and Vulkan buffers are not
  pageable. The only sane offload is the MoE hybrid `-ngl 99 --cpu-moe`: the dense set (1.4-2.3 GiB) in GPU memory,
  every routed expert on the CPU through mmap. Decode stays bound by the expert reads on the CPU side, so the gain
  would mostly be prompt processing.
- **OpenCL and Hexagon are not reachable.** The `linux-arm64-snapdragon` release has the OpenCL (Adreno) and
  Hexagon (NPU) backends, but they need Qualcomm's bionic vendor libraries, which the glibc guest cannot load.

**Verdict: run CPU-only.** Vulkan is an experiment with no published Turnip/A840 correctness data. Validate before
trusting a token (section 7, step 5): `--list-devices` must show Turnip, and greedy output from `-ngl 0` and
`-ngl 99 --cpu-moe -ub 32` must match.

## 5. A binary in the guest

Both routes produce aarch64 binaries that start against the guest's own libraries. The libraries came from the
release-0.0.36 image (`proot-post-rel036/app/src/main/assets/rootfs.bin`, a zstd tar), unpacked into a sysroot for
`qemu-aarch64-static -L`. That image is Arch Linux ARM with glibc 2.43, libstdc++ 6.0.35, OpenSSL 3 and vulkan-loader
1.4.357.

**(a) Official release `b12977` (= `v1.1.1`, commit `1579b0254`, contains the qwen4 commit). The route for users.**

| Asset | Bytes | sha256 (matches GitHub's digest) |
|---|---:|---|
| `llama-b12977-bin-ubuntu-arm64.tar.gz` | 19,314,037 | `529eec8ca95e3efda5bfe0adc5d9b14ea034dfeb43d6916028f75e74aa071b8d` |
| `llama-b12977-bin-ubuntu-vulkan-arm64.tar.gz` | 29,302,450 | `de471cf4f19b56cf41e08ea224ab821977a5d04073e493719e1b37fea0148611` |

- Each tarball unpacks to `llama-b12977/`, holding `llama-cli`, `llama-server`, `llama-bench`, `llama-completion`,
  `llama-mtmd-cli` and the rest.
- Requirements read with `readelf`: GLIBC ≤ 2.38, GLIBCXX ≤ 3.4.32, `libssl.so.3`/`libcrypto.so.3`, `libgomp.so.1`,
  and `libvulkan.so.1` for the vulkan build. All are present in the image.
- The CPU code is eight runtime-selected variants (`libggml-cpu-armv8.0_1` … `armv9.2_2`), so it picks the Fold's
  dotprod/i8mm path itself.
- Under qemu with the guest's libraries:
  - `llama-cli --version` and `llama-server --version` → `version: 1.1.1-dev (build 12977, commit 1579b0254) / built with GNU 14.2.0 for Linux aarch64`;
  - the vulkan `llama-cli --version` gives the same.

**(b) Cross-build with zig 0.17.0. The approach TensorFold uses, and done here.** CMake 4.5.1 and Ninja 1.13 come
from PyPI through `uv`, since the box has no system cmake. The source is tag `v1.1.1`. Configure took 17 s and the
build 55 s.

```bash
git clone --depth 1 --branch v1.1.1 https://github.com/ggml-org/llama.cpp
uv venv venv && uv pip install --python venv/bin/python cmake ninja && export PATH=$PWD/venv/bin:$PATH
mkdir -p tc
printf '#!/bin/sh\nexec zig cc -target aarch64-linux-gnu.2.35 -mcpu=oryon_1 "$@"\n'  > tc/zcc
printf '#!/bin/sh\nexec zig c++ -target aarch64-linux-gnu.2.35 -mcpu=oryon_1 "$@"\n' > tc/zc++
printf '#!/bin/sh\nexec zig ar "$@"\n' > tc/zar; printf '#!/bin/sh\nexec zig ranlib "$@"\n' > tc/zranlib
chmod +x tc/z*
cat > tc/aarch64-zig.cmake <<EOF
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_C_COMPILER $PWD/tc/zcc)
set(CMAKE_CXX_COMPILER $PWD/tc/zc++)
set(CMAKE_AR $PWD/tc/zar)
set(CMAKE_RANLIB $PWD/tc/zranlib)
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
EOF
cmake -S llama.cpp -B build -G Ninja -DCMAKE_TOOLCHAIN_FILE=$PWD/tc/aarch64-zig.cmake \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_EXE_LINKER_FLAGS=-s -DBUILD_SHARED_LIBS=OFF \
  -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_BACKEND_DL=OFF -DLLAMA_OPENSSL=OFF \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON
cmake --build build -j 16 --target llama-cli llama-server llama-bench
```

Results:

| Binary | Size (stripped) | sha256 |
|---|---:|---|
| `llama-cli` | 15,572,072 | `188a0839a4f5c945931ddf32d5fa17a968813e5353dc88bc7bf4ba8c175e74a9` |
| `llama-server` | 15,457,512 | `6b30e32334d21e429e8ac694a4e0cc60b4652db4e6566e13883c359be059e4ea` |
| `llama-bench` | 9,030,848 | `db0deb0c2ccc8cc8589794d4577e47f2ddc8155791623cf5eb4ba359cf36890c` |

```
$ file llama-server
ELF 64-bit LSB executable, ARM aarch64, version 1 (SYSV), dynamically linked, interpreter /lib/ld-linux-aarch64.so.1, for GNU/Linux 2.0.0, stripped
$ readelf -h llama-server | grep -E 'Class|Machine'
  Class:                             ELF64
  Machine:                           AArch64
$ readelf -d llama-server | grep NEEDED      # libc++, ggml and llama are linked statically
 (NEEDED) Shared library: [libm.so.6]
 (NEEDED) Shared library: [libc.so.6]
$ readelf -V llama-server | grep -o 'GLIBC_[0-9.]*' | sort -uV | tail -1
GLIBC_2.34
$ qemu-aarch64-static -L <guest libs from the 0.0.36 image> ./llama-server --version
version: 1.1.1-dev (build 1, commit 1579b02)
built with Clang 22.1.8 for Linux aarch64
```

**The Qwen4 graph itself runs on aarch64.** The same toolchain built `test-llama-archs` (`-DLLAMA_BUILD_TESTS=ON`). It
generates a small random model of the named architecture and checks it against the CPU backend. It ran in 8.2 s
under qemu:

```
$ qemu-aarch64-static -L <guest libs> build/bin/test-llama-archs -a '^qwen4exp$'
|        qwen4exp|ARMv8 Processor rev 0 (v8l) (CPU)|   MoE|  OK (0.00e+00)|       OK|  OK (3.56e-15)|
Summary: all 1 test(s) passed
```

This proves the `qwen4exp` code path executes on the aarch64 CPU backend: hyper-connections, lightning indexer, PLE,
Gated DeltaNet and MoE. It does not prove the real 35B weights load; that needs the phone or a 12 GB+ download.

Notes:
- `-mcpu=oryon_1` (defines `__ARM_FEATURE_DOTPROD`, `MATMUL_INT8`, `FP16_VECTOR_ARITHMETIC`, `BF16_VECTOR_ARITHMETIC`)
  is the newest Oryon model zig 0.17 knows. If the binary ever raises `SIGILL` on another phone, use the official
  build, which picks its CPU variant at runtime.
- `zig objcopy --strip-all` answers `error: unimplemented`. Strip at link time with `-DCMAKE_EXE_LINKER_FLAGS=-s`;
  unstripped, the binaries are 188 MB.
- The brief's `qemu-aarch64 -L /usr/aarch64-linux-gnu` is not available here: the box has neither `qemu-aarch64`
  nor that sysroot. `qemu-aarch64-static` against the guest image's own libraries is the stricter test.
- No Vulkan cross-build: linking needs an aarch64 `libvulkan.so.1`, and the official `ubuntu-vulkan-arm64` build
  already covers that backend.

## 6. Reality check: token rate

Assumptions:
- Quant: UD-IQ2_XXS. 1.62 GiB dense, repacked into anonymous RAM by default. 8.67 GiB of routed experts, of which
  **0.271 GiB are read per token** (8 of 256 per layer).
- Page-cache budget: ~4.5 GiB for the process. About 2.4 GiB of it is left for experts, i.e. **~27 %** cached.
- Hit rate: BigMoeOnEdge's dedicated expert cache reached 56-65 % with 10-15 % of Qwen3.6's experts cached. The
  kernel's LRU is a worse cache, so assume **55-75 %**. That leaves **70-125 MiB per token from flash**.
- Flash: UFS 4.x read **~2.2 GiB/s** with 4 parallel O_DIRECT lanes (BigMoeOnEdge: 1051 MiB in 0.462 s).
  Synchronous page faults are slower; assume **0.7-1.5 GiB/s**.
- Compute: BigMoeOnEdge measured **0.12-0.19 s/token** of compute for a ~1.8 GB/token MoE with 4 threads. Qwen4
  IQ2_XXS moves ~2.0 GB/token and adds hyper-connection and indexer work, so assume **0.15-0.25 s/token**.

Decode:

| Case | Time per token | Rate |
|---|---:|---:|
| I/O bound if every expert byte came from flash | 0.271 GiB ÷ 1 GiB/s = 0.27 s | ≤ 3.7 tok/s |
| Steady state | 0.05-0.17 s I/O + 0.15-0.25 s compute = 0.20-0.42 s | 2.4-5 tok/s |
| Plain-mmap evidence (Qwen3-30B) | mean 2.00, median 2.76, single tokens up to 6.7 s | |

**Estimate: ~2-3 tok/s mean, median ~3, with multi-second single-token stalls. Under 1 tok/s if the desktop plus a
browser hold memory.** UD-IQ1_S lands about 10 % faster. UD-Q4_K_M (with `-nr`) is in the measured fault-storm regime:
~0.1-0.5 tok/s.

First-run experience (UD-IQ2_XXS):
1. **Download:** 23.40 GB, about 8-20 min at 20-50 MB/s. Needs ~24 GB free under the guest's home.
2. **Load:** the `WILLNEED` prefetch streams the 11.06 GiB model shard once (about 4-8 s at 1.5-3 GiB/s) and copies
   the ~1.4 GiB repackable dense set into RAM. Other apps' caches get evicted. The PLE shard is mapped, not read.
3. **First prompt:**
   - Each ubatch of ≥ ~100 tokens touches every routed expert: the chance an expert is unused by 100 tokens is
     (1-8/256)^100 ≈ 4 %.
   - So every prompt re-reads the ~6.3 GiB of experts not in cache, about **3-4 s of flash**, mostly sequential.
   - CPU prompt compute for IQ2-type experts has no repacked GEMM path; assume **20-50 tok/s**.
   - A 300-token first prompt (system, template and question) takes **~10-20 s to the first token**. A pasted
     2,000-token document takes **~1-2 min**.
4. **Generation:** ~2-3 tok/s after a slower warm-up over the first ~20-50 tokens, so a 200-token answer takes
   about 70-100 s. Thinking mode multiplies that; use `-rea off`.
5. **Later turns** only process new tokens: the KV cache and recurrent state are kept. Any turn of ≥ ~100 new
   tokens pays the expert sweep again (~3-4 s plus compute).
6. **Heat and battery:** 4-6 cores at full load. BigMoeOnEdge logged CPU temperatures rising from 39-48 °C to
   63-74 °C on comparable runs.

## 7. Install and run, in the guest

```bash
# 1. llama.cpp: official aarch64 build with Qwen4 support (b12977 = v1.1.1)
mkdir -p ~/.local/opt/llama-cpu && cd ~/.local/opt/llama-cpu
curl -fL -O https://github.com/ggml-org/llama.cpp/releases/download/b12977/llama-b12977-bin-ubuntu-arm64.tar.gz
echo "529eec8ca95e3efda5bfe0adc5d9b14ea034dfeb43d6916028f75e74aa071b8d  llama-b12977-bin-ubuntu-arm64.tar.gz" | sha256sum -c
tar -xzf llama-b12977-bin-ubuntu-arm64.tar.gz
L=~/.local/opt/llama-cpu/llama-b12977
$L/llama-cli --version            # 1.1.1-dev (build 12977, commit 1579b0254)

# 2. The model: two shards; the second is the 11.5 GB PLE table. Needs ~24 GB free.
df -h ~
mkdir -p ~/models/qwen4 && cd ~/models/qwen4
Q=UD-IQ2_XXS                       # first run: UD-IQ1_S (same commands, its own file names)
base=https://huggingface.co/unsloth/Qwen4-35B-A3B-GGUF/resolve/main/$Q
for i in 1 2; do curl -fL -C - -O "$base/Qwen4-35B-A3B-$Q-0000$i-of-00002.gguf"; done
ls -l    # expect 11876524128 and 11520258240 bytes for UD-IQ2_XXS
M=~/models/qwen4/Qwen4-35B-A3B-$Q-00001-of-00002.gguf   # shard 2 is found next to it

# 3. Chat in the terminal: CPU only, mmap (default), repack on (default), no thinking
$L/llama-cli -m $M -t 6 -c 4096 -rea off
#    Or serve the web UI and the OpenAI API to the phone's browser. proot shares Android's
#    network namespace, so Brave reaches http://127.0.0.1:8080
$L/llama-server -m $M -t 6 -c 4096 -rea off --host 127.0.0.1 --port 8080

# 4. Measure it on the device; this replaces the estimates in section 6
$L/llama-bench -m $M -t 4,6,8 -p 64,512 -n 32 -r 2

# 5. Optional GPU experiment: Turnip, untested. Separate directory; the tarball has the same top-level name.
mkdir -p ~/.local/opt/llama-vulkan && cd ~/.local/opt/llama-vulkan
curl -fL -O https://github.com/ggml-org/llama.cpp/releases/download/b12977/llama-b12977-bin-ubuntu-vulkan-arm64.tar.gz
echo "de471cf4f19b56cf41e08ea224ab821977a5d04073e493719e1b37fea0148611  llama-b12977-bin-ubuntu-vulkan-arm64.tar.gz" | sha256sum -c
tar -xzf llama-b12977-bin-ubuntu-vulkan-arm64.tar.gz
V=~/.local/opt/llama-vulkan/llama-b12977
export VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json
$V/llama-cli --list-devices       # must list the Adreno (TM) 840 through turnip
$V/llama-completion -m $M -p "The capital of France is" -n 32 --temp 0 -ngl 0                     > cpu.txt
$V/llama-completion -m $M -p "The capital of France is" -n 32 --temp 0 -ngl 99 --cpu-moe -ub 32  > gpu.txt
diff cpu.txt gpu.txt && $V/llama-bench -m $M -ngl 0,99 -ot 'exps=CPU' -p 64 -n 16   # only if identical
```

For a file whose experts are K-quants (UD-IQ3_XXS, UD-IQ4_XS, UD-Q4_K_M, any `ggml-org` file), add `-nr` to
`llama-cli`/`llama-server` (step 3) and `--repack 0` to `llama-bench` (step 4), or the load copies the experts into RAM
and Android kills it. To keep the PLE shard on other storage, move it
and pass `--ple /path/to/…-00002-of-00002.gguf`. The zig binaries from section 5(b) can stand in for step 1: copy them
to `~/.local/bin`, for example through `~/Phone` when the shared drive is on. They need only glibc.

## What this does not do

- **No app integration.**
  - Omdroid's AI mode (`/etc/phoshdroid/ai/omdroid-ai.sh`) still starts TensorFold's `vulkan_tf`.
  - The model catalogue (`models.json`), the app-side model selector and the download manager know nothing of
    llama.cpp or GGUF.
  - There is no size, checksum or licence flow for a 23-35 GB download.
- **No streaming chat in TensorFold.** TensorFold's chat page and proxy (`qwen-demo-server.py` on 8081 in front of
  `vulkan_tf` on 8080) are not adapted. `llama-server` brings its own web UI and OpenAI-compatible API instead. Do not
  run it on 8080 while AI mode is up.
- **No GPU by default, no vision, no MTP, no expert-streaming optimiser.** It is plain llama.cpp on the CPU.
  BigMoeOnEdge's bounded expert cache plus O_DIRECT plus overlap is the next lever (4-5 tok/s measured on the same
  model class), and it would be a separate port.
- **Memory pressure on a 12 GB phone.**
  - The model will push most of Android's page cache out.
  - Other apps reload, and the desktop can stutter during eviction stalls.
  - The low-memory killer can take the guest. Close other apps; prefer the headless session.
- **Nothing was measured on the phone.** Sizes, symbols and the qwen4exp graph were verified on the host. Every
  tok/s, RSS and latency figure above is an estimate until step 4 runs on the device.

## Provenance

- llama.cpp: PR #33626 (`gh pr view`/`gh pr diff`), `compare/74e7f44650...master` and `...v1.1.1`, release `b12977`
  assets and digests. Source read at tag `v1.1.1`: `src/models/qwen4exp.cpp`, `src/llama-mmap.cpp`,
  `src/llama-model-loader.cpp`, `common/arg.cpp`, `ggml/src/ggml-cpu/repack.cpp`, `ggml/src/ggml-vulkan/ggml-vulkan.cpp`.
- Hugging Face: `api/models/<repo>/tree/main?recursive=true` for `unsloth/`, `ggml-org/`, `orcarouter/` and `Qwen/`;
  `Qwen/Qwen4-35B-A3B` `config.json`. GGUF headers read with HTTP `Range` requests: 16 MiB per file across 9 files,
  no weights downloaded.
- BigMoeOnEdge: `raw.githubusercontent.com/Helldez/BigMoeOnEdge/main/docs/benchmarks.md` (repo pushed 2026-12-04 08:52 UTC).
- Issues: ggml-org/llama.cpp #30654, #30653, #30649, #28635, #29786, #27191, discussion #23736; the snapbench README.
- Omdroid: `docs/omarchy/tech-demo-qwen35.md`, `r19-report.md`, `ai-mode-notes.md`, `payload-findings.md`;
  `proot-post-rel036` `rootfs.bin` for the guest libraries.
