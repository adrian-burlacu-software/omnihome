#!/bin/bash
# Linux, SDL2 2.24+ or sdl2-compat. No Steam session or controller required.
set -euo pipefail
src=$(dirname "$(realpath "$0")")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir -p wine/aarch64-unix
cc=(cc -O2 -Wall -Wextra -Werror)
"${cc[@]}" -DPAD_RUNTIME='"./"' -shared -fPIC "$src/wine.c" "$src/pad.c" -ldl -o bridge.so
"${cc[@]}" "$src/test-wine.c" "$src/pad.c" -lSDL2 -ldl -o wine/aarch64-unix/winebus.so
cp wine/aarch64-unix/winebus.so other
for trial in other disabled missing active; do
    mkdir "$trial-dir"
    cmd="$work/wine/aarch64-unix/winebus.so"
    mode=game
    if [[ $trial == other ]]; then cmd="$work/other"; fi
    if [[ $trial == disabled ]]; then mode=steam; fi
    (cd "$trial-dir" && LD_PRELOAD="$work/bridge.so" OMDROID_STEAM_PAD=$mode "$cmd" "$trial")
done
