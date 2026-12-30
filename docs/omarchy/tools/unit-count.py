#!/usr/bin/env python3
"""Print :app:test totals; fail if any debug unit-test task has missing or failing XML results."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[3] / "app/build/test-results"
ok = True
tasks = sorted(root.glob("test*DebugUnitTest"))
if not tasks:
    print("no debug unit-test results under", root)
    ok = False
for task in tasks:
    flavor = task.name[len("test"):-len("DebugUnitTest")] or "debug"
    total = failed = skipped = 0
    for path in task.glob("TEST-*.xml"):
        report = ET.parse(path).getroot()
        total += int(report.get("tests", "0"))
        failed += int(report.get("failures", "0")) + int(report.get("errors", "0"))
        skipped += int(report.get("skipped", "0"))
    print(flavor, "unit tests", total, "failed", failed, "skipped", skipped)
    ok = ok and total > 0 and failed == 0
sys.exit(0 if ok else 1)
