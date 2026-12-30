#!/bin/sh
# Host test. The shared file and all generated binaries live in a private directory.
set -eu
src=$(cd "$(dirname "$0")" && pwd)
d=$(mktemp -d)
cd "$d"
trap 'rm -f "$d/steam" "$d/other" "$d/uinput.so" "$d/steam-pad-out"; rmdir "$d"' EXIT
cc -O2 -Wall -Wextra -Werror -fPIC -shared -pthread -DPAD_RUNTIME='"./"' \
    "$src/pad.c" "$src/uinput.c" -o uinput.so
cc -O2 -Wall -Wextra -Werror "$src/test-uinput.c" -o steam
ln steam other
export LD_PRELOAD="$d/uinput.so"
OMDROID_STEAM_PAD=steam ./other passive
OMDROID_STEAM_PAD=game ./steam passive
OMDROID_STEAM_PAD='' ./steam passive
OMDROID_STEAM_PAD=steam ./steam
unset LD_PRELOAD
