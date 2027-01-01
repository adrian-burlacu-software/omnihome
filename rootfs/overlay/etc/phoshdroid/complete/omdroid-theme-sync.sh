#!/bin/bash
# Apply a theme requested by Omdroid Home (~/.config/omdroid/theme).
#
# Modes:
#   --headless  called from start.sh before Hyprland boots (stages colors, templates,
#               icons and background via OMARCHY_THEME_HEADLESS=1 omarchy-theme-set)
#   --live      called from omarchy-watch.py while Desktop is running (live retint)
#
# Tracks the exact request token in ~/.local/state/omdroid/theme-synced so a theme
# selected later inside Omarchy Desktop is never reverted by a stale host file.
# Comments in this file avoid apostrophes on purpose (same rule as start.sh).

set -u

mode="headless"
case "${1:-}" in
    --headless) mode="headless" ;;
    --live) mode="live" ;;
    "") ;;
    *) printf 'omdroid-theme-sync: unknown option %s\n' "$1" >&2; exit 2 ;;
esac

home="${HOME:-/home/omarchy}"
omarchy_path="${OMARCHY_PATH:-/usr/share/omarchy}"
request_file="${OMDROID_THEME_REQUEST:-$home/.config/omdroid/theme}"
applied_file="${OMDROID_THEME_APPLIED:-$home/.local/state/omdroid/theme-synced}"
current_name_file="${OMDROID_THEME_CURRENT:-$home/.local/state/omarchy/current/theme.name}"
bg_link="${OMDROID_THEME_BG_LINK:-$home/.local/state/omarchy/current/background}"
bg_repair="${OMDROID_BACKGROUNDS_SCRIPT:-/etc/phoshdroid/omdroid-backgrounds.sh}"
theme_set_cmd="${OMDROID_THEME_SET_CMD:-$omarchy_path/bin/omarchy-theme-set}"

[ -f "$request_file" ] || exit 0

raw_token="$(tr -d '\r' < "$request_file" 2>/dev/null | head -n 1)"
raw_token="${raw_token#"${raw_token%%[![:space:]]*}"}"
raw_token="${raw_token%"${raw_token##*[![:space:]]}"}"
[ -n "$raw_token" ] || exit 0

if [ -f "$applied_file" ]; then
    applied_token="$(tr -d '\r' < "$applied_file" 2>/dev/null | head -n 1)"
    if [ "$applied_token" = "$raw_token" ]; then
        exit 0
    fi
fi

slug="${raw_token%%[[:space:]]*}"
if ! [[ "$slug" =~ ^[a-z0-9]+(-[a-z0-9]+)*$ ]]; then
    printf 'omdroid-theme-sync: ignoring invalid theme slug %s\n' "$slug" >&2
    exit 1
fi

if [ ! -d "$omarchy_path/themes/$slug" ] && [ ! -d "$home/.config/omarchy/themes/$slug" ]; then
    printf 'omdroid-theme-sync: theme %s not installed\n' "$slug" >&2
    exit 1
fi

current_slug=""
if [ -f "$current_name_file" ]; then
    current_slug="$(tr -d '\r' < "$current_name_file" 2>/dev/null | head -n 1 | tr '[:upper:] ' '[:lower:]-')"
fi

rc=0
if [ "$current_slug" != "$slug" ]; then
    if [ ! -x "$theme_set_cmd" ]; then
        printf 'omdroid-theme-sync: missing %s\n' "$theme_set_cmd" >&2
        exit 1
    fi
    if [ "$mode" = "headless" ]; then
        OMARCHY_THEME_HEADLESS=1 "$theme_set_cmd" "$slug" || rc=$?
    else
        "$theme_set_cmd" "$slug" || rc=$?
    fi
fi

# Ensure current/background never stays dangling after a theme switch.
if [ "$rc" -eq 0 ] && [ ! -e "$bg_link" ] && [ -f "$bg_repair" ]; then
    bash "$bg_repair" || true
fi

if [ "$rc" -eq 0 ]; then
    mkdir -p "$(dirname "$applied_file")" 2>/dev/null || true
    tmp="${applied_file}.tmp.$$"
    if printf '%s\n' "$raw_token" > "$tmp" 2>/dev/null; then
        mv -f -- "$tmp" "$applied_file" 2>/dev/null || rm -f -- "$tmp" 2>/dev/null
    fi
fi

exit "$rc"
