#!/bin/bash
# Omdroid completeness hook (R11 S4): Omarchy features that mean nothing, or fail
# silently, under proot and Android. Run by start.sh once per session, after
# session.env, as a plain bash script (not sourced). Returns in well under a second.
#
# Parts, each with its own switch in ~/.config/omdroid/session.env:
#   OMDROID_COMPLETE=0         turns every part off (restores what this hook changed)
#   OMDROID_COMPLETE_POWER=0   Logout, Reboot, Shutdown, Suspend and Lock keep Omarchy's own
#                              scripts (which fail silently here: no systemd, no uwsm)
#   OMDROID_COMPLETE_IDLE=guest  keep Omarchy's idle screensaver and idle lock on (default
#                              android: Android owns the screen timeout and the lock)
#   OMDROID_COMPLETE_MENU=0    leave the System menu as Omarchy ships it
#   OMDROID_COMPLETE_TERMINAL=0  no xdg-terminal-exec shim (the image has none, so every
#                              script that opens a terminal through it fails)
#   OMDROID_COMPLETE_TERMINAL_QUERY=0  keep the image's omarchy-default-terminal link
#                              (in Omarchy 4.6.0-rc1 bare palette queries fall back to
#                              xdg-terminal-exec --print-id and launch foot)
#   OMDROID_COMPLETE_EDITOR=0  keep Omarchy default editor (nvim, which the image lacks)
#   OMDROID_COMPLETE_BANNERS=0 keep Hyprland start-up warning banners
#   OMDROID_COMPLETE_CLIPBOARD=0  no clipboard bridge between the guest Wayland
#                              clipboard and the X display Android talks to
#   OMDROID_COMPLETE_BROWSER=0 keep the image's brave launcher (which aborts here: the
#                              sandbox helper cannot be root-owned 4755 inside proot)
#   OMDROID_CHROMIUM_WAYLAND=1 run Chromium as a Wayland client so its text fields reach
#                              the session's text-focus sensor (a rendering change: off)
#   OMDROID_COMPLETE_AGENTS=0 keep the bundled agent panel's PRoot suppression and
#                              original launchers (Codex execution consent is separate)
# Every change is key-level and reversible; the state lives in ~/.local/state/omdroid/complete.
D=${OMDROID_COMPLETE_DIR:-/etc/phoshdroid/complete}
BIN=${OMDROID_COMPLETE_BIN:-/usr/local/bin}
USRBIN=${OMDROID_COMPLETE_USRBIN:-/usr/bin}
OMARCHY_BIN=${OMDROID_COMPLETE_OMARCHY_BIN:-/usr/share/omarchy/bin}
STATE=$HOME/.local/state/omdroid/complete
LOG=${OMDROID_COMPLETE_LOG:-/tmp/omdroid-complete.log}
: > "$LOG" 2> /dev/null || LOG=/dev/null
# Keep both logs without creating a pipeline for every status line under proot.
say() {
    printf 'complete: %s\n' "$*"
    printf 'complete: %s\n' "$*" >> "$LOG"
}

# Persistent setup is skipped only after its files and inputs were verified.
# Clipboard lifecycle remains per-session even when setup is cached.
python3 "$D/setup-cache.py" complete "$D/setup.sh" || say "setup incomplete; will retry next session"
clipboard=${OMDROID_COMPLETE_CLIPBOARD:-1}
[ "${OMDROID_COMPLETE:-1}" = 0 ] && clipboard=0

# --- clipboard bridge ---------------------------------------------------------------
# Under cage the Wayland clipboard and the X display Termux:X11 serves are separate
# worlds: wl-copy then wl-paste works inside Hyprland, while an X client on :0 reads
# CLIPBOARD owner=0x0. Android only ever talks to the X side (Xlorie forwards the X
# selection owner's text to Android, and takes the selection itself when Android
# copies), so without this nothing reaches Android in either direction.
# omdroid-clipboard.py owns CLIPBOARD on :0 for text copied in the guest and copies
# back whatever someone else puts there. Text only, 1 MiB cap, no images.
cb_pid=$STATE/clipboard.pid
cb_cmd=${OMDROID_COMPLETE_CLIPBOARD_CMD:-$D/omdroid-clipboard.py}
stop_bridge() {
    local old p pid
    local -a process_args=()
    if [ -f "$cb_pid" ]; then
        IFS= read -r old < "$cb_pid"
        # The pid could have been reused since the file was written, so the command
        # line must still name this bridge as its script before anything is signalled.
        # Read NUL-separated arguments in-process: forking tr for every /proc entry
        # is expensive under proot and also loses argument boundaries and spaces.
        if [[ $old =~ ^[0-9]+$ ]] &&
            mapfile -d '' -t -n 2 process_args 2>/dev/null < "/proc/$old/cmdline" &&
            [[ ${process_args[1]:-} == "$cb_cmd" ]]; then
            kill "$old" 2> /dev/null
        fi
        rm -f "$cb_pid"
    fi
    # Backstop for an instance left without a pid file. Only a python interpreter
    # whose second argument is this very script counts: a looser match also hits
    # any wrapper (proot, bash -c) whose command line merely carries the text, and
    # that kills the caller.
    for p in /proc/[0-9]*; do
        pid=${p#/proc/}
        [ "$pid" = "$$" ] && continue
        mapfile -d '' -t -n 2 process_args 2>/dev/null < "$p/cmdline" || continue
        case "${process_args[0]##*/}" in python3*) ;; *) continue ;; esac
        [[ ${process_args[1]:-} == "$cb_cmd" ]] && kill "$pid" 2> /dev/null
    done
}
if [ "$clipboard" != 0 ]; then
    stop_bridge
    nohup "$cb_cmd" >> "$LOG" 2>&1 < /dev/null &
    clipboard_pid=$!
    printf '%s\n' "$clipboard_pid" > "$cb_pid"
    say "clipboard: bridge started (pid $clipboard_pid)"
else
    stop_bridge
    say "clipboard: bridge off (switch)"
fi


# A normal Foot window still opens its own shell. This entry deliberately borrows
# the service-owned terminal and detaches when its window closes.
apps="$HOME/.local/share/applications"
mkdir -p "$apps"
cat > "$apps/omdroid-phone-terminal.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Phone Terminal
Comment=Attach to the running Omdroid shell
Exec=foot -T "Phone Terminal" python3 /etc/phoshdroid/complete/workspace-pty.py --attach
Icon=utilities-terminal
Categories=System;TerminalEmulator;
DESKTOP

cat > "$apps/omdroid-follow-agent.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Follow Agent
Comment=Read the current Agent run and keep approvals on the phone
Exec=foot -T "Follow Agent" python3 /etc/phoshdroid/complete/follow-agent.py
Icon=utilities-terminal
Categories=System;Utility;
DESKTOP

exit 0
