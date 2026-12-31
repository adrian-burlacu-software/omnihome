#!/usr/bin/env bash
# Run build.sh first. Exercise the actual ARM64 compositor as Home's Wayland
# client. The private inner display has only a disposable terminal. No Steam.
# Usage: ./check-game.sh /path/to/guest [540|720] [30|40|45|60]
set -euo pipefail
cd "$(dirname "$0")"
umask 077
ulimit -c 0
guest="$(realpath "${1:?Supply the extracted ARM64 guest directory}")"
height="${2:-720}"
hz="${3:-60}"
case "$height" in
    540) width=960 ;;
    720) width=1280 ;;
    *) echo "Expected 540 or 720" >&2; exit 2 ;;
esac
case "$hz" in
    30|40|45|60) ;;
    *) echo "Expected 30, 40, 45 or 60 Hz" >&2; exit 2 ;;
esac
mhz="$((hz * 1000))"
overlay="$(realpath ../../../rootfs/overlay/etc/phoshdroid)"
hypr="$guest/opt/omarchy-android"
test -x "$hypr/hyprland/bin/Hyprland"
command -v qemu-aarch64-static >/dev/null
command -v foot >/dev/null
work="$(mktemp -d /tmp/og.XXXXXXXX)"
server=
client=
compositor=
cleanup() {
    for pid in "$client" "$compositor" "$server"; do
        if [[ -n "$pid" ]]; then
            kill "$pid" 2>/dev/null || true
            wait "$pid" 2>/dev/null || true
        fi
    done
    if [[ $result == 0 ]]; then
        rm -r -- "$work"
    else
        echo "Lab output retained in $work" >&2
    fi
}
result=1
trap cleanup EXIT
export XDG_RUNTIME_DIR="$work"
# Only the VM tests need Xwayland and the steam-display publication hook.
sed '/^-- Hyprland chooses/,$d' "$overlay/complete/steam_contained.lua" > "$work/init.lua"
echo 'hl.config({ xwayland = { enabled = false } })' >> "$work/init.lua"
OMARCHY_OUTPUT_WIDTH="$width" OMARCHY_OUTPUT_HEIGHT="$height" OMARCHY_REFRESH_MHZ="$mhz" \
    WL_EXERCISE=game timeout 65 ./serve.sh "$work/wayland-0" > "$work/frames" 2>&1 &
server=$!
for _ in {1..100}; do
    if grep -q '^READY' "$work/frames"; then break; fi
    sleep 0.05
done
test -S "$work/wayland-0"
touch "$work/wayland-0.lock"
# Reserve the outer display number, as the private guest supervisor does.
exec 9<>"$work/wayland-0.lock"
flock -n 9
env -i HOME="$work" USER="$USER" PATH=/usr/bin LANG=C.UTF-8 XDG_RUNTIME_DIR="$work" \
    XDG_CONFIG_HOME="$work" WAYLAND_DISPLAY=wayland-0 HYPRLAND_NO_SD_NOTIFY=1 HYPRLAND_NO_SD_VARS=1 \
    HYPRLAND_NO_RT=1 LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe AQ_NO_MODIFIERS=1 \
    HYPRLAND_EGL_NO_MODIFIERS=1 HYPRLAND_EGL_SURFACELESS=1 AQ_NO_KMS_REQUIREMENT=1 HYPRLAND_SHM_DAMAGE=1 \
    MESA_LOADER_DRIVER_OVERRIDE=swrast LP_NUM_THREADS=3 OMARCHY_OUTPUT_WIDTH="$width" OMARCHY_OUTPUT_HEIGHT="$height" \
    OMARCHY_REFRESH_MHZ="$mhz" AQ_WAYLAND_REFRESH_MHZ="$mhz" AQ_WAYLAND_SWAPCHAIN=2 \
    OMDROID_GAME_MODE="${width}x${height}@$hz.000" \
    WAYLAND_DEBUG=1 qemu-aarch64-static -cpu max -L "$guest" \
    -E "LD_LIBRARY_PATH=$overlay/lib:$hypr/mesa/root/usr/lib:$hypr/aquamarine/lib:$guest/usr/lib" \
    -E "LIBGL_DRIVERS_PATH=$hypr/mesa/root/usr/lib/dri" -E "GBM_BACKENDS_PATH=$hypr/mesa/root/usr/lib/gbm" \
    "$hypr/hyprland/bin/Hyprland" --config "$work/init.lua" > "$work/child.log" 2>&1 &
compositor=$!
for _ in {1..500}; do
    if [[ -S "$work/wayland-1" ]]; then break; fi
    kill -0 "$compositor"
    sleep 0.05
done
test -S "$work/wayland-1"
WAYLAND_DISPLAY=wayland-1 timeout 25 foot --config=/dev/null -- /bin/bash --noprofile --norc -c \
    'IFS= read -r line; printf "%s\n" "$line" > "$XDG_RUNTIME_DIR/typed"; sleep 0.2' &
client=$!
for _ in {1..200}; do
    if grep -Eq "\-> wl_keyboard#[0-9]+\.enter" "$work/child.log"; then break; fi
    sleep 0.05
done
grep -Eq "\-> wl_keyboard#[0-9]+\.enter" "$work/child.log"
# Check the same nested output Home's supervisor sees, independently of
# what the outer Wayland server advertised to the compositor.
python3 -B - "$overlay/complete" "$width" "$height" "$hz" <<'PYTHON'
import json
import os
from pathlib import Path
import sys

sys.path.insert(0, sys.argv[1])
import steam_windows

width, height, hz = map(int, sys.argv[2:])
runtime = Path(os.environ["XDG_RUNTIME_DIR"])
sock, = (runtime / "hypr").glob("*/.socket.sock")
os.environ["HYPRLAND_INSTANCE_SIGNATURE"] = sock.parent.name
monitor, = json.loads(steam_windows._request("j/monitors"))
mode = monitor["width"], monitor["height"], monitor["scale"]
rate = monitor["refreshRate"]
print(f"Hyprland monitor {mode[0]}x{mode[1]} scale {mode[2]} at {rate} Hz")
if mode != (width, height, 1) or not abs(rate - hz) <= 0.5:
    raise SystemExit("Unexpected nested display mode")
PYTHON
touch "$work/ready"
wait "$client"
client=
# The game supervisor stops Hyprland while its parent socket is still open.
kill -TERM "$compositor"
status=0
wait "$compositor" || status=$?
compositor=
[[ $status == 0 || $status == 143 ]]
wait "$server"
server=
cat "$work/frames"
grep -m1 -F "mode(1, $width, $height, $mhz)" "$work/child.log"
# Verify the first click at view (550,534) maps into the nested client.
awk -v x="$((width * 550 / 1600))" -v y="$((height / 2))" '
    /-> wl_pointer#[0-9]+[.]motion[(]/ { motion = $0 }
    /-> wl_pointer#[0-9]+[.]button[(]/ {
        print motion
        exit !(motion ~ (", " x "[.]0+, " y "[.]0+[)]"))
    }' "$work/child.log"
for state in 1 0; do
    grep -m1 -E "\-> wl_pointer#[0-9]+\.button\(.*272, $state\)" "$work/child.log"
done
grep -q '^FRAME aquamarine' "$work/frames"
grep -Eq '^PIXELS 1600x1068 varying=[1-9]' "$work/frames"
grep -q '^GAME coordinates and letterbox OK' "$work/frames"
printf 'game-input\n' | cmp - "$work/typed"
grep -q '^GAME surface and thermal listener released' "$work/frames"
echo "PASS ${height}p $hz Hz nested display, scaled frame, input and shutdown"
result=0
