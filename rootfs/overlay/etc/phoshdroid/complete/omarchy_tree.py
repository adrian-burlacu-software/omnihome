"""Omarchy tree preparation shared by rootfs/package-desktop.py (the desktop payload) and
omnihome-omarchy-update.py (live Omarchy updates in the guest), so both prepare it alike."""
import re


def prepare_qtquick_imports(tree, qml_directory="shell"):
    """Apply Omarchy's Qt 6.11 import semantics before shipping bundled QML.

    Keep OmarchyLoadPatch in root files: the official Quickshell package still
    needs it for user plugins and dynamically loaded QML outside this payload.
    Explicit imports avoid its in-memory rewrite for our packaged files and
    allow Qt's normal file cache to serve them.
    """
    unversioned = re.compile(r"^([ \t]*import[ \t]+QtQuick)(?=[ \t]*(?:as[ \t]|;|//|/\*|$))")
    changed = []
    for path in sorted((tree / qml_directory).rglob("*.qml")):
        source = path.read_text()
        lines = source.splitlines(keepends=True)
        in_comment = False
        for index, line in enumerate(lines):
            # Only the QML header can contain imports. Leave JS strings and
            # comments in the component body byte-for-byte intact.
            stripped = line.strip()
            if in_comment:
                if "*/" in stripped:
                    in_comment = False
                continue
            if stripped.startswith("/*"):
                in_comment = "*/" not in stripped[2:]
                continue
            if not stripped or stripped.startswith("//"):
                continue
            if stripped.startswith("pragma "):
                continue
            if not re.match(r"import\s", stripped):
                break
            lines[index] = unversioned.sub(r"\1 6.11", line)
        prepared = "".join(lines)
        if prepared != source:
            path.write_text(prepared)
            changed.append(str(path.relative_to(tree)))
    return changed
