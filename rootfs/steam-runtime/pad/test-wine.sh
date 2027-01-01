#!/bin/bash
# Linux, SDL2 2.24+ or sdl2-compat. No Steam session or controller required.
set -euo pipefail
src=$(dirname "$(realpath "$0")")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir -p wine/aarch64-unix
cc=(cc -O2 -Wall -Wextra -Werror)
"${cc[@]}" -DPAD_WINE_SDL="\"$work/helper.so\"" -shared -fPIC "$src/wine-loader.c" -ldl -o bridge.so
"${cc[@]}" -DPAD_RUNTIME='"./"' -shared -fPIC -fvisibility=hidden "$src/wine.c" "$src/pad.c" -lSDL2 -o helper.so
trials=(other disabled global missing-input missing-output active)
extra=()
if pkg-config --exists libseccomp; then
    trials+=(restricted)
    read -ra extra <<< "$(pkg-config --cflags --libs libseccomp)"
    extra+=(-DHAVE_SECCOMP)
else
    echo "Skipping the netlink restriction test (requires libseccomp development files)" >&2
fi
"${cc[@]}" "$src/test-wine.c" "$src/pad.c" -ldl "${extra[@]}" -o wine/aarch64-unix/winebus.so
cp wine/aarch64-unix/winebus.so other
export SDL_JOYSTICK_DISABLE_UDEV=1 SDL_HIDAPI_JOYSTICK_DISABLE_UDEV=1 SDL_JOYSTICK_HIDAPI=0
export SDL_JOYSTICK_LINUX_CLASSIC=0 SDL_JOYSTICK_ALLOW_BACKGROUND_EVENTS=1
for trial in "${trials[@]}"; do
    mkdir "$trial-dir"
    cmd="$work/wine/aarch64-unix/winebus.so"
    mode=game
    if [[ $trial == other ]]; then cmd="$work/other"; fi
    if [[ $trial == disabled ]]; then mode=steam; fi
    (cd "$trial-dir" && LD_PRELOAD="$work/bridge.so" OMDROID_STEAM_PAD=$mode "$cmd" "$trial")
done
