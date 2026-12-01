#!/bin/bash
# Repair missing theme wallpapers and a dangling current/background symlink.
#
# Omarchy 4.6 theme staging ships no backgrounds/, so a fresh or upgraded guest
# can land with an empty theme/backgrounds/ directory and a dangling
# current/background symlink. This copies any missing bundled wallpapers into
# $HOME/.local/state/omarchy/current/theme/backgrounds/ and points a missing or
# dangling current/background symlink at 0-winding-road.webp without touching
# any existing file or resolving background link the owner already chose.
#
# Quiet on success; prints one line to stderr and exits 1 on error.
# Comments in this file avoid apostrophes on purpose (same rule as start.sh).

set -u

src_dir="${OMDROID_BACKGROUNDS_SRC:-/etc/phoshdroid/backgrounds}"
home="${HOME:-/home/omarchy}"
state_current="$home/.local/state/omarchy/current"
bg_dir="$state_current/theme/backgrounds"
bg_link="$state_current/background"
default_bg="$bg_dir/0-winding-road.webp"

err() {
    printf 'omdroid-backgrounds: %s\n' "$1" >&2
    exit 1
}

if [ ! -d "$src_dir" ] || [ ! -r "$src_dir" ]; then
    err "missing source directory $src_dir"
fi

if ! mkdir -p "$bg_dir" 2>/dev/null; then
    err "cannot create $bg_dir"
fi

shopt -s nullglob
for src in "$src_dir"/*; do
    [ -f "$src" ] || continue
    name="${src##*/}"
    dst="$bg_dir/$name"
    if [ -e "$dst" ] || [ -L "$dst" ]; then
        continue
    fi
    tmp="$bg_dir/.${name}.tmp.$$"
    if ! cp -- "$src" "$tmp" 2>/dev/null || ! mv -f -- "$tmp" "$dst" 2>/dev/null; then
        rm -f -- "$tmp" 2>/dev/null
        err "failed to install $name into $bg_dir"
    fi
done

if [ ! -e "$bg_link" ]; then
    if [ ! -f "$default_bg" ]; then
        err "missing default background $default_bg"
    fi
    if ! ln -sfn -- "$default_bg" "$bg_link" 2>/dev/null; then
        err "cannot link $bg_link"
    fi
fi

exit 0
