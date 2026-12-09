#!/bin/bash
# Omnihome: `folio` while Omarchy's Folio is not installed (its package is not built for Arch
# Linux ARM). Omarchy's scripts call `folio <folder>` to show a folder of images, e.g. Style >
# Install > Background (omarchy-theme-bg-install), which otherwise did nothing. Nautilus opens the
# folder instead; its sidebar has the phone's Camera, Pictures and Download folders
# (omnihome-agents.sh), so a photo can be copied in from there. omnihome-agents.sh links this as
# /usr/local/bin/folio only while no real folio is installed.
set -u
for real in /usr/bin/folio /opt/folio/folio; do
  [ -x "$real" ] && exec "$real" "$@"
done
exec nautilus --new-window "${@:-$HOME/Pictures}"
