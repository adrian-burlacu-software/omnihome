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
    "bin/omarchy-agent": (
        (MISSING_COMMAND, OMDROID_MISSING_COMMAND),
        (AGENT_COMMAND, OMDROID_COMMAND),
    ),
    "bin/omarchy-default-agent": (
        (MISE_BEGIN, OMDROID_MISE_BEGIN),
        (MISE_END, OMDROID_MISE_END),
    ),
    "shell/plugins/agents/Main.qml": (
        (PROOT_GUARD, "  readonly property bool prootMode: false // Omdroid: enable native agent discovery and refresh."),
    ),
}

# Original files from the tested BlackFireAlex/omarchy-android v0.1.1 image.
# Diagnostic references, not whole-file gates: unrelated user edits may remain.
EXPECTED_SHA256 = {
    "bin/omarchy-agent": "5b1a125125545a4ca2cfc76b5573271b1175be6fb2d38f399d2f01e0e6f37649",
    "bin/omarchy-default-agent": "0a1685231500c94743706460af16d4777b84f5aa477c0b92383fafd463c2980f",
    "shell/plugins/agents/Main.qml": "60e9d960321da61a7d565e20c7d982ac28d83ddf4218078e3fdebf5a1f573f78",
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
    # The pinned desktop carries the consent-aware launcher at build time.
    # Its 4.6 agent service no longer has the old PRoot suppression to undo.
    if (args.omarchy / "omdroid-platform").is_file():
        print("agents: using pinned desktop integration")
        return 0
    failed = False
    launcher_ready = False
    remove = args.operation == "remove"
    # Install the consent-gated launcher before enabling discovery; undo in
    # reverse order so normal removal restores the panel suppression first.
    names = list(REPLACEMENTS)
    if remove:
        names.reverse()
    for name in names:
        undo = remove
        if not remove and name == "shell/plugins/agents/Main.qml" and not launcher_ready:
            # Also undo our earlier panel override if a later upstream/local
            # launcher change made the consent route unavailable.
            undo = True
            print("agents: panel not enabled: consent launcher unavailable", file=sys.stderr)
        try:
            if update(args.omarchy / name, REPLACEMENTS[name], undo):
                print(f"agents: {'remove' if undo else 'apply'}: {name}")
            if name == "bin/omarchy-agent":
                launcher_ready = True
        except (OSError, ValueError) as error:
            failed = True
            print(f"agents: kept {name}: {error}; expected original sha256 "
                  f"{EXPECTED_SHA256[name]} (omarchy-android v0.1.1)", file=sys.stderr)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
