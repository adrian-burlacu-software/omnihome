# Round 20 — a headless TensorFold mode, and a second app

## What this round adds

Omdroid gains a second way to start the guest: **no desktop at all**, just the TensorFold inference
engine and a chat surface. The same code also builds a separate APK whose only purpose is that mode.

Design and rationale: [`ai-mode-design.md`](ai-mode-design.md).

## Why headless

The desktop stack is dead weight for an inference appliance. From the R18 audit and this round's
measurements: about 19 s from app start to a usable desktop (13 s of it Hyprland and the shell), 13.8 %
of a core idling, and a compositor redrawing at 120 Hz competing with the engine for the GPU. On a 12 GB
phone holding 5.2 GiB of weights, giving that back is the difference between ~1 GB of headroom and a
comfortable margin — and it takes the compositor out of the thermal budget.

Measured on the fold, through the app's own Start button: **engine answering 10 s after the tap**, no
`Hyprland`, `cage`, `Quickshell` or `Xwayland` process present, and the model answered correctly:

```
{"answer": "Tokyo", "completion_tokens": 2, "tokens_per_sec": 3.1}
```

## The picker

- Only checkpoints actually present under `~/models` are selectable. Absent ones stay listed, dimmed,
  badged **Not installed**, with their weight size — the list never implies support it does not have.
- Default is the first installed model. A saved selection that has since been removed falls back with a
  notice instead of starting. With nothing installed, Start is disabled and the notice names `~/models`
  and the expected sizes.

## The memory gate, and why the first version was wrong

The first cut required `available ≥ weights + 1.5 GiB`, which on this phone meant **7.07 GiB free for
the 9B**. Measured reality: 4.9 GiB available at rest, 6.3 GiB after killing cached apps — while the
verified demo runs at 4.1 tok/s from 4.8 GiB available, because the weights are mmapped and Android
evicts caches under pressure. The gate as written refused the only configuration this project has ever
proven.

It is now three-way, and it is a pure function with tests:

| outcome | condition |
|---|---|
| proceed | available ≥ weights + 1.5 GiB |
| proceed with warning | weights + 0.5 GiB ≤ total × 0.75, but available is short — the user confirms a dialog naming the trade-off |
| block | the weights cannot fit the device even after eviction |

The dialog says exactly what will happen: *"Free RAM is tight for Qwen3.5-9B: 5.66 GiB free right now
(7.07 GiB recommended for 5.57 GiB weights + 1.5 GiB headroom), out of 10.83 GiB total RAM. Starting
anyway relies on Android evicting background apps and caches; other apps may close or reload while the
model runs."* — Start anyway / Cancel.

## The TensorFold APK

`flavorDimensions += "product"`: `omdroid` (unchanged, `com.phoshdroid.app`) and `tensorfold`
(`com.phoshdroid.tensorfold`), whose manifest strips the desktop launcher, the X11 activity and the key
interceptor. It has its own name and icon and one launcher entry, straight into the headless mode.

Its guest is a separate app data directory, so on first run it has no model — and says so rather than
failing. It still packages the shared image; **a slim image without the desktop is the next step.**

## Files

| Area | Path |
|---|---|
| Guest entry | `rootfs/overlay/etc/phoshdroid/ai/{omdroid-ai.sh,qwen-demo-server.py,models.json}` |
| App mode | `app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt`, `ai/{ModelCatalogue,ModelSelection,RamGate,TensorFoldLaunchDecision,AiModelFile}.kt` |
| Proot plumbing | `proot/{ProotService,ProotCommandBuilder,ProotDistroManager}.kt` (`SessionMode.TENSORFOLD`) |
| Flavour | `app/src/tensorfold/**`, `app/build.gradle.kts` |
| Tests | `app/src/test/kotlin/com/phoshdroid/app/{ai,proot}/*Test.kt` |
| Host tests | `docs/omarchy/tools/ai-mode-test.sh` (11 checks), registered in `run-guest-tests.sh` |

## Gates

`:app:test`, `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleTensorfoldDebug` all pass; 427 unit
tests per variant (426 passed, 1 pre-existing skip, 0 failures), 51 suites. Host harnesses: 10/10,
`ai-mode` 11/11.

## Not verified

- The TensorFold APK with a seeded model: its data directory is separate, so the first run shows the
  empty state by design. Not yet exercised with weights in place.
- A slim image: still the full Omdroid image inside both APKs (950 MB of it).
- Screen-off behaviour of a long generation: the wake lock is in place, but no run has been observed with
  the display off for its full duration.
- Thermal behaviour in this mode: the app warns, but no 60 s curve has been recorded for it. The demo
  numbers (93 C junction, 3.8-4.0 tok/s sustained) come from the desktop-mode session.
