#!/bin/bash
# Omnihome: make `omarchy update` update Omnihome.
#
# Omdroid's guest patch (rootfs/patches/omarchy/0001-android-runtime.patch) makes omarchy-update
# print "Update the Omdroid Android app to update this desktop." and exit under proot: the guest
# desktop and its graphics stack ship tested together in the app. Omnihome keeps that rule and
# turns the dead end into the update itself: the same early exit now runs Omnihome's update
# (omnihome-update.sh): the system packages through the graphics tripwire, then the app.
#
# /usr/share/omarchy is installed by the app (desktop.bin), not by pacman, so start.sh re-applies
# this at every session start; it changes nothing once applied.
set -u
f=${1:-/usr/share/omarchy/bin/omarchy-update}
new='  bash /etc/phoshdroid/complete/omnihome-update.sh "$@"'
# Omdroid's line, and the one earlier Omnihome versions put in its place (app update only).
olds=('  echo "Update the Omdroid Android app to update this desktop."'
      '  echo "Omnihome updates this desktop together with the app."; bash /etc/phoshdroid/complete/omnihome-post-update.sh')
[ -f "$f" ] && [ ! -L "$f" ] || exit 0
old=
for candidate in "${olds[@]}"; do
    grep -qxF "$candidate" "$f" && old=$candidate && break
done
[ -n "$old" ] || exit 0
tmp=$(mktemp "$f.XXXXXX") || exit 0
while IFS= read -r line || [ -n "$line" ]; do
    if [ "$line" = "$old" ]; then printf '%s\n' "$new"; else printf '%s\n' "$line"; fi
done < "$f" > "$tmp" && chmod --reference="$f" "$tmp" && mv "$tmp" "$f" || rm -f "$tmp"
