#!/bin/bash
# Supervises omdroid-text-focus-cursor.so for one session (docs/omarchy/ime-text-focus.md).
#
# Loads the Hyprland cursor-shape text-focus plugin into the running Hyprland
# instance via hyprctl once its IPC socket appears under $XDG_RUNTIME_DIR/hypr/.
# The plugin watches wp_cursor_shape_v1, cursor surface SHM buffers, and
# XWayland XFixes cursor names, and writes $XDG_RUNTIME_DIR/omdroid-text-focus-cursor
# in the exact same record format as omdroid-text-focus and omdroid-text-focus-a11y.
#
# Lives under /etc/phoshdroid/bin/ so both rootfs/package-omarchy-rootfs.sh and
# app/build.gradle.kts (bin/**) deliver it identically to fresh images and APK
# overlay updates, and GuestOverlay marks every .sh file executable.
#
# Hard disable switch: set OMDROID_TEXT_FOCUS_CURSOR=0 in ~/.config/omdroid/session.env.
set -u

if [ "${OMDROID_TEXT_FOCUS_CURSOR:-1}" = "0" ]; then
    echo "text-focus-cursor: disabled by OMDROID_TEXT_FOCUS_CURSOR=0"
    exit 0
fi

plugin="${OMDROID_TEXT_FOCUS_CURSOR_PLUGIN:-/etc/phoshdroid/bin/omdroid-text-focus-cursor.so}"
runtime="${XDG_RUNTIME_DIR:-/run/user/1000}"
state_file="${OMDROID_TEXT_FOCUS_CURSOR_PATH:-$runtime/omdroid-text-focus-cursor}"
hyprctl="${OMDROID_TEXT_FOCUS_CURSOR_HYPRCTL:-/opt/omarchy-android/hyprland/bin/hyprctl}"
discover_s="${OMDROID_TEXT_FOCUS_CURSOR_DISCOVER_S:-60}"
poll_s="${OMDROID_TEXT_FOCUS_CURSOR_POLL_S:-2}"

if [ ! -f "$plugin" ]; then
    echo "text-focus-cursor: $plugin is missing; plugin not loaded"
    exit 0
fi

if [ ! -x "$hyprctl" ]; then
    hyprctl="$(command -v hyprctl 2>/dev/null || true)"
fi
if [ -z "$hyprctl" ] || [ ! -x "$hyprctl" ]; then
    echo "text-focus-cursor: hyprctl is missing; plugin not loaded"
    exit 0
fi

write_zero() {
    local current="" tmp
    if [ -f "$state_file" ]; then
        current="$(cat "$state_file" 2>/dev/null || true)"
        if [ "$current" = "0" ]; then
            return 0
        fi
    fi
    tmp="${state_file}.tmp.$$"
    if printf '0\n' > "$tmp" 2>/dev/null; then
        mv -f "$tmp" "$state_file" 2>/dev/null || rm -f "$tmp"
    else
        rm -f "$tmp" 2>/dev/null || true
    fi
}

cleanup() {
    write_zero
    echo "text-focus-cursor: supervisor stopped"
    exit 0
}
trap cleanup TERM INT

newest_signature() {
    local hypr_dir="$runtime/hypr" best="" best_mtime=-1 d sock mtime
    [ -d "$hypr_dir" ] || return 1
    for d in "$hypr_dir"/*; do
        [ -d "$d" ] || continue
        sock="$d/.socket.sock"
        [ -S "$sock" ] || continue
        mtime="$(stat -c %Y "$sock" 2>/dev/null || echo 0)"
        if [ "$mtime" -ge "$best_mtime" ]; then
            best_mtime="$mtime"
            best="${d##*/}"
        fi
    done
    [ -n "$best" ] || return 1
    printf '%s\n' "$best"
}

write_zero

# Zero-fork pause via an unlinked O_RDWR FIFO: avoids spawning /usr/bin/sleep
# every poll_s seconds for the lifetime of the session.
wait_fd=""
wait_fifo="$runtime/omdroid-cursor-wait.$$"
if mkfifo "$wait_fifo" 2>/dev/null; then
    if exec {wait_fd}<>"$wait_fifo" 2>/dev/null; then
        rm -f "$wait_fifo"
    else
        rm -f "$wait_fifo"
        wait_fd=""
    fi
fi

pause_s() {
    if [ -n "$wait_fd" ]; then
        read -r -t "$1" -u "$wait_fd" || true
    else
        sleep "$1"
    fi
}

while :; do
    waited=0
    sig=""
    while [ "$waited" -lt "$discover_s" ]; do
        sig="$(newest_signature || true)"
        [ -n "$sig" ] && break
        pause_s 1
        waited=$((waited + 1))
    done

    if [ -z "$sig" ]; then
        echo "text-focus-cursor: no Hyprland IPC socket in $runtime/hypr after ${discover_s} s; stopping"
        write_zero
        exit 0
    fi

    loaded=0
    attempts=0
    while [ "$attempts" -lt 5 ]; do
        list_out="$(HYPRLAND_INSTANCE_SIGNATURE="$sig" "$hyprctl" plugin list 2>&1 || true)"
        case "$list_out" in
            *omdroid-text-focus-cursor*)
                echo "text-focus-cursor: plugin already loaded on $sig"
                loaded=1
                break
                ;;
        esac

        load_out="$(HYPRLAND_INSTANCE_SIGNATURE="$sig" "$hyprctl" plugin load "$plugin" 2>&1)"
        rc=$?
        if [ "$rc" -eq 0 ] && case "$load_out" in *ok*|"" ) true ;; *) false ;; esac; then
            echo "text-focus-cursor: loaded $plugin on $sig"
            loaded=1
            break
        fi

        case "$load_out" in
            *mismatch*|*version*|*ABI*|*denied*|*disabled*|*permission*|*corrupt*)
                echo "text-focus-cursor: fatal load error on $sig: $load_out"
                write_zero
                exit 0
                ;;
        esac

        attempts=$((attempts + 1))
        echo "text-focus-cursor: load attempt $attempts/5 on $sig failed (rc=$rc): $load_out"
        pause_s "$poll_s"
    done

    if [ "$loaded" -ne 1 ]; then
        echo "text-focus-cursor: giving up on $sig after $attempts attempts"
        write_zero
        exit 0
    fi

    sock="$runtime/hypr/$sig/.socket.sock"
    while [ -S "$sock" ]; do
        pause_s "$poll_s"
    done

    echo "text-focus-cursor: Hyprland instance $sig went away; resetting record and watching for restart"
    write_zero
done
