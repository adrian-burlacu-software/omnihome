# Flash Next on `vulkan_tf`: Qwen4-35B-A3B on a 12 GB phone — implementation plan

Branch `plan/vulkan-flashnext` in worktree `/home/phil/Development/pentatonic/TensorFold-vkplan`, cut from
`origin/main` = `3d0b1b504`. This is a plan: it changes no code and opens no PRs. It builds on
`docs/android-moe-path.md` (branch `research/android-moe`, head `dc70d948a`, worktree `TensorFold-xpu`). That
document's measurements are taken as given except where §0 corrects them. Source citations are `file:line` at
`3d0b1b504` unless another ref is named.

**Bottom line.** About **64.5 engineer-days to milestone four**, 45 of them to coherent text on the phone. With
20% contingency that is about 77 days. With three lanes in parallel, coherent text arrives in about 5-6 calendar
weeks and 2 tok/s in about 9. The phone checkpoint should be `mlx-community/Qwen4-35B-A3B-4bit-text`: it is
uniform 4-bit and keeps 1.24 GiB of dense weights resident. The oQ4e checkpoint does not fit with headroom at 4K
context (§3). The riskiest assumption is the flash read rate (§7 R1), and week one measures it (IO1).

## STATUS TABLE (plan sections)

| section | status | basis |
|---|---|---|
| 0 premises checked against `3d0b1b504` | DONE | 10 findings, 4 of them corrections or additions to the analysis |
| 1 work breakdown | DONE | 30 items in 3 lanes plus test items, with files, done criteria, gates and days |
| 2 milestones and gates | DONE | M0-M4 plus the MTP decision; named prompts with expected outputs |
| 3 memory budget | DONE | MiB per phase for both variants; what cannot fit is listed |
| 4 pager design | DONE | router on the device, slot map, miss path, sync cost, the 0.42 GiB floor |
| 5 Flash Next ops: needed / optional / skip | DONE | per-op verdicts with costs |
| 6 test strategy | DONE | tiny checkpoints with fp64 oracles, desktop Vulkan, qemu, owner checks, 11 Adreno-only failure modes |
| 7 risk register | DONE | 5 risks, each with an early signal and a fallback |
| 8 upstream shape | DONE | a 9-PR series; how the Adreno patch shrinks rather than grows |
| 9 first week | DONE | day by day |

## 0. Premises checked against `3d0b1b504`, and corrections to the analysis

| # | finding | evidence | consequence |
|---|---|---|---|
| P1 | **No TensorFold backend on `main` runs the 35B's geometry.** The `qwen4_moe → qwen4_exp` alias leads to the Flash Next family. Its CUDA path serves only top-10 with a 640-wide shared expert, or top-5 with 1280; the 35B is top-8 with 512. The Flash Next "factories retain their fixed checkpoint dimensions". | `zig/src/families/flashnext/cuda_widths.zig:20-24`; `docs/recipes/qwen4-dense.md:20` | Corrects analysis A2, which said Qwen4 "runs on the existing Flash Next family". The alias parses, but the kernels do not take the shape. So no in-repo engine has 35B tokens to compare against (§6). |
| P2 | **Upstream is adding the 35B now, in the `qwen4` family rather than `flashnext`.** aakaash9 opened #6286 (CUDA) and #6287 (Metal) on 2026-12-04 at 04:40 UTC. Both serve `aakaashj/Qwen4-35B-A3B-TFQ-Ultra` (BF16 backbone, TFQ5 experts, FP8 PLE tables). They add `tools/zig/qwen4_moe_reference.{py,zig}` and `families/qwen4/moe_{geometry,contract,quant}.zig`. | `gh pr view 6286/6287 --json files,body` | The reference behaviour for this port is the `qwen4` family plus those two PRs: its graph, MoE routing and reference script. Port semantics from there, and drive the tiny-MoE oracle (T1b) with that script. TFQ-Ultra is no phone candidate because of its BF16 backbone. |
| P3 | The shared layer graph is short. Per layer: optional PLE; an HC block for attention; GDN or indexed attention; writeback; an HC block for the MLP; a dense or routed FFN; writeback. After the last layer come a readout HC and the head. Inside an HC block: `hcNorm → down → hcActivate → up → hcMix`, plus an injection projection. | `zig/src/families/flashnext/forward_graph.zig:22-60` | The vulkan_tf stack mirrors this order one-to-one (Q7). |
| P4 | **Today's vulkan_tf would misread a `qwen4_moe` config.** Any `num_experts > 0` turns into a SwiGLU MoE on the Qwen3.5 hybrid arch. | `engines/vulkan_tf/src/config_json.zig:59`, `:132-136` | The first item refuses it by name (B1). |
| P5 | **vulkan_tf's MoE kernels have never run on an Adreno.** The Adreno patch touches `kernels_attn/math/pack`, `main.zig` and `model_init.zig`, but not `kernels_moe.zig`. The expert GEMVs use the 2-D wave32 shape `Builder.init(a, 32, 4, 1)` with `subgroupShuffleXor` reductions. On Adreno's quad-tiled 2-D workgroups, Omdroid measured that shape failing 9 of 15 kernel tests, with max_err up to 2.17e1. | `kernels_moe.zig:569`, `:697`, `:782`, `:162`; rebased patch hunk list; android-linux-desktop skill, `references/on-device-llm-serving.md` ("Subgroup ordering") | K1 converts them to 1-D before anything MoE runs on the phone. |
| P6 | A forward pass is one command buffer, and KGSL kills any submit longer than about 3-4 s. That is why Omdroid runs `VULKAN_TF_PREFILL_CHUNK=8`; the 9B's prefill is 7.8 tok/s as a result. | `model_forward.zig:20-21`, `:103-104`; same skill ("KGSL watchdog") | The pager needs a command-buffer cut at every MoE layer anyway. Those cuts are what make large prefill chunks legal (§4.5). |
| P7 | The PLE tensors sit under `language_model.model.layers.1.ple.*`, though the config says `ple_layer_ids: [2]`. Shards are spelled `ngram_embedding.shards.{i}`: 128 shards × 1,250,028 rows, each row 128 codes (`U32[16]`). | Checkpoint headers from the analysis (`~/.hermes/cache/scratch/omdroid-ime/android-moe/mlx_qwen4_headers.json`); FSR's catalog already reads `layers.1` (`zig/src/core/fsr/catalog.zig:67`) | Take the index convention from the reference rather than guessing. FSR's `spelling` argument is `shards.`. |
| P8 | The FSR core is portable apart from two files: `file.zig`, which refuses non-macOS (`:10`, `:19`), and `io_macos.zig`. `catalog.zig:19` and `:46` hard-code `language_model.model.layers.{d}.mlp.switch_mlp`. `commands.zig` is shaped on Metal command buffers. | Sources read in full | Confirms analysis A1. F1 adds a portable root and a tensor-name prefix. |
| P9 | KV costs 2 bytes per element (`model_init.zig:115`), the default context is 8192 (`:59`), and the MoE id/weight buffers are device scratch (`:187-189`). The engine already submits on a timeline semaphore (`gpu_commands.zig:45-86`, `gpu_context_commands.zig:47-49`). | | KV is 20 KiB per token over the 10 attention layers, as the analysis said. The pager's cuts reuse the timeline. |
| P10 | `zig build test` in vulkan_tf never creates a device (`engines/vulkan_tf/build.zig:54`). Device numerics are checked by `bench`'s max_err microbenchmarks. | README "Microbenchmarks" | The test strategy needs a device `selftest` command (K1). |

Open upstream PRs that touch the same files, to diff against before each item starts (§8): #6286, #6287 and #6290
(qwen4 family); #5879 (Flash Next Metal SSD experts, which may move the FSR core); #6114 and #6115
(`config_json.zig` refusals); #5985 and #5836 (vulkan_tf KV growth and memory reporting in `model_init.zig`).

## 1. Work breakdown

There are three lanes, and they can run at the same time:

- **F**: the pager. Generic code that belongs upstream.
- **Q**: the `qwen4_exp` family in vulkan_tf. Generic.
- **A**: the Adreno side — the device, the patch and Omdroid.

`T` items are shared test infrastructure. "Days" are engineer-days for someone fluent in Zig and Vulkan, and do
not include the owner's time on the phone. New kernels are written in Zig against `spv.Builder` (`src/spv.zig`)
with 1-D workgroups from day one (§8). Each kernel mirrors the CUDA/Metal body line by line, including the BF16
rounding seams in the shared C headers `zig/kernels/metal/core/{hc_activation.h,weight_only.h}`.

| id | item | files | done means | gate | days | needs |
|---|---|---|---|---|---:|---|
| B1 | Refuse `qwen4_moe`/`qwen4_exp` by name until supported | `engines/vulkan_tf/src/config_json.zig`, `config_test.zig` | The real Qwen4 configs are refused with a named error instead of being misparsed (P4) | Host test; `zig build test` green | 0.5 | — |
| B2 | Carry the rebased Adreno patch on its own branch | Omdroid `docs/omarchy/patches/tensorfold-vulkan-tf-adreno.patch`; rebased copy `TensorFold-xpu:docs/android-moe/tensorfold-vulkan-tf-adreno-main.patch` (`7eb8b48aa`) | A script runs `git apply --check` against every plan-branch tip and cross-builds for aarch64 | Check passes; ELF builds | 0.5 | — |
| IO1 | **Phone flash probe** | new `engines/vulkan_tf/tools/fsr_probe.zig` (standalone; no Vulkan in v1) | GB/s and IOPS for three access patterns: an expert miss (3 × 512 KiB + 6 × 32 KiB at random expert offsets), a layer read (4 MiB sequential), and PLE rows (64/4/4 B at random rows). Each at 1/4/8/16 threads, buffered with `POSIX_FADV_DONTNEED` and with `O_DIRECT`. Also records `io_uring_setup`'s errno. Run inside the guest against a checkpoint shard in app-private storage. | Table in the appendix from an owner run | 1.5 | B2 |
| K1 | **1-D MoE kernels and an on-device `selftest`** | `kernels_moe.zig` (`buildMoeGemvQ4/Qk4/Bf16`, `:568-876`), new `selftest.zig`, `main.zig` subcommand | MoE GEMV, route, activation and combine kernels use 1-D workgroups with each row in its own aligned 32-lane segment. `vulkan_tf selftest moe` compares random MoE layers to a CPU reference and prints one PASS/FAIL line per kernel. | Max relative error ≤ 1e-3 on the 3090 and on the Fold (owner); host invariant that every MoE builder is 1-D | 2 | B2 |
| F1 | FSR portable root and catalog prefix | new `zig/src/core/fsr/portable.zig`; `catalog.zig` | A module root exports cache, arena, catalog, plan, reader, rows, trace and commands with no `sys` import. `catalog.experts`/`ple` take the tensor prefix; the old signatures stay as wrappers. | `zig build test-fsr-host` green; the Metal gate sources are untouched | 1 | — |
| F2 | Linux reader | new `zig/src/core/fsr/file_linux.zig` and its test | `fileSize/readAt/readMany`: a fixed `pread` thread pool, at most 4 MiB per request, `POSIX_FADV_DONTNEED` after each read, `O_DIRECT` when offset, length and destination are block-aligned, and the same `CheckpointChanged` checks as `reader.zig` | Host tests for short reads, truncation, EINTR and size changes, on x86_64 and under `qemu-aarch64` | 2 | F1 |
| F3 | Wire `fsr` into vulkan_tf | `engines/vulkan_tf/build.zig` | A `fsr` module built from `../../zig/src/core/fsr/portable.zig`. If Zig refuses a path outside the build root, vendor a copy with a byte-equality test. | aarch64 and host builds | 0.5 | F1 |
| F4 | Selective load and `inspect` | `weights_load.zig`; `weights_arena.zig` (no `tryImportShards` when pooled: it maps whole shards); `weights_moe.zig` (pooled branch of layout A, `:315-329`); `safetensors.zig` (absolute data offsets); `main.zig` (`inspect`, `--ssd-experts GIB`, `--ple-on-ssd`, the native engine's names) | Every tensor is classed resident, pooled, rows or skipped; pooled tensors are never uploaded. `inspect` prints the §3 table from headers alone, with no device. | Host test on a synthetic checkpoint; also runs under qemu | 2.5 | F3 |
| F5 | Slabs, map and remap | new `fsr_vk.zig`; new `kernels_fsr.zig` (`moe_slot_remap`); `model_init.zig` (through a new helper, §8); `gpu_memory.zig` (flush ranges on non-coherent memory types) | Nine slabs of `slots × stride` in device-local host-visible memory on UMA, or staged copies on a discrete GPU. The i32 map is borrowed by `Cache.initMap`. The remap kernel turns router ids into slot ids. | FSR's fixture geometry (2 layers, 32 experts, 4 slots, d 64, inner 32; `families/flashnext/fsr_fixture_source.zig`): pooled equals resident over 5 repeats, and a wrong-map control differs | 2.5 | F2, F4, K1 |
| F6 | Per-layer cuts and the pager loop | `gpu_commands.zig`, `gpu_context_commands.zig` (a timeline value per command buffer instead of queue-wide waits); `model_moe.zig` (split into route and experts, `:63-166`); `model_forward.zig`; new `model_pager.zig`; `--fsr-route-trace` through `fsr.trace` | Each MoE layer ends a segment. The host reads ids, calls `Arena.demand`, flushes, and records the next segment. Prefill takes the union per layer. A forecast hook exists but is off. | Host tests of the cut state machine against a fake GPU; F5's fixture runs with cuts | 4 | F5 |
| F7 | Qwen3.6-35B-A3B pooled on the desktop | none new | The family the engine already serves runs pooled at 0.42, 1.0, 1.5 and 4.0 GiB. Same expert geometry as Qwen4: 256 × 512 × 2048, top-8, 1.6875 MiB slots. | Token arrays identical to resident (the 3090 holds all 18.2 GiB) for 3 prompts × 128 greedy tokens at prefill chunk 256. Route traces fed to `tools/fsr_profile.py` predict hit rates per pool. | 1.5 | F6; a ~19 GB desktop download if absent (owner's call) |
| T1 | Tiny checkpoints with fp64 oracles | new `engines/vulkan_tf/src/qwen4_fixture.zig` (port of the writer in `families/qwen4/device_fixture.zig`); oracle JSON | (a) The existing tiny dense Qwen4 (`families/qwen4/fixtures/tiny-dense.json` plus `tiny-binary64.json`, "binary64 with explicit BF16 nodes") loads in vulkan_tf. (b) A tiny `qwen4_exp` with the same backbone, 16 experts top-4 in `switch_mlp` layout at 4-bit g64; its oracle comes from #6286's `qwen4_moe_reference.py` once merged, else from a numpy port of the same graph. | Generator is deterministic; oracle files checked in | 3 | Q1 |
| T2 | qemu smoke and SPIR-V invariants | `host_tests.zig`, a runner script | Host tests and `inspect` run under `qemu-aarch64 -L <guest tree>`. Every new builder has a validate check and a 1-D shape invariant. | Green | 1 | F4 |
| Q1 | Config | new `config_qwen4.zig`; `config.zig` (`Arch.qwen4_exp`); `config_json.zig` dispatch | Port of the parse in `families/qwen4/config.zig` (with #6286/#6287's MoE admission), cross-checked against `flashnext/config.zig:213-272`. Covers GDN, attention, partial rotary with mrope sections, HC, indexer, PLE, MoE, and MTP (parsed, refused when drafting is asked for). Vision is refused. | Both real configs parse; malformed ones are refused by field name | 1.5 | B1 |
| Q2 | Weights | new `weights_qwen4.zig`; `weights.zig` re-exports | Loads, by name: HC (`{attn,mlp}_hyper_connection.{hc_norm,input_mix_weight_down,input_mix_weight_up,block_inject_weight}` and the model-level `hyper_connection_mixer`); GDN (same names as Qwen3.5); gated attention with `q_norm/k_norm`; the indexer; MoE router, shared expert and pooled `switch_mlp`; the small PLE tensors and I64 hash constants; embedding; `lm_head`. Uniform 4-bit g64 goes through the existing global width (`config_json.zig:386-392`). | Gate (a) of §2, first on T1, then on the real checkpoint | 3 | Q1, F4 |
| Q3 | HC kernels | new `kernels_qwen4_hc.zig`; projections reuse `buildGemvQ4/Q8` (`kernels_math.zig:257`, `:372`) | `hc_norm`, `hc_activate` (SiLU of x/streams), `hc_mix`, `hc_injection` (2·sigmoid of x/streams), `hc_writeback` (h_s += g_s·branch) and the attention output gate, with the rounding of `hc_activation.h` | Per-kernel parity against fp64 host references (port of `families/qwen4` HC references) on the 3090, then on the Fold | 4 | K1, T1 |
| Q4 | PLE | new `ple_host.zig`: n-gram ids from token history, a port of the `hybrid_ngram` module that `families/qwen4/reader_fixture.zig` uses. `fsr.rows.Table` gather. New `kernels_qwen4_ple.zig`: row dequant, then `ple_gate` and `ple_conv` per `zig/kernels/cuda/qwen4_ple.cu`. Conv state goes into the prefix-cache snapshot. | Rows come from flash and are never resident. Conv state is carried and snapshotted alongside GDN state. | Ids equal the fixture's hash vectors; kernels match fp64; the counters show 48 reads per decoded token | 5 | Q2, F2 |
| Q5 | Attention | reuse `kernels_attn.zig` and `model_stack.zig`'s Qwen3.5 gated attention (`:113-240`), `kernels_rope.zig` | 16 q / 2 kv heads, head dim 256, sigmoid output gate, partial rotary over 64 dims at θ = 1e7. For text, interleaved mrope reduces to 1-D rope; confirm it. Dense attention up to 2,048 keys; longer requests are refused until Q8. | Parity at 1, 64 and 2,048 keys | 2 | Q2 |
| Q6 | GDN | reuse `kernels_gdn.zig` | Qwen4's GDN tensors (`in_proj_qkv` 8192, `in_proj_z` 4096, `in_proj_a/b` 32, conv 8192×4, `A_log`, `dt_bias`, norm 128) run on the Qwen3.5 kernels unchanged | Cases from `families/qwen4/gdn_reference.zig` pass through vulkan_tf | 1 | Q2 |
| Q7 | The layer stack | new `model_qwen4.zig` (shaped like `model_ergo.zig`); `model_forward.zig` (a `.qwen4_exp` branch beside `:71`); a `model_init.zig` helper for the 4-stream buffers | `forward_graph.zig`'s order; MoE through F6's cut; readout mixer and head | T1a logits within the binary64 envelope; T1b tokens equal its oracle; then §2 gates (b)-(c) | 4 | Q3-Q6, F6 |
| P1 | Phone bring-up | Omdroid `rootfs/overlay/etc/phoshdroid/ai/omdroid-ai.sh` (env); a test script | Find the largest prefill chunk whose longest per-layer submit stays under 1 s (a 3× margin on the watchdog). Run gates (a)-(c) on the Fold. | §2 | 2 | Q7, K1, IO1 |
| M2a | Phone measurement | none | Pools of 1.0 and 1.5 GiB: hit rate, tok/s, TTFT, 10 minutes of sustained decode with temperature | §2 (d) | 1 | P1 |
| Q8 | QSA indexer | new `kernels_qwen4_qsa.zig` (pool, scores, select, gathered attention); `model_qwen4.zig` | Contexts over 2,048 tokens use the exact sparse selection (ties go to the earlier block, `qsa_select_contract.zig:114`) | Selected key sets and outputs match fp64 at 4K and 16K | 5 | Q7 |
| O1 | Forecast and overlap | `model_pager.zig`: the next layer's router on the current state feeding `Arena.forecast`; experts that hit are dispatched first | Predictions are read into cold slots while the GPU runs | Hit rate and tok/s rise; token arrays unchanged | 3 | M2a |
| O2 | Expert-major repack (only if IO1 justifies it) | `convert.zig` (`--expert-major`); F4 catalog | One contiguous 1.6875 MiB read per miss instead of nine | IO1 shows 1.7 MiB reads at ≥ 1.5× the nine-piece rate; token arrays unchanged | 3 | IO1, F7 |
| O3 | Embedding by rows | `weights_qwen4.zig`; a `rows`-style gather | Frees 272 MiB (4bit-text) or 515 MiB (oQ4e) | §3 | 1.5 | Q7 |
| T3 | Layer-streamed reference for the real checkpoint (recommended) | a Python tool on the desktop | Streams one dequantised layer at a time and teacher-forces the prompt plus vulkan_tf's output. Prints the top-5 tokens per position. | Top-1 agreement ≥ 98% over 128 positions | 4 | a desktop copy of the checkpoint |
| Om1 | Omdroid integration | Omdroid `ai/bin/` (binary and provenance README), `models.json`, RAM gate, `omdroid-ai.sh` | The app downloads, gates and launches the model | Owner install | 2 | M2a |
| *Q9* | *Mixed widths for oQ4e (optional)* | `weights_qwen4.zig` per-module table (as in `flashnext/widths.zig`); 8-bit g128 and 6-bit GEMVs | oQ4e loads | Kernel parity; coherent text | *3.5* | Q7 |
| *MTP* | *Drafting (not recommended)* | *`model_qwen4.zig`, the pager's union logic* | | §2 (e) | *6* | M2a |

**Sums.** To M1 (coherent text on the phone): B1-B2, IO1, K1, F1-F7, T1-T2, Q1-Q7 and P1 come to **45 days**.
M2 adds M2a and Om1 (+3 = 48). M3 adds Q8 (+5 = 53). M4 adds O1-O3 (+7.5 = 60.5). The recommended T3 adds 4
more, for **64.5**. With 20% contingency that is **about 77 days**. Optional: Q9 (3.5 days), MTP (6 days).

**Parallel lanes and the critical path.** The F chain (F1→F7) is 14 days. The Q chain is Q1 → Q2 → (Q3 ∥ Q4 ∥
Q5 ∥ Q6) → Q7 → P1: 16.5 days with two people splitting the middle stage (Q4+Q6 and Q3+Q5, 6 days each), 22.5 with one. Lane A plus the tests (B1,
B2, IO1, K1, T1, T2) is 8.5 days. With three workers, the critical path to M1 runs through the Q chain: about
16.5-22.5 days plus phone debugging, roughly 5-6 weeks. One engineer alone needs about 10 weeks to M1. M4 comes
about 3 weeks after M1.

## 2. Milestones and gates

All gates use `mlx-community/Qwen4-35B-A3B-4bit-text` at revision `a273992c21` (the one the analysis read), wherever
the owner's copy lands. Sampling is greedy at temperature 0 with no chat template unless stated. Every gate
records the binary's sha256, the TensorFold commit and the Adreno patch hash.

- **M0, gate (a): it parses, and loads non-expert weights only.**
  - `vulkan_tf inspect <ckpt>` runs on the host and under qemu. It classifies every tensor in the index:
    resident, pooled (40 × 9 `switch_mlp`), rows (128 × 3 PLE shards) or skipped (vision, `mtp.*`). The number
    of unclassified tensors is **0**.
  - On the 3090 and on the Fold: `vulkan_tf info <ckpt> --ssd-experts 0.42 --ple-on-ssd`.
  - Pass: the weight arena totals **1,546 MiB ± 2%** (1,274 dense + 272 embedding), plus the pool and scratch.
  - Pass: the reader's counters show **0 bytes** read from any `switch_mlp` or PLE-shard span before the first
    request.
  - Pass: VmRSS plus GPU allocations stay under 2.4 GiB (§3, M0 column).
  - The same gate runs in host tests on T1b.
- **M1, gate (b): one token with experts read on demand.**
  - Prompt `The capital of France is`. The first generated token must decode to ` Paris`.
  - The pager logs, per layer: union size, misses, bytes read, publishes equal to misses, and no
    `StaleRead`/`ExpertNotReady`.
  - Pool invariance on the 3090: the first token's logits are **bitwise identical** at `--ssd-experts 0.42` and
    `--ssd-experts 4.0`.
  - If T3 exists, its top-1 for that position is ` Paris`.
- **M1, gate (c): coherent text over 64+ tokens. This is the brief's "milestone one".**
  - **`count50`.** Prompt `Counting from 1 to 50: 1, 2, 3, 4, 5,`. Pass when the first 64 generated tokens
    decode to a prefix of ` 6, 7, 8, 9, 10, 11, 12, …, 48, 49, 50`, written out in full with no gaps. Qwen's
    tokenizer splits digits, so the full run is 120-160 tokens.
  - **`planets`.** Prompt `Q: List the eight planets of the Solar System in order from the Sun.\nA:`. Pass when
    the first 48 tokens contain `Mercury, Venus, Earth, Mars, Jupiter, Saturn, Uranus` and `Neptune`, in that
    order.
  - **`fib`.** Prompt `def fibonacci(n):\n    """Return the n-th Fibonacci number (fibonacci(0) == 0)."""\n`.
    Pass when the 96 greedy tokens parse with `ast.parse` and return correct values for n = 0..20, checked on the
    host from the saved text.
  - **Invariance.** Token arrays for all three prompts are identical at pools of 0.42, 1.0 and 1.5 GiB on the
    same device.
  - **Desktop vs phone.** The first 32 tokens are identical. Later tokens may diverge, because the two GPUs
    reduce in different orders.
  - **With T3.** Teacher-forced top-1 agreement is ≥ 98% over 128 positions.
- **M2, gate (d): a 1.0-1.5 GiB pool on the phone, with measured hit rate and tok/s.**
  - Setup: the Fold, `--ssd-experts 1.0` and then `1.5`, context 2048, prefill chunk from P1. Workload: the
    three gate-(c) prompts with 256 generated tokens each, then 10 minutes of sustained decode.
  - Record:
    - demand hit rate (`Cache.hits / demand_keys`) and bytes read per token
    - median and p10 decode tok/s
    - TTFT for a 512-token prompt
    - peak VmRSS and GPU MiB
    - SoC temperature and the throttle point
  - Pass:
    - the run completes with no lmkd kill and no `VK_ERROR_DEVICE_LOST`
    - the hit rate is within ±10 points of `tools/fsr_profile.py`'s CLOCK simulation of desktop traces for the
      same prompts
    - sustained decode is **≥ 1.0 tok/s** at 1.5 GiB
  - The 2-4 tok/s target is reported against the measurement; M4 owns it.
- **M3: 4K and 16K contexts, the indexer (Q8).**
  - Q8 parity holds at 4K and 16K.
  - A 12K-token document with one planted fact (`The access code for the blue door is 4719.`) answers
    `What is the access code for the blue door?` with `4719`.
  - Memory at 16K stays within §3.
- **M4: 2-4 tok/s, the brief's "milestone four".**
  - Median decode ≥ **2.0 tok/s** over 256 tokens at a 1.5 GiB pool and 2K context, sustained through minute 10.
  - 4 tok/s is the stretch goal. §4.8 shows it needs ≥ 1.8 GB/s effective flash or the expert-major repack
    (O2).
- **Gate (e): MTP. Recommendation: do not build it in v1.**
  - The phone is flash-bound. At a 35% hit rate a serial token misses about 208 experts (≈ 368 MB). A one-draft
    round routes 2 rows and misses about 410 experts (≈ 725 MB) for ~1.7 accepted tokens. That is ≈ 490 ms per
    token against ≈ 460 ms serial at 1 GB/s, so drafting is *slower*. CUDA's "a round reads about twice the
    bytes of one serial step", as the analysis quotes it in A4, says the same.
  - Decision gate: build MTP only if M2a shows flash time below 40% of token time, for example after O2.

## 3. Memory budget (MiB, 12 GB Fold)

The ceiling is **4,342 MiB**: the largest measured survivor, the 9B at a 5.24 GiB (5,366 MiB) peak RSS, minus the
**1,024 MiB of headroom** this plan insists on. KGSL memory is not reclaimable, and lmkd judges the whole app. The
pager's reads must leave no page cache behind (F2: `POSIX_FADV_DONTNEED` or `O_DIRECT`), so page cache is not
budgeted; IO1 verifies this.

Per-item basis:

| item | basis |
|---|---|
| dense resident | 4bit-text 1.244 GiB; oQ4e 2.191 GiB (analysis A4) |
| embedding | 0.266 / 0.503 GiB, resident unless O3 |
| pool slabs | 1,769,472 B per slot: 0.42 GiB = 256 slots (432 MiB, the floor); 1.0 = 606 (1,023); 1.5 = 910 (1,536) |
| pool metadata | `plan.pool` metadata (~305 B × 10,240 keys ≈ 3 MiB), the 40 KiB GPU map, PLE row staging (< 1 MiB at R 256). The worker's 16 MiB stack is virtual. |
| KV | 20 KiB/token (2 B × 2 KV heads × 256 × K and V × 10 layers) |
| indexer keys | ≤ 2.5 KiB/token, only once Q8 is in |
| recurrent state | GDN 30 × 32 × 128 × 128 × 4 B = 60 MiB; conv 2.8 MiB; PLE conv 48 KiB |
| activations | decode ~32 MiB (vocab-wide fp32 logits 0.95 MiB, 4 HC streams, MoE buffers); prefill ~0.35 MiB/row, so R 256 → 128 MiB and R 512 → 256 MiB |
| arena slack | 64 MiB slabs with 1/16 headroom (`weights_arena.zig`) |
| process overhead | Derived from the 9B's measurements: 5,366 MiB peak RSS − 5,194 MiB on the GPU = **172 MiB** of non-GPU RSS: binary, the 248K-token tokenizer, loader and driver, and **~64 MiB of SPIR-V modules and compiled pipelines** (estimate). Rounded up to 200. |

**4bit-text (recommended):**

| component | M0 load, ctx 512, pool 0.42 | M1 ctx 2K, pool 1.0, R 256 | M2 4K / 1.0 | M2 4K / 1.5 | M3 16K / 1.0 | M3 16K / 1.5 |
|---|---:|---:|---:|---:|---:|---:|
| dense resident | 1,274 | 1,274 | 1,274 | 1,274 | 1,274 | 1,274 |
| embedding | 272 | 272 | 272 | 272 | 272 | 272 |
| pool slabs | 432 | 1,023 | 1,023 | 1,536 | 1,023 | 1,536 |
| pool metadata, map, PLE staging | 5 | 5 | 5 | 5 | 5 | 5 |
| KV cache | 10 | 40 | 80 | 80 | 320 | 320 |
| indexer keys | 0 | 0 | 10 | 10 | 40 | 40 |
| GDN + conv + PLE state | 63 | 63 | 63 | 63 | 63 | 63 |
| activations | 32 | 128 | 128 | 128 | 128 | 128 |
| arena slack | 64 | 64 | 64 | 64 | 64 | 64 |
| process overhead, incl. ~64 SPIR-V and pipelines | 200 | 200 | 200 | 200 | 200 | 200 |
| **total** | **2,352** | **3,069** | **3,119** | **3,632** | **3,389** | **3,902** |
| margin to the 4,342 ceiling | 1,990 | 1,273 | 1,223 | 710 | 953 | 440 |

**oQ4e (35.22 GB, MTP).** Dense 2,244 plus embedding 515 is +1,213 MiB on every column:

| | M1 2K / 1.0 | 4K / 1.0 | 4K / 1.5 | 16K / 1.0 | 16K / 1.5 |
|---|---:|---:|---:|---:|---:|
| as loaded | 4,282 (60 under: **no real margin**) | 4,332 (**does not fit**: 10 MiB of margin) | 4,845 (**no**) | 4,602 (**no**) | 5,115 (**no**) |
| with O3 (embedding by rows, −513) | 3,769 | 3,819 | 4,332 (**marginal**) | 4,089 | 4,602 (**no**) |

Said plainly, these cannot fit:

- **All experts resident**, in either variant: 17,280 MiB.
- **The PLE table resident**: 10,987 MiB (4bit-text) or 12,207 MiB (oQ4e).
- **oQ4e with a 1.5 GiB pool at 16K**, even with O3.
- **The vision tower** (852 MiB bf16) beside a 1.5 GiB pool at 16K: 4,754 MiB.
- **A 2,048-row prefill chunk** (~700 MiB of activations) beside a 1.5 GiB pool at 16K: 4,474 MiB. Use R ≤ 512
  there (+128 MiB fits).

MTP on oQ4e would add 54 MiB resident, and its verify rows widen every union.

## 4. The pager in this engine

### 4.1 Who picks the experts

The device does. `moe_router_topk` already writes ids and weights on the GPU (`model_moe.zig:84-95`), and the
router stays authoritative: the host never re-ranks. The host reads the ids after a cut and decides residency.

On UMA, `moe_ids_buf` moves from device scratch (`model_init.zig:188`) to device-local, host-visible memory
(`gpu_memory.zig:181-185` already prefers this on UMA). Reading the ids is then a load from mapped memory with no
copy. Host-cached, non-coherent memory types get `vkInvalidateMappedMemoryRanges` first. A discrete desktop GPU
does a 32 × R-byte download instead.

The same segment can run the *next* layer's router on the current state into a forecast buffer, which is FSR's
decode prefetch (`docs/recipes/fluid-subgraph-residency.md`). The forecast never changes routes or output (O1).

### 4.2 The slot table

There are nine slabs, one for each of gate/up/down × weight/scales/biases. Each is `slots × stride_c` bytes, with
strides of 512 KiB, 32 KiB and 32 KiB per projection at 4-bit g64 for 2048 × 512. That makes a slot 1.6875 MiB,
and `fsr.plan.pool` turns a budget into a slot count (`zig/src/core/fsr/plan.zig:26-49`).

The slot table is FSR's persistent map: an i32 array over (layer × 256 [+256 MTP]) entries holding a slot index or
−1. It lives in a 40 KiB host-visible coherent buffer and is borrowed by `Cache.initMap`
(`zig/src/core/fsr/cache.zig:38-54`). CLOCK, demand leases, generations and tickets stay host-side in `Cache`, so a
stale or partial read can never be published (`cache.zig:155-170`).

Metal FSR reads the map inside its expert kernels. vulkan_tf instead gets one tiny `moe_slot_remap` dispatch: R×8
router ids plus a layer base become slot ids in `moe_slot_ids_buf`. The existing `buildMoeGemvQ4` variants then
index the slabs unchanged, with `n_experts = slots`. This keeps every GEMV builder, and the Adreno patch, out of
the pager's diff.

### 4.3 Filling a miss without stalling the whole graph

Segment *L* runs: remap and experts of *L−1*, combine, HC writeback, HC(attn) *L*, GDN or attention *L*,
writeback, HC(mlp) *L*, router *L*, then forecast router *L+1*. It then signals timeline value *v<sub>L</sub>*.

The host then:

1. waits for *v<sub>L</sub>*
2. reads `ids_L` and `forecast_{L+1}`
3. calls `Arena.demand(union(ids_L))`. If the forecast worker is in the middle of reading an expert this union
   needs, demand waits only for that one (`zig/src/core/fsr/arena.zig:184-211`).
4. reads the misses with up to 8-16 parallel `pread`s straight into slabs (each expert is nine runs of at most
   4 MiB, `reader.zig:5-6`, coalesced when ids are adjacent)
5. flushes non-coherent ranges and publishes
6. records and submits segment *L+1*
7. calls `Arena.forecast(forecast_{L+1})` on the worker. The worker reads into cold, unleased slots only, while
   the GPU runs.

The GPU waits only for demand misses the forecast did not cover. Everything else in the layer — attention or GDN,
HC, the shared expert and the experts that hit — runs inside segments with no host involvement. A refinement in
O1 dispatches the expert GEMVs for hits before the misses land. It overlaps little in decode, where expert compute
is about 0.5 ms per layer, but more in prefill.

Slot reuse is safe because a demand lease is only released after the segment that used it has signalled. FSR's
rule is that the owner drains consumers before demand (`arena.zig:1`).

### 4.4 The per-layer sync: what it costs, and whether Vulkan can beat CUDA

The sync count stays at **40 per token**, the same as the CUDA pool pays. Residency depends on data, so the real
router must finish before its experts run. What Vulkan on this phone does better is the cost of each sync:

- The ids are already in mapped UMA memory, with no D2H copy.
- The wait is a timeline-semaphore wake (`gpu_context_commands.zig:47-49`), not a queue drain.
- Recording the next segment overlaps the wait.

Expected cost is about 0.1-0.3 ms per cut for submit plus wake, plus a GPU bubble of similar size. That is **4-20
ms per token, 1-5% of a 450 ms token**. P1 measures it with a pool that holds every expert, so there are cuts but
no misses, against a build with no cuts.

Rejected alternatives:

| alternative | why rejected |
|---|---|
| One submit per token with host-set `VkEvent`s (`vkCmdWaitEvents`) | Holds a single KGSL submission open for the whole token, so one slow read trips the ~3-4 s watchdog (P6). Turnip waits by polling memory on the GPU. Possible later only as a guarded decode experiment. |
| Zero-weighting missing experts, or treating the next layer's router as authoritative | Both change the output. |

Pre-recorded segments with timeline wait-before-signal would also save the `vkQueueSubmit` calls. That gain is
small, so it is unscheduled.

### 4.5 Prefill and the 0.42 GiB floor

A chunk of R rows routes to 256 × (1 − (1 − 8/256)<sup>R</sup>) experts per layer: 57 at R 8, 222 at R 64, and
all 256 from R 128. So any useful chunk needs a whole layer's 256 slots (432 MiB) at once. This is a hard floor:
`plan.pool` refuses below it with `ExpertPoolTooSmall`. A 1.0 GiB pool holds about 2.4 layer unions and a 1.5 GiB
pool about 3.6, so nothing survives from one chunk to the next, and **every chunk re-reads all 16.9 GiB of
experts**.

That fixes the schedule:

1. **Layer-major prefill.** For a large chunk, read each layer's nine stacked tensors whole. Each is contiguous
   on disk, so this is 4 MiB sequential reads at near-sequential flash speed rather than the random-miss rate.
2. **Double buffering.** A pool of at least 2 × 432 MiB (true at 1.0 GiB) reads layer *L+1* while layer *L*
   computes.
3. **The chunk size R is set by three limits.**
   - The longest per-layer submit must stay under about 1 s, a 3× margin on KGSL (P1 measures it).
   - Activations must fit §3.
   - Each 16.9 GiB pass should cover as many tokens as possible.

At R 256 and 2.5-3 GB/s sequential, flash costs about 6-7 s per chunk, roughly 22-27 ms per token, likely hidden
behind the chunk's compute. **Expected prefill: 20-40 tok/s, so TTFT ≈ 15-25 s for 512 tokens and ≈ 1-1.5 min for
2K.** Today's chunk of 8 would cost ~3.9 GiB per 8 tokens, slower than decode. The Omdroid default for this model
must change to R ≈ 256.

A side benefit: the per-layer cuts (F6) also let the dense 9B Omdroid ships today drop chunk 8 and its 7.8 tok/s
prefill.

After prefill the pool holds only the last two or three layers' unions, so the first decode tokens start cold.

### 4.6 PLE rows

Before the first segment of each token, the host computes the n-gram ids: 16 heads, 2 orders × 8 heads, from the
last two token ids and the hash constants. `fsr.rows.Table.gather` (`zig/src/core/fsr/rows.zig:57-125`) then reads
16 rows × 3 parts. That is 48 reads of 64/4/4 B per token (g64; oQ4e is g32), deduplicated and coalesced, about
1-3 ms with parallel reads. A prefill chunk gathers 16R rows once. The gather happens before the token's first
submit, so it adds no extra cut.

### 4.7 Android I/O policy (F2, confirmed by IO1)

| policy | reason |
|---|---|
| `pread` thread pool, no io_uring | io_uring is expected to be refused for untrusted app domains; IO1 records the errno. |
| Buffered reads with `POSIX_FADV_DONTNEED` by default | `O_DIRECT` straight into a KGSL-mapped slab may fail with EFAULT, because it needs `get_user_pages` on a GPU mapping. IO1 tests it. |
| Checkpoint in the guest's app-private storage | Not FUSE-backed `/sdcard`. |
| Confirm proot runs with seccomp acceleration | Without it, every `pread` is traced. |

### 4.8 Decode time model (4bit-text)

GPU time per token is about 95 ms: 1.34 GB of dense reads plus 0.57 GB of pooled experts at ~20 GB/s. Flash time
is 320 expert loads × (1 − h) × 1.77 MB divided by the flash rate.

| flash rate → | 0.7 GB/s | 1.0 GB/s | 1.8 GB/s |
|---|---|---|---|
| h 30% (1.0 GiB pool) | 1.5 tok/s | 2.0 | 3.1 |
| h 40% (1.5 GiB pool) | 1.7 | 2.3 | 3.5 |
| with O1, ideal overlap (max(I/O, GPU)) | 1.8 | 2.5 | 4.0 |
| with O2 (one read per miss), if IO1 shows ~2.5 GB/s for 1.7 MiB reads | — | — | ≈ 4 |

Sustained figures are lower: thermal took 25-38% off the 9B after 30-90 s.

## 5. What of Flash Next the 35B needs

| piece | what it is in this model | v1 verdict | cost |
|---|---|---|---|
| `qwen4_exp` config and loader | `qwen4_moe` aliased to `qwen4_exp`; 40 layers, hidden 2048 | **needed** | Q1, Q2 |
| GDN | 30 linear-attention layers, fp32 state | **needed, reused** | same tensors as Qwen3.5 (Q6) |
| gated attention | 10 layers, 16 q / 2 kv heads, head dim 256, sigmoid gate, partial rope, interleaved mrope | **needed, reused** | text-only mrope check (Q5) |
| MoE 256 × top-8 + shared | `switch_mlp`, sigmoid-gated shared expert | **needed, reused, paged** | kernels exist; the pager is new (F) |
| **HC** | The residual *is* 4 streams. Each attention and MLP block reads a low-rank (256) learned mix of them and writes back through 4 injection gates; a readout mixer feeds the head. | **needed**: it is the residual, so it cannot be skipped | 81 HC blocks (2 × 40 + 1), each 3 small GEMVs and ~5 pointwise kernels; 0.18 GiB at 4-bit (0.34 at 8-bit in oQ4e) (Q3) |
| **PLE** | At the stored layer 1, 16 hashed n-gram rows of 128 dims per token come from a **10.7 GiB (4bit-text) / 11.9 GiB (oQ4e) table read by rows**. Each is gated per stream by a normalised key·query dot, then passed through a k=4 causal convolution with per-sequence state, into the streams. | **needed**: it shifts every token's residual at layer 2. The table is never resident. | 48 reads per token; conv state in snapshots (Q4) |
| QSA indexer | Sparse attention keeping at most 2,048 keys; scores compressed 4-key blocks | **skippable in v1** for contexts ≤ 2,048 tokens: the selector keeps everything when blocks ≤ budget (`qsa_select_contract.zig:62`; `qwen4-dense.md:109`, "The two-row QSA range is dense"). **Needed** beyond 2,048 (M3). | Q8, 5 days |
| per-module bits | oQ4e mixes 8-bit g64 (501 modules), 8-bit g128 (123), 4-bit g32 PLE (128) and a 6-bit head (1) | **skip** by choosing 4bit-text (uniform 4-bit g64) | Q9, optional |
| MTP | One hybrid attention layer with its own 256 experts | **skip; not recommended** (§2 e) | 6 days if ever |
| vision | 0.83 GiB bf16 tower | skip (`VULKAN_TF_NO_VISION`) | — |
| Flash Next serving extras: TP, lanes / `--parallel`, Living Weights, prompt-cache disk tier, NVFP4/FP8/EXL3/TFQ formats | — | skip; only the route trace is in scope (F6) | — |

## 6. Test strategy

**How Vulkan kernels are produced and tested without a phone.**

Each new kernel is a Zig builder over `spv.Builder` with three checks:

1. A host test runs `spv.validateModule` and the structural verifier in `kernels_ops_verify.zig`.
2. A **1-D-workgroup invariant**, which catches the one Adreno failure class with a known signature (P5) on the
   host.
3. A device case in `vulkan_tf selftest <kernel>` (K1) comparing against an fp64/fp32 host reference with
   explicit BF16 storage cuts. The references are ported from `zig/src/families/qwen4/{gdn,ple,hc_act,qsa_norm}_reference.zig`.

Device cases run on the desktop's RTX 3090 (NVIDIA Vulkan, subgroup 32) on every change, and on the Fold by the
owner on every build. The run takes under a minute.

Lavapipe is not a substitute. Its subgroups are 4-8 lanes, so every wave32-reduction kernel is undefined there.

**Host tests (no device; CI-able).**

- Config parse and refusals (B1, Q1).
- Catalog spans, plan arithmetic, the Linux reader with fault injection (F1, F2).
- `rows` gather, the route trace, and the cut state machine against a fake GPU (F6).
- `inspect` on the tiny checkpoints.

**The tiny checkpoints (T1).**

- **T1a — the existing dense Qwen4 fixture.** `families/qwen4/fixtures/tiny-dense.json` with the deterministic
  nonzero checkpoint written by `families/qwen4/device_fixture.zig`. The existing oracle `tiny-binary64.json`
  ("binary64 with explicit BF16 nodes": logits, tokens, picks, a node trace) checks HC, GDN, dense-range QSA,
  PLE and the head with no new oracle.
- **T1b — a tiny `qwen4_exp`.** The same backbone with the FFN replaced by a routed MoE: 16 experts, top-4,
  `moe_intermediate` 64, a shared expert of 64 with a sigmoid gate. Experts are stored MLX 4-bit g64 in the
  stacked `language_model.model.layers.{i}.mlp.switch_mlp.*` layout. The PLE table uses the `shards.{i}`
  spelling with 2 shards. The config says `model_type: qwen4_moe` under `text_config`, exactly like the real one.
  The test generates it (about 10-20 MB) and checks in only the oracle JSON. The oracle is #6286's
  `tools/zig/qwen4_moe_reference.py` run on these weights, or a numpy port of `forward_graph.zig` if that PR has
  not merged.
- **Pool invariance on T1b.** Pools of one layer union, two unions and everything give bitwise-equal logits on
  one device. Swapping two map entries is the wrong-map control and must change them. This is FSR's Metal gate
  (`fluid-subgraph-residency.md`, "Qualification"), transposed.

**Desktop device gates (the 3090).**

- `selftest` for every kernel.
- T1a and T1b end to end.
- F7: Qwen3.6 pooled equals resident.
- The 35B pooled at 1.5-12 GiB with route traces, if a desktop copy exists. 24 GB of VRAM cannot hold it
  resident, so this gate is pool invariance plus T3.

**T3, the real-checkpoint oracle.**

No engine runs this geometry with these weights (P1). The independent check is therefore a layer-streamed,
teacher-forced reference on numenor (30 GB RAM):

- dequantise one layer at a time
- run the 128 positions through it
- carry the 4-stream hidden state forward

It is written against the qwen4 graph and #6286's reference, and compares top-1 per position. The llama.cpp route
(sibling brief `brief-qwen4-llamacpp.md`) uses different weights, so it is only a text-level sanity check.

**qemu aarch64 smoke (T2).**

- Cross-build with `zig build -Dtarget=aarch64-linux-gnu.2.35 --release=fast`.
- Run the host-test binary and `vulkan_tf inspect <T1b>` under `qemu-aarch64 -L <extracted guest tree>`.
- `--version` should print `TensorFold vulkan_tf 0.1.0`, and `info` should end with `InitFailed`, because qemu has
  no Vulkan device.
- This proves the aarch64 build of the reader, catalog, plan and config paths. It proves nothing on the GPU.

**On-device checks that need the owner.** Each is one command with a PASS line:

- IO1 probe, before any engine work (~15 min)
- `selftest moe` (K1), then the HC, PLE, remap and QSA selftests as they land
- P1 chunk probe
- gates (a)-(d)
- 10-minute thermal run
- an lmkd watch over adb (`logcat -s lowmemorykiller`)
- a storage-location check: the checkpoint must be in app-private storage

**Failure modes that only appear on the Adreno, or only on this phone:**

1. **Quad-tiled 2-D workgroups** break row-major `subgroupShuffleXor` reductions. This was measured: 9 of 15
   kernels failed, with max_err 2.17e1. The MoE GEMVs have this shape today (P5).
2. **Subgroup size of 64 or 128.** `requiredSubgroupSize = 32` is only applied where it is supported
   (`gpu_pipeline.zig:64-80`), so any whole-subgroup op (`subgroupAdd`, ballot) that assumes 32 lanes breaks.
3. **The KGSL watchdog** kills submits longer than about 3-4 s. Long prefill segments or a single-submit token
   end in device loss.
4. **Non-coherent, host-cached memory.** CPU writes to a slab that are not flushed give silently wrong experts.
   GPU-written ids read without an invalidate give wrong residency. Desktop host-visible memory hides both.
5. **`O_DIRECT` into KGSL-mapped slabs** may return EFAULT.
6. **io_uring may be refused** for the app's SELinux domain.
7. **A checkpoint on FUSE-backed `/sdcard`** is slow and has no `O_DIRECT`.
8. **proot without seccomp acceleration** traces every `pread`.
9. **Thermal throttling.** The 9B dropped ~38% at 30-35 s, and flash reads add heat.
10. **lmkd kills the app in the background.** KGSL memory is not reclaimable.
11. **Turnip's compiler** may round fp16/bf16 conversions differently and may have a smaller
    `maxComputeSharedMemorySize` than the desktop (check `vulkaninfo`). Kernels sized for 64 KiB of shared memory
    then fail pipeline creation, and HC/PLE BF16 seams may differ from the desktop (Q3 and Q4 rerun on the
    device).

## 7. Risk register

| # | risk | early signal | fallback |
|---|---|---|---|
| R1 | **Flash rate.** Scattered expert reads in the proot guest fall short of ~1 GB/s. The 0.7-1.8 GB/s band is borrowed from published phone runs, not measured here, and every tok/s figure scales with it (§4.8). | IO1 in week one: expert pattern < 0.7 GB/s, or `O_DIRECT`/thread scaling flat | O2 expert-major repack (one 1.7 MiB read per miss); a 1.5 GiB pool (4bit-text frees the RAM); O1 overlap. Worst case: stop at M1 and quote about 1 tok/s honestly. |
| R2 | **Adreno correctness.** The MoE kernels and new HC/PLE/QSA kernels hit subgroup-shape, coherency or watchdog bugs that the desktop cannot show (§6 list). | K1 `selftest moe` on the Fold in week one; P1 device-lost counts; T1 parity on the device | 1-D workgroups everywhere; explicit flush/invalidate on every mapped range; smaller per-layer segments and chunks; a scalar fallback kernel per op |
| R3 | **Semantics without an exact oracle.** HC mix, PLE layer index and hash, router normalisation (the 35B config has no `norm_topk_prob`), mrope interleave, output-gate rounding. Any one gives fluent-looking garbage. | T1a node-trace mismatch; T3 top-1 below 95%; `count50` derails | Port semantics from #6286/#6287 and `qwen4_moe_reference.py`, not from memory. First-difference node tracing in the order of `QWEN4_NODE` (`qwen4-dense.md:104-108`). Cross-check text against the llama.cpp route. |
| R4 | **Memory pressure.** lmkd kills the app, or the budget runs higher than §3 (driver overhead, page cache, fragmentation). | M0's measured RSS plus GPU > 110% of §3; kills in logcat; PSI stalls | 4bit-text, not oQ4e; pool down toward the 0.42 GiB floor; O3; context capped at 4K; prefill R 128 |
| R5 | **Routing locality and thermals.** Qwen4's hit rate at 1.0-1.5 GiB is below the borrowed Qwen3.6 figures (28-40%), or thermal clamps take more than 40%. | F7 and 35B desktop traces through `fsr_profile.py`; M2a minute-10 tok/s | Bigger pool from O3 savings; O1 forecast; publish sustained, not burst, numbers; accept M4 at 2 tok/s rather than 4 |

Watch also: upstream churn. vulkan_tf changed 97 files since `62352c0d`, and the PRs listed in §0 are open. Pin a
base per lane, port logic rather than importing moving modules, and rebase weekly with B2's check.

## 8. Upstream shape, and how the Adreno patch survives

TensorFold is shared. Phil's standing order is to get it working on our own hardware first, then contribute; post
nothing until he says go. Public PRs need the noreply identity, and the house rules ask for an issue before any
backend or arithmetic change. Each PR below is reviewable alone and carries its own receipt:

| PR | content | where |
|---|---|---|
| U1 | vulkan_tf refuses `qwen4_moe`/`qwen4_exp` (B1) | upstream, generic |
| U2 | `core/fsr`: portable root, catalog prefix, Linux reader (F1, F2). Also lets CUDA/HIP adopt FSR. | upstream, generic |
| U3 | vulkan_tf: 1-D MoE GEMV workgroups with invariants (K1). Behaviour-neutral on AMD/NVIDIA, and fixes Adreno. Ask upstream to run their Strix Halo bench for an A/B; we have no AMD GPU. | upstream, generic |
| U4 | vulkan_tf: per-layer command-buffer cuts (F6 infrastructure). Enables large prefill chunks under any watchdog. | upstream, generic |
| U5 | vulkan_tf: `--ssd-experts` / `--fsr-route-trace` for `qwen3_5_moe`/`qwen3_6_moe` (F4-F7), with a pooled-equals-resident receipt | upstream, generic |
| U6 | vulkan_tf: `qwen4_exp` text family — config, loader, HC, PLE (`--ple-on-ssd`), attention and GDN reuse, tiny fixtures (Q1-Q7, T1). Split into 2-3 PRs. | upstream, generic |
| U7 | vulkan_tf: QSA indexer (Q8) | upstream, generic |
| U8 | (optional) per-module MLX widths, 8-bit g128 and 6-bit GEMVs (Q9) | upstream, generic |
| U9 | (conditional) expert-major repack in `convert` (O2) | upstream, generic |
| — | The Adreno patch; the binary with its provenance README; `models.json`, the RAM gate and per-model env (Om1) | Omdroid only (`zweck/omdroid`) |

**Survival of the Adreno patch.**

The rebased patch (`7eb8b48aa`, 309 lines) touches:

- the GQA fast path (`kernels_attn.zig:245/272`)
- GEMV and GEMM workgroup shapes (`kernels_math.zig`, `kernels_pack.zig`)
- `VULKAN_TF_NO_VISION` (`main.zig:1025`)
- `VULKAN_TF_PREFILL_CHUNK` (`model_init.zig:57`)

The plan keeps it alive in three ways:

1. **No plan code edits its hunks.**
   - New kernels live in new files (`kernels_fsr.zig`, `kernels_qwen4_*.zig`) and are 1-D from the start.
   - The MoE conversion is in `kernels_moe.zig`, which the patch does not touch.
   - `model_init.zig` changes go through a new helper called after the patched lines.
   - `main.zig` flags go in a separate block.
   - B2 runs `git apply --check` on every tip.
2. **U3 proposes the patch's own 1-D conversions upstream** as a portable change, updating the workgroup-size
   invariant the patch currently fails (`kernels_pack.zig:1864`, analysis A3). If accepted, the patch shrinks to
   the two env knobs.
3. **The two knobs go upstream as flags** (`--no-vision`, `--prefill-chunk`), and the patch then disappears.

Until then Omdroid keeps carrying the patch and rebasing it with each binary it ships.

## 9. First week

| day | do | done when |
|---|---|---|
| 1 | **B1 + B2.** Cut a work branch from `origin/main`. Add the `qwen4_moe` refusal and its test. Put `7eb8b48aa` on a separate Omdroid-carry branch with the `git apply --check` script. Read the file lists of #6286, #6287, #6290 and #5879 and note overlaps here. | host tests green; aarch64 ELF; overlap table |
| 1-2 | **IO1.** Write `fsr_probe` (three patterns, thread counts, `DONTNEED` vs `O_DIRECT`, io_uring errno), cross-build, and hand the owner one command to run in the guest against a checkpoint shard in app-private storage. | the owner's table is in an appendix here; R1 is scored |
| 2-3 | **K1.** Convert the three MoE GEMV builders and check the router. Add `selftest moe` with a CPU reference. Pass on the 3090, then send to the owner. | PASS on the 3090; the owner's PASS/FAIL from the Fold |
| 3-4 | **F1, F2, F3.** FSR portable root, catalog prefix, Linux reader and its tests; wire the module into vulkan_tf. | `test-fsr-host` green; reader tests green under qemu-aarch64 |
| 4-5 | **Q1, T2, start T1.** Port the config with both real configs as fixtures. Add `inspect` (host-only), runnable under qemu. Port the tiny-dense writer and load T1a in vulkan_tf. | both configs parse; `inspect` prints the §3 table under qemu; T1a loads |
| 5 | Decide on F7's Qwen3.6 desktop download (~19 GB, if not already on numenor; not the 35 GB checkpoint). Re-score R1 and R2 from IO1 and K1. | the risk table updated with measured values |

## Appendix A. Sources read for this plan

- The analysis, `TensorFold-xpu:docs/android-moe-path.md` (462 lines, read whole), and its scratch inputs under
  `~/.hermes/cache/scratch/omdroid-ime/android-moe/`: the 35B config and the oQ4e header dump.
- `zig/src/core/fsr/*`: `cache`, `arena`, `catalog`, `plan`, `reader`, `rows`, `commands`, `trace` and `file`
  read whole; the `io_macos` header.
- `engines/vulkan_tf/src`: `model_moe.zig` and `weights_arena.zig` read whole. Targeted reads of `weights_moe`,
  `model_forward`, `model_stack`, `model_init`, `config_json`, `config`, `kernels_moe` (builders and shapes),
  `gpu_memory`, `gpu_pipeline`, `gpu_commands`, `build.zig` and the README.
- Flash Next and qwen4:
  - `zig/kernels/cuda/qwen4_{hc,ple,projection}.cu`
  - `zig/kernels/metal/core/hc_activation.h`
  - `families/flashnext/{forward_graph,config,cuda_widths,widths}.zig`
  - `families/qwen4/{hc_layout,device_fixture}.zig` and the qwen4 reference file headers
  - `docs/recipes/{fluid-subgraph-residency,qwen4-dense,flash-next-hip}.md` and the relevant parts of
    `qwen3.8-flash-next.md`
- The rebased Adreno patch's hunk list.
- android-linux-desktop skill, `references/on-device-llm-serving.md`: the Adreno subgroup and watchdog findings
  and the 9B envelope.
- `gh pr list/view` for the open upstream PRs named in §0.

## Appendix B. IO1 results (pending the owner run)

| pattern | threads | cache policy | GB/s | IOPS | notes |
|---|---:|---|---:|---:|---|
| expert miss (3 × 512 KiB + 6 × 32 KiB) | 1/4/8/16 | DONTNEED / O_DIRECT | PENDING | | |
| layer read (4 MiB sequential) | 1/4/8 | DONTNEED / O_DIRECT | PENDING | | |
| PLE rows (64/4/4 B) | 1/8/16 | DONTNEED | PENDING | | |
| io_uring_setup | — | — | PENDING (errno) | | |
