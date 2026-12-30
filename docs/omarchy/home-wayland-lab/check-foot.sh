#!/usr/bin/env bash
# Launch an isolated, non-interactive Foot process to record input and verify a drawn frame.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
command -v foot > /dev/null
work="$(mktemp -d "$PWD/.build/typing.XXXXXX")"
pid=
cleanup() {
    if [[ -n $pid ]]; then
        kill "$pid" 2>/dev/null || true
        wait "$pid" || true
    fi
    find "$work" -maxdepth 1 -type f -delete
    rmdir -- "$work"
}
trap cleanup EXIT
touch "$work/frames"
WL_EXERCISE=keyboard timeout 15 ./serve.sh "$work/wayland" > "$work/frames" 2>&1 &
pid=$!
for n in {1..100}; do
    if grep -q '^READY' "$work/frames"; then break; fi
    sleep 0.05
done
test -S "$work/wayland"
XDG_RUNTIME_DIR="$work" WAYLAND_DISPLAY="$work/wayland" timeout 8 foot --config=/dev/null -- \
    /bin/bash --noprofile --norc -c 'IFS= read -r line; printf "%s\n" "$line" > "$XDG_RUNTIME_DIR/typed"; sleep 0.2'
wait "$pid"
pid=
cat "$work/frames"
grep -q '^FRAME ' "$work/frames"
grep -Eq '^PIXELS .* varying=[1-9]' "$work/frames"
printf 'Omdroid: Áβ!?\n' | cmp - "$work/typed"
printf '%s\n' 'Foot received the expected UTF-8 input.'
