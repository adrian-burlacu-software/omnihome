#!/usr/bin/env python3
"""Adapt the bundled native agents panel and commands, without a cloned widget.

Exact, reversible substitutions leave changed upstream files alone. The full
set of substitutions for a file is checked before that file is written.
"""
import argparse
import os
from pathlib import Path
import sys
import tempfile


PROOT_GUARD = '''  readonly property bool prootMode: Quickshell.env("OMARCHY_PROOT") === "1"
                                  && Quickshell.env("OMARCHY_UNLIMITED_PROCS") !== "1"'''
AGENT_COMMAND = '''  command=(codex --approve-for-me)'''
OMDROID_COMMAND = '''  if [[ ${OMARCHY_PROOT:-0} == 1 ]]; then
    command=(/etc/phoshdroid/complete/bin/omdroid-codex)
  else
    command=(codex --approve-for-me)
  fi'''
MISSING_COMMAND = '''if omarchy-cmd-missing "$agent"; then'''
OMDROID_MISSING_COMMAND = '''if omarchy-cmd-missing "$agent" && ! [[ ${OMARCHY_PROOT:-0} == 1 && $agent == codex && -x $HOME/.local/bin/codex ]]; then'''
MISE_BEGIN = '''if [[ $installing == "false" ]] && ! mise where "$agent_package" &>/dev/null; then'''
OMDROID_MISE_BEGIN = '''# Omdroid supports Codex's official standalone install without mise.
if [[ ${OMARCHY_PROOT:-0} == 1 && $agent == codex ]]; then
  if ! command -v codex >/dev/null && [[ ! -x $HOME/.local/bin/codex ]]; then
    echo "Install Codex before selecting it. See the Omdroid agents guide." >&2
    exit 1
  fi
else
if [[ $installing == "false" ]] && ! mise where "$agent_package" &>/dev/null; then'''
MISE_END = '''mkdir -p "$(dirname "$agent_file")"'''
OMDROID_MISE_END = '''fi # Omdroid standalone Codex / mise

mkdir -p "$(dirname "$agent_file")"'''

REPLACEMENTS = {
    "shell/plugins/agents/Main.qml": (
        (PROOT_GUARD, "  readonly property bool prootMode: false // Omdroid: enable native agent discovery and refresh."),
    ),
    "bin/omarchy-agent": (
        (MISSING_COMMAND, OMDROID_MISSING_COMMAND),
        (AGENT_COMMAND, OMDROID_COMMAND),
    ),
    "bin/omarchy-default-agent": (
        (MISE_BEGIN, OMDROID_MISE_BEGIN),
        (MISE_END, OMDROID_MISE_END),
    ),
}


def adapt(text, replacements, remove=False):
    for original, patched in replacements:
        # Some replacements contain the original; check the patched text first.
        if text.count(patched) == 1:
            if remove:
                text = text.replace(patched, original, 1)
        elif text.count(original) == 1 and patched not in text:
            if not remove:
                text = text.replace(original, patched, 1)
        else:
            raise ValueError("unsupported or ambiguous upstream content")
    return text


def update(path, replacements, remove=False):
    original = path.read_text()
    updated = adapt(original, replacements, remove)
    if original == updated:
        return False
    # Preserve executable bits, and never expose a partly written QML/script.
    fd, temporary = tempfile.mkstemp(prefix=".omdroid-agents-", dir=path.parent)
    try:
        with os.fdopen(fd, "w") as output:
            output.write(updated)
            os.fchmod(output.fileno(), path.stat().st_mode & 0o777)
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("apply", "remove"))
    parser.add_argument("--omarchy", type=Path, default=Path("/usr/share/omarchy"))
    args = parser.parse_args()
    failed = False
    for name, replacements in REPLACEMENTS.items():
        try:
            if update(args.omarchy / name, replacements, args.operation == "remove"):
                print(f"agents: {args.operation}: {name}")
        except (OSError, ValueError) as error:
            failed = True
            print(f"agents: kept {name}: {error}", file=sys.stderr)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
