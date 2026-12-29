#!/bin/bash
# Omnihome: what `omarchy update` runs in the Android desktop (omnihome-update-route.sh routes it
# here), in place of Omarchy's own update, whose snapshots, firmware, boot and service steps
# belong to a booted machine.
#
#   1. System packages from Omarchy's stable channel, through the guest's pacman guard
#      (omnihome-pacman.py): a package whose new version would break the desktop's graphics
#      (Hyprland, aquamarine and Mesa in /opt, the app's own binaries) is held back, with the
#      reason, and the rest is upgraded.
#   2. Omarchy itself (omnihome-omarchy-update.py): a newer release from Omarchy's stable
#      channel, verified against its signed package and patched for Android, is prepared next
#      to the running one; the app swaps it in when the desktop next starts.
#   3. The Omnihome app (omnihome-post-update.sh), which brings new graphics builds with it.
#
# `omarchy update -y` answers pacman's questions itself. `omarchy update --previous` only puts
# back the Omarchy the last live update replaced (on the next start of the desktop).
set -u
if [ "${1:-}" = --previous ]; then
    sudo python3 /etc/phoshdroid/complete/omnihome-omarchy-update.py --previous
    exit $?
fi
noconfirm=()
[ "${1:-}" = -y ] && noconfirm=(--noconfirm)

echo
echo "System packages:"
if ! sudo pacman -Syu "${noconfirm[@]}"; then
    echo "  System packages were not updated (see above); the app update still runs."
fi
sudo python3 /etc/phoshdroid/complete/omnihome-omarchy-update.py
bash /etc/phoshdroid/complete/omnihome-post-update.sh
