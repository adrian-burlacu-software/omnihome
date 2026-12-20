#!/bin/bash
# Omnihome: supervises the typing helper (omnihome-typer.py) for one session. start.sh starts this
# in the background; the helper waits for typing and finds Hyprland's display by itself.
set -u
while :; do
    python3 /etc/phoshdroid/complete/omnihome-typer.py
    # 3: another helper already serves this session.
    [ $? = 3 ] && exit 0
    sleep 2
done
