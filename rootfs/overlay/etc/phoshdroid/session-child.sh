#!/bin/bash
# cage's only client. Starts Hyprland with no fixed sleep: fit-x11.py --wait
# resizes cage's X11 window to the X root (each side rounded down to even) and
# returns as soon as that geometry is confirmed, capped at FIT_WAIT seconds (on
# the cap it logs one line and Hyprland starts anyway).
#
# The confirmed size is then handed to Hyprland as OMARCHY_OUTPUT_WIDTH/HEIGHT,
# which is what monitors.lua turns into its mode: the mode is exactly the size
# cage has (never the odd host prediction, which cannot match the even-rounded
# window) and the refresh hint start.sh exported is kept.
#
# GPU fallback (launch-contract section 9): when the host chose a hardware path
# (kgsl, mali or xclipse) itself from the device (OMDROID_GPU_SOURCE=auto) and
# Hyprland dies with an error
# within OMDROID_GPU_FALLBACK_WINDOW seconds (default 15) of starting, the GPU
# driver is the likely cause (a GPU the open driver does not know yet, such as
# an experimental Xclipse or Mali part, or a node that opens but cannot create a
# context). Hyprland is then started
# once more in software mode and a marker is left in the runtime dir so that a
# host retry of the whole session goes straight to software. A user who chose a
# mode in Settings never gets a fallback, and OMDROID_GPU_FALLBACK=0 turns it
# off. Every other case still execs Hyprland, exactly as before.
#
# Runs inside dbus-run-session, with the guest environment already exported.
X=${PHOSHDROID_XDISPLAY:-:0}
rm -f /tmp/omarchy-fit
# Omnihome direct display: no cage and no X root to fit; the display's size comes from the app.
if [ "${OMNIHOME_DISPLAY_PATH:-x11}" = direct ]; then
    PHOSHDROID_FIT_DAEMON=
    FIT_SKIP=1
fi
# Prefer the already-running fit-x11.py daemon (started by start.sh) which
# atomically publishes /tmp/omarchy-fit once cage's window fits, saving a
# full Python 3 cold start on the critical path before Hyprland. Fall back to
# one-shot --wait if no daemon wrote the file within 1.5 s.
fit_ready=0
if [ -n "${PHOSHDROID_FIT_DAEMON:-}" ]; then
    wait_fifo="${XDG_RUNTIME_DIR:-/tmp}/omarchy-fit-wait.$$"
    wait_fd=""
    if mkfifo "$wait_fifo" 2>/dev/null; then
        exec {wait_fd}<>"$wait_fifo"
        rm -f "$wait_fifo"
    fi
    for _ in $(seq 1 30); do
        if [ -s /tmp/omarchy-fit ]; then
            fit_ready=1
            break
        fi
        if [ -n "$wait_fd" ]; then
            read -r -t 0.05 -u "$wait_fd" || true
        else
            sleep 0.05
        fi
    done
    [ -n "$wait_fd" ] && exec {wait_fd}<&-
fi
if [ "$fit_ready" -eq 0 ] && [ -z "${FIT_SKIP:-}" ]; then
    python3 /etc/phoshdroid/fit-x11.py --wait "${FIT_WAIT:-10}" "$X"
fi
if read -r fw fh < /tmp/omarchy-fit; then
    export OMARCHY_OUTPUT_WIDTH=$fw OMARCHY_OUTPUT_HEIGHT=$fh
fi

HYPRLAND=/opt/omarchy-android/hyprland/bin/Hyprland
HYPRLAND_CONFIG=/home/omarchy/.config/hypr/hyprland.lua

# The software block of start.sh, for the one case where this script switches mode.
gpu_software_env() {
    export OMDROID_GPU=software
    export OMARCHY_GPU_MODE=software
    export MESA_LOADER_DRIVER_OVERRIDE=swrast LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe
    unset VK_ICD_FILENAMES FD_KGSL_ENABLE_DMABUF HYPRLAND_ANDROID_DMABUF PAN_I_WANT_A_BROKEN_VULKAN_DRIVER
    # Cap a 90/120 Hz refresh hint to 60 Hz when falling back to llvmpipe.
    if [ "${AQ_WAYLAND_REFRESH_MHZ:-0}" -gt 60000 ] 2>/dev/null; then
        export AQ_WAYLAND_REFRESH_MHZ=60000
        export OMARCHY_REFRESH_MHZ=60000
    fi
}

if [ -n "${OMDROID_GPU:-}" ] && [ "$OMDROID_GPU" != software ] && [ "${OMDROID_GPU_SOURCE:-}" = auto ] \
        && [ "${OMDROID_GPU_FALLBACK:-1}" != 0 ]; then
    stopping=0
    started=$SECONDS
    "$HYPRLAND" --config "$HYPRLAND_CONFIG" &
    hypr=$!
    # cage ends its client with a signal: pass it on, and never mistake it for a crash.
    trap 'stopping=1; kill -TERM "$hypr" 2>/dev/null' TERM INT HUP
    wait "$hypr"
    rc=$?
    while kill -0 "$hypr" 2>/dev/null; do
        wait "$hypr"
        rc=$?
    done
    trap - TERM INT HUP
    ran=$((SECONDS - started))
    if [ "$rc" -eq 0 ] || [ "$stopping" -eq 1 ] || [ "$ran" -ge "${OMDROID_GPU_FALLBACK_WINDOW:-15}" ]; then
        exit "$rc"
    fi
    echo "gpu: Hyprland exited $rc after ${ran}s in $OMDROID_GPU mode; starting it once more in software mode"
    : > "$XDG_RUNTIME_DIR/omdroid-gpu-fallback"
    # Whatever the failed start left behind: its instance dir, and a shell that holds
    # the one-shot launch lock the next Hyprland config takes.
    pkill -x quickshell 2>/dev/null
    pkill -f omarchy-launch-shell 2>/dev/null
    rm -rf "$XDG_RUNTIME_DIR"/hypr/* "$XDG_RUNTIME_DIR/omarchy-shell-launch.lock"
    gpu_software_env
    echo "gpu: mode=software source=auto from=fallback"
fi
exec "$HYPRLAND" --config "$HYPRLAND_CONFIG"
