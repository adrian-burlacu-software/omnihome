#!/bin/bash
# Omnihome: `omarchy update` also updates the Android app, so there is one place to say "update".
#
# Linked by start.sh as ~/.config/omarchy/hooks/post-update.d/90-omnihome-app, which
# `omarchy update` runs (through omarchy-hook) after the guest's own packages are updated.
#
# Asks the Android side (update/AppUpdateWatcher.kt) to check the Omnihome GitHub releases,
# download a newer APK, verify its checksum and signing key, and install it, then prints the
# host's progress here. The request carries no URL and no file: the host only installs its own,
# identically signed releases. Installing replaces the app, so the desktop closes at the end;
# Android posts a notification that reopens it.
#
# Off with OMNIHOME_APP_UPDATE=0 in ~/.config/omdroid/session.env.
set -u
[ "${OMNIHOME_APP_UPDATE:-1}" = 0 ] && exit 0

box=${OMNIHOME_UPDATE_MAILBOX:-/tmp/omdroid-host/app-update}
mkdir -p "$box" 2>/dev/null || exit 0
status=$box/status
rm -f "$status"

name=$(date +%s)-$$
printf 'install %s\n' "$(date +%s)" > "$box/.$name.tmp" && mv "$box/.$name.tmp" "$box/$name.req" || exit 0

echo
echo "Omnihome app: checking for an update…"
last=""
quiet=0
# Downloads are large (about 1 GB): wait as long as progress keeps coming, give up after
# OMNIHOME_UPDATE_STALL seconds without any new status line.
stall=${OMNIHOME_UPDATE_STALL:-180}
while :; do
    line=$(cat "$status" 2>/dev/null)
    if [ -n "$line" ] && [ "$line" != "$last" ]; then
        last=$line
        quiet=0
        state=${line%% *}
        message=${line#* }
        message=${message#* }
        echo "  $message"
        case "$state" in
            current|error|needs-permission) exit 0 ;;
            needs-confirmation|installing)
                echo "  The desktop will close while Android replaces the app."
                exit 0
                ;;
        esac
    fi
    sleep 1
    quiet=$((quiet + 1))
    if [ "$quiet" -ge "$stall" ]; then
        echo "  No answer from the Android side; skipped (the app updates on the next omarchy update)."
        exit 0
    fi
done
