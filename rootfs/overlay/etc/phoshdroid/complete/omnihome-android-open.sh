#!/bin/bash
# Omnihome: opens an Android app from Omarchy's launcher.
#
# Every Android app the phone can launch has a desktop entry the host wrote,
# ~/.local/share/applications/omnihome-android-<id>.desktop, whose Exec runs this with its <id>.
# The request names only that id; the host (androidapps/AndroidAppsBridge.kt) opens the app it
# exported under that id and nothing else, full screen. Press Back or use Recents to return.
set -u
id=${1:-}
[[ $id =~ ^[a-z0-9][a-z0-9._-]{0,180}$ ]] || { echo "usage: $0 <id>" >&2; exit 2; }
box=${OMNIHOME_ANDROID_MAILBOX:-/tmp/omdroid-host/android-open}
mkdir -p "$box" || exit 1
name=$(date +%s%N)-$$
printf 'open %s %s\n' "$id" "$(date +%s)" > "$box/.$name.tmp" && mv "$box/.$name.tmp" "$box/$name.req"
