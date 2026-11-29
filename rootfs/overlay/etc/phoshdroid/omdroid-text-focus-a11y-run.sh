#!/bin/bash
# Supervises omdroid-text-focus-a11y for one session (docs/omarchy/ime-text-focus-host.md).
#
# The watcher subscribes to org.a11y.atspi.Event.Object StateChanged/focused on
# the accessibility bus and writes $XDG_RUNTIME_DIR/omdroid-text-focus-a11y, the
# OS-wide half of the text-focus state the Android host reads: GTK3/GTK4, Qt,
# Chromium and Electron publish focus there whatever their display backend, so
# XWayland applications are covered where the Wayland sensor cannot see them.
#
# It must run inside the session bus: the accessibility bus is reached through
# org.a11y.Bus on that bus. start.sh starts it from the dbus-run-session command
# line, before cage execs, so it is up before any application starts.
#
# Watcher exit codes (see the source):
#   0  asked to stop                          -> stop supervising
#   3  registry refused the event listener    -> stop, the watcher logged why
#   7  another instance holds the session lock-> stop, that copy is the watcher
#   2  no accessibility bus                   -> retry, the bus may still come up
#   4  the accessibility bus went away        -> retry, a new bus is activated
set -u

binary=/etc/phoshdroid/bin/omdroid-text-focus-a11y

if [ ! -f "$binary" ]; then
    echo "text-focus-a11y: $binary is missing; watcher not started"
    exit 0
fi

# The APK overlay sync marks .sh and .py files executable and leaves the binary
# at 644, while the packed image ships it 755. chmod is a no-op in the image.
[ -x "$binary" ] || chmod 755 "$binary" 2>/dev/null

while :; do
    "$binary"
    rc=$?
    case "$rc" in
        0|3|7)
            echo "text-focus-a11y: watcher stopped (rc=$rc)"
            exit 0
            ;;
        *)
            echo "text-focus-a11y: watcher exited rc=$rc; restarting in 2 s"
            sleep 2
            ;;
    esac
done
