#!/usr/bin/env python3
"""Let Brave start under proot, from the user's own flags file.

Brave dies on launch in the guest with

    FATAL:sandbox/linux/suid/client/setuid_sandbox_host.cc:172] The SUID sandbox helper
    binary was found, but is not configured correctly ... make sure that
    /opt/brave-bin/chrome-sandbox is owned by root and has mode 4755

proot cannot give a packaged binary a real setuid helper: the mode does not survive the
image being tarred into the APK and extracted again, so every launch aborts before a
window exists. `--no-sandbox` is the answer here, the same one every containerised
Chromium takes, and the browser is inside a proot guest on a phone rather than on a
shared host.

Where the flags go. `brave-bin` ships `/usr/bin/brave` as a shell wrapper that reads
`$XDG_CONFIG_HOME/brave-flags.conf` (one flag per line) before exec'ing
`/opt/brave-bin/brave`, so the user's file reaches the dock, the menu and a terminal
alike. Brave does not read Chromium's file, which is why this is separate from
`omdroid-chromium-flags.py`.

`--password-store=basic` is here for the same reason as the sandbox flag: there is no
keyring service in the guest, and without it Brave nags on every launch.

Usage: omdroid-brave-flags.py apply | remove | show
Idempotent, and it only ever touches its own marked block.
"""

import argparse
import os
import pathlib
import re
import sys

BEGIN = "# >>> omdroid: start under proot (brave-flags.conf)"
END = "# <<< omdroid"

FLAGS = (
    "--no-sandbox",
    "--password-store=basic",
)

SOFTWARE_GPU_FLAGS = (
    "--disable-gpu",
    "--disable-gpu-compositing",
)

LOW_MEM_FLAGS = (
    "--renderer-process-limit=2",
    "--disk-cache-size=67108864",
    "--media-cache-size=33554432",
    "--js-flags=--max-old-space-size=512",
)


def flags_path() -> pathlib.Path:
    home = os.environ.get("HOME") or str(pathlib.Path.home())
    config = os.environ.get("XDG_CONFIG_HOME") or os.path.join(home, ".config")
    return pathlib.Path(config) / "brave-flags.conf"


def block(software_gpu: bool = False, low_mem: bool = False) -> list[str]:
    lines = [
        BEGIN,
        "# proot cannot provide Brave's setuid sandbox helper; there is no keyring either.",
        *FLAGS,
    ]
    if software_gpu:
        lines.append("# Software GPU mode: skip the freedreno Vulkan GPU process.")
        lines.extend(SOFTWARE_GPU_FLAGS)
    if low_mem:
        lines.append("# 4-6 GB RAM tier: bound renderer processes and caches against Android LMKD.")
        lines.extend(LOW_MEM_FLAGS)
    lines.append(END)
    return lines


def strip_block(lines: list[str]) -> list[str]:
    out: list[str] = []
    inside = False
    for line in lines:
        if line.strip() == BEGIN:
            inside = True
            continue
        if line.strip() == END:
            inside = False
            continue
        if not inside:
            out.append(line)
    return out


def trailing(text: str) -> str:
    """The text as it should end: one newline and no blank run before it."""
    stripped = text.rstrip("\n")
    return stripped + "\n" if stripped.strip() else ""


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Brave flags for the guest session")
    parser.add_argument("mode", choices=("apply", "remove", "show"))
    parser.add_argument(
        "--software-gpu",
        action="store_true",
        help="disable GPU compositing when running in software mode",
    )
    parser.add_argument(
        "--low-mem",
        action="store_true",
        help="bound renderer process count and caches for 4-6 GB devices",
    )
    args = parser.parse_args(argv)

    path = flags_path()
    original = path.read_text() if path.is_file() else ""
    lines = strip_block(trailing(original).splitlines()) if original.strip() else []

    if args.mode == "show":
        print("\n".join(block(args.software_gpu, args.low_mem)))
        return 0

    if args.mode == "apply":
        lines += block(args.software_gpu, args.low_mem)
    text = trailing("\n".join(lines))
    if path.is_file() and path.read_text() == text:
        print(f"{path}: unchanged")
        return 0
    if not text:
        if path.is_file():
            path.unlink()
            print(f"{path}: removed")
        return 0
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    print(f"{path}: {args.mode}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
