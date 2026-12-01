#!/bin/bash
# Host regression tests for the cursor plugin's SHM reader. No Hyprland, Android
# SDK or installed cursor themes required. The guest builder runs --self-test too.
set -euo pipefail

src="$(cd "$(dirname "$0")/text-focus-cursor" && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/omdroid-cursor-test.XXXXXX")"
trap 'rm -rf "$work"' EXIT

"${CXX:-c++}" -std=c++23 -O1 -g -Wall -Wextra -Werror \
    -fsanitize=address,undefined -fno-sanitize-recover=all -fno-omit-frame-pointer \
    "$src/selftest.cpp" "$src/cursor_focus_core.cpp" -ldl -o "$work/selftest"
"$work/selftest" --buffer-test
