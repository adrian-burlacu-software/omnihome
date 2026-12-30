#!/usr/bin/env bash
# Run build.sh first. Exercise the actual ARM64 compositor as Home's Wayland
# client. The private inner display has only a disposable terminal. No Steam.
set -euo pipefail
cd "$(dirname "$0")"
umask 077
ulimit -c 0
guest="$(realpath "${1:?Supply the extracted ARM64 guest directory}")"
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
WL_EXERCISE=game timeout 65 ./serve.sh "$work/wayland-0" > "$work/frames" 2>&1 &
server=$!
for n in {1..100}; do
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
    MESA_LOADER_DRIVER_OVERRIDE=swrast LP_NUM_THREADS=3 OMARCHY_OUTPUT_WIDTH=1280 OMARCHY_OUTPUT_HEIGHT=720 \
    WAYLAND_DEBUG=1 qemu-aarch64-static -cpu max -L "$guest" \
    -E "LD_LIBRARY_PATH=$overlay/lib:$hypr/mesa/root/usr/lib:$hypr/aquamarine/lib:$guest/usr/lib" \
    -E "LIBGL_DRIVERS_PATH=$hypr/mesa/root/usr/lib/dri" -E "GBM_BACKENDS_PATH=$hypr/mesa/root/usr/lib/gbm" \
    "$hypr/hyprland/bin/Hyprland" --config "$work/init.lua" > "$work/child.log" 2>&1 &
compositor=$!
for n in {1..500}; do
    if [[ -S "$work/wayland-1" ]]; then break; fi
    kill -0 "$compositor"
    sleep 0.05
done
test -S "$work/wayland-1"
WAYLAND_DISPLAY=wayland-1 timeout 25 foot --config=/dev/null -- /bin/bash --noprofile --norc -c \
    'IFS= read -r line; printf "%s\n" "$line" > "$XDG_RUNTIME_DIR/typed"; sleep 0.2' &
client=$!
for n in {1..200}; do
    if grep -Eq "\-> wl_keyboard#[0-9]+\.enter" "$work/child.log"; then break; fi
    sleep 0.05
done
grep -Eq "\-> wl_keyboard#[0-9]+\.enter" "$work/child.log"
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
grep -m1 -F 'mode(1, 1280, 720, 60000)' "$work/child.log"
# Verify the first click lands at (440,360) in the nested client.
awk '/-> wl_pointer#[0-9]+[.]motion[(]/ { motion = $0 }
     /-> wl_pointer#[0-9]+[.]button[(]/ { exit !(motion ~ /440[.]0+, 360[.]0+/) }' "$work/child.log"
for state in 1 0; do
    grep -m1 -E "\-> wl_pointer#[0-9]+\.button\(.*272, $state\)" "$work/child.log"
done
grep -q '^FRAME aquamarine' "$work/frames"
grep -Eq '^PIXELS 1600x1068 varying=[1-9]' "$work/frames"
grep -q '^GAME coordinates and letterbox OK' "$work/frames"
printf 'game-input\n' | cmp - "$work/typed"
echo 'PASS 720p nested display, scaled frame, input and shutdown'
result=0
