#!/usr/bin/env python3
"""Measure cold starts from launcher phase logs, without polling the guest during boot.

Force-stops Omdroid for each run. Requires TABLET_SERIAL and adb on PATH.
Times are milliseconds from LauncherActivity creation, not from an icon tap.
"""
import argparse
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import tempfile
import time

PACKAGE = "io.github.adrianburlacusoftware.omnihome"
PHASE = re.compile(r"launch: (.*?) (\d+)ms")


def phases(text):
    result = []
    for name, elapsed in PHASE.findall(text):
        # logcat -T 1 can include the previous session's last line. Only a new
        # START begins this sample; never accept an old handover as completion.
        if name == "decision start":
            result = []
        elif not result:
            continue
        result.append({"phase": name, "ms": int(elapsed)})
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    serial = os.environ.get("TABLET_SERIAL")
    if not serial:
        parser.error("set TABLET_SERIAL to the test device's adb serial")
    if not 1 <= args.runs <= 20:
        parser.error("--runs must be between 1 and 20")
    output = args.output or Path(tempfile.mkdtemp(prefix="omdroid-startup-"))
    output.mkdir(parents=True, exist_ok=True)
    adb = ["adb", "-s", serial]

    def call(*command):
        return subprocess.run(adb + list(command), capture_output=True, text=True,
                              check=True, timeout=45).stdout

    results = []
    print(f"Logs: {output}", flush=True)
    for run in range(1, args.runs + 1):
        call("shell", "am", "force-stop", PACKAGE)
        log = output / f"{run}-host.log"
        with log.open("w") as stream:
            logger = subprocess.Popen(adb + ["logcat", "-T", "1", "-v", "epoch",
                "Phoshdroid:V", "ProotService:V", "*:S"], stdout=stream,
                stderr=subprocess.STDOUT)
            try:
                time.sleep(0.3)
                call("shell", "am", "start", "-W", "-n", PACKAGE + "/.LauncherActivity")
                deadline = time.monotonic() + 40
                while time.monotonic() < deadline:
                    sample = phases(log.read_text())
                    if sample and sample[-1]["phase"].startswith("handover done"):
                        break
                    if logger.poll() is not None:
                        raise RuntimeError("logcat exited; inspect " + str(log))
                    time.sleep(0.1)
                else:
                    raise RuntimeError("No completed handover; inspect " + str(log))
            finally:
                logger.terminate()
                logger.wait(timeout=5)
        for name in ("omarchy-watch", "omarchy-session"):
            text = call("exec-out", "run-as", PACKAGE, "cat", f"files/usr/tmp/{name}.log")
            (output / f"{run}-{name}.log").write_text(text)
        results.append({"run": run, "phases": sample})
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
        print(f"Run {run}: handover {sample[-1]['ms']} ms", flush=True)
    times = [result["phases"][-1]["ms"] for result in results]
    print(f"Median {statistics.median(times):g} ms; range {min(times)}–{max(times)} ms")


if __name__ == "__main__":
    main()
