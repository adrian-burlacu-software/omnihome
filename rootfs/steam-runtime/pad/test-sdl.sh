#!/bin/bash
set -euo pipefail
src=$(dirname "$(realpath "$0")")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
cc=(cc -O2 -Wall -Wextra -Werror -DPAD_RUNTIME='"./"')
"${cc[@]}" -fPIC -shared "$src/pad.c" "$src/sdl.c" "$src/uinput.c" -ldl -o pad.so
"${cc[@]}" -fPIC -shared "$src/test-sdl.c" "$src/pad.c" -lSDL3 -o client.so
"${cc[@]}" -x c - -ldl -o steam <<'C'
#include <assert.h>
#include <dlfcn.h>
#include <stdlib.h>
int main(int argc, char **argv) {
    assert(argc == 2);
    void *ui = dlopen("./client.so", RTLD_NOW | RTLD_LOCAL);
    assert(ui);
    void (*check)(int) = dlsym(ui, "check");
    assert(check);
    check(atoi(argv[1]));
}
C
ln steam other
for trial in other disabled enabled; do
    mkdir "$trial-dir"
    cmd=steam role=steam enable=0
    if [[ $trial = other ]]; then cmd=other; fi
    if [[ $trial = disabled ]]; then role=game; fi
    if [[ $trial = enabled ]]; then enable=1; fi
    (cd "$trial-dir"; ln -s ../client.so .; LD_PRELOAD="$work/pad.so" OMDROID_STEAM_PAD=$role "../$cmd" "$enable")
done
