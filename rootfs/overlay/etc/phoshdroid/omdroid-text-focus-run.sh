#!/bin/bash
# Supervises omdroid-text-focus for one session (docs/omarchy/ime-text-focus.md).
#
# The sensor binds zwp_input_method_manager_v2 on the session compositor and
# writes $XDG_RUNTIME_DIR/omdroid-text-focus, the state file the Android host
# reads to summon and dismiss the keyboard. It is a passive observer: it never
# grabs the keyboard, so typing is untouched.
#
# It also finds its own compositor: WAYLAND_DISPLAY in this session names a
# socket that does not exist (cage owns wayland-0, Hyprland takes wayland-1), so
# the sensor probes every wayland-* socket and keeps the one that offers the
# protocol. This loop therefore holds no display name and waits for nothing:
# start.sh starts it before cage, and the sensor covers the startup window
# itself.
#
# Sensor exit codes (see the source):
#   0  asked to stop                        -> stop supervising
#   3  compositor without the protocol      -> stop, the sensor logged why
#   5  another input method holds the seat  -> stop, the sensor logged why
#   6  no compositor offering the protocol  -> stop, the sensor logged why
#   2  display not reachable yet            -> retry
#   4  display connection lost              -> retry
set -u

binary=/etc/phoshdroid/bin/omdroid-text-focus

if [ ! -f "$binary" ]; then
    echo "text-focus: $binary is missing; sensor not started"
    exit 0
fi

# The APK overlay sync marks .sh and .py files executable and leaves the binary
# at 644, while the packed image ships it 755. chmod is a no-op in the image.
[ -x "$binary" ] || chmod 755 "$binary" 2>/dev/null

while :; do
    "$binary"
    rc=$?
    case "$rc" in
        0|3|5|6)
            echo "text-focus: sensor stopped (rc=$rc)"
            exit 0
            ;;
        *)
            echo "text-focus: sensor exited rc=$rc; restarting in 2 s"
            sleep 2
            ;;
    esac
done
