#!/usr/bin/env python3
"""Median table for agent-first-load-chain.sh: one row per arm, from the bench's result lines.

  agent-first-load-summary.py results-old.jsonl results-new.jsonl [...]

An arm is the label, whether the page cache was dropped first, and where the prefix came from
(prefilled, or loaded from disk). Times are seconds from the session start unless they say ms.
"""

import json
import statistics
import sys


def median(values):
    values = [v for v in values if isinstance(v, (int, float))]
    return (statistics.median(values), len(values)) if values else (None, 0)


def cell(values, fmt="%.2f"):
    mid, count = median(values)
    return "-" if mid is None else (fmt % mid) + (" (%d)" % count)


def main():
    arms, reference, order = {}, None, []
    for path in sys.argv[1:]:
        for line in open(path):
            line = line.strip()
            if not line.startswith("{"):
                continue
            run = json.loads(line)
            if run.get("aborted") or run.get("refused"):
                continue
            prefix = (run.get("status") or {}).get("prefix_state") or {}
            mode = (run.get("conversation") or {}).get("mode")
            label = run.get("label") + (", conversation %s" % mode if mode else "")
            arm = (label, "cold" if run.get("drop_cache") else "warm", prefix.get("source") or "prefill, not saved")
            if arm not in arms:
                arms[arm] = []
                order.append(arm)
            arms[arm].append((run, prefix))
            probe = run.get("probe") or {}
            if reference is None and run.get("label") == "old" and probe.get("tokens"):
                reference = (probe.get("tokens"), probe.get("logprobs"))
    print("| arm | page cache | prefix | runs | engine up s | warm s | first token s | first message ttft s | "
          "warm-up tokens evaluated | state bytes | save ms (engine) | restore ms (engine / digest) | "
          "read at warm, bytes | greedy answer equal to old | conversation file bytes / save ms | "
          "turn: tokens evaluated / reused |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for arm in order:
        runs = arms[arm]
        marks = [run.get("marks") or {} for run, _ in runs]
        evals = [((run.get("engine_log") or {}).get("prompt_evals") or [{}])[0].get("tokens") for run, _ in runs]
        same = [((run.get("probe") or {}).get("tokens"), (run.get("probe") or {}).get("logprobs")) == reference
                for run, _ in runs if (run.get("probe") or {}).get("tokens")]
        talks = [run.get("conversation") or {} for run, _ in runs]
        turns = [talk.get("turn_stats") or {} for talk in talks]
        written = [((run.get("status") or {}).get("conversation_state") or {}) for run, _ in runs]
        print("| %s | %s | %s | %d | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            arm[0], arm[1], arm[2], len(runs),
            cell([m.get("engine_up_s") for m in marks]), cell([m.get("warm_s") for m in marks]),
            cell([m.get("first_token_s") for m in marks]),
            cell([(run.get("first_reply") or {}).get("ttft_s") for run, _ in runs]),
            cell(evals, "%d"), cell([p.get("bytes") for _, p in runs], "%d"),
            cell([p.get("save_ms") for _, p in runs], "%d") + " / " + cell([p.get("engine_ms") for _, p in runs if "save_ms" in p], "%d"),
            cell([p.get("restore_ms") for _, p in runs], "%d") + " / " + cell([p.get("engine_ms") for _, p in runs if "restore_ms" in p], "%d")
            + " / " + cell([p.get("digest_ms") for _, p in runs], "%d"),
            cell([((run.get("io") or {}).get("warm") or {}).get("read_bytes") for run, _ in runs], "%d"),
            "no reference" if reference is None else "%d of %d" % (sum(same), len(same)),
            cell([talk.get("bytes") for talk in talks], "%d") + " / " + cell([w.get("save_ms") for w in written], "%d"),
            cell([turn.get("prompt_tokens") for turn in turns], "%d") + " / "
            + cell([turn.get("cached_tokens") for turn in turns], "%d")))
    print("\nA cell is the median with the number of runs in brackets.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
