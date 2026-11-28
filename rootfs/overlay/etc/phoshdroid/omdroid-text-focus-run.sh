#!/bin/bash
# Supervises omdroid-text-focus for one session (docs/omarchy/ime-text-focus.md).
#
# The sensor binds zwp_input_method_manager_v2 on the session compositor and
# writes $XDG_RUNTIME_DIR/omdroid-text-focus, the state file the Android host
# reads to summon and dismiss the keyboard. It is a passive observer: it never
# grabs the keyboard, so typing is untouched.
#
# Started by start.sh in the background before cage execs, so it must not block
# the session: it waits for the Wayland socket itself.
#
# Sensor exit codes (see the source):
#   0  asked to stop                  -> stop supervising
#   3  compositor lacks the protocol  -> stop supervising, log once
#   5  another IME holds the seat     -> stop supervising, log once
#   2  no display yet                 -> retry
#   4  display connection lost        -> retry
set -u

runtime="${XDG_RUNTIME_DIR:?XDG_RUNTIME_DIR is not set}"
display_name="${WAYLAND_DISPLAY:-wayland-omarchy}"
socket="$runtime/$display_name"
binary=/etc/phoshdroid/bin/omdroid-text-focus

if [ ! -f "$binary" ]; then
    echo "text-focus: $binary is missing; sensor not started"
    exit 0
fi

# The APK overlay sync marks .sh and .py files executable and leaves the binary
# at 644, while the packed image ships it 755. chmod is a no-op in the image.
[ -x "$binary" ] || chmod 755 "$binary" 2>/dev/null

waiting=
while :; do
    if [ ! -S "$socket" ]; then
        if [ -z "$waiting" ]; then
            echo "text-focus: waiting for $socket"
            waiting=1
        fi
        sleep 0.25
        continue
    fi
    waiting=

    "$binary"
    rc=$?
    case "$rc" in
        0)
            echo "text-focus: sensor exited cleanly; not restarting"
            exit 0
            ;;
        3)
            echo "text-focus: compositor does not offer zwp_input_method_manager_v2; sensor disabled"
            exit 0
            ;;
        5)
            echo "text-focus: another input method holds the seat; sensor disabled"
            exit 0
            ;;
        *)
            echo "text-focus: sensor exited rc=$rc; restarting in 2 s"
            sleep 2
            ;;
    esac
done
