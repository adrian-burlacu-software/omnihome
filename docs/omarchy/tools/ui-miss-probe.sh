#!/bin/bash
# ui-miss-probe.sh -- what a cache miss of omdroid-ui.sh costs, and whether it replaces
# files it did not change.
#
# Written for the guest: push it and the scripts to compare, then run it with gx.sh. It
# runs on a build host as well. It never works on the real configuration. OMDROID_ROOT
# points each script at a scratch tree that holds a copy of the few user files the script
# manages and of the omamobile overlay, with links to the read-only system trees. The
# scratch tree is all that is written, and it is removed at the end.
#
#   UI_SCRIPTS="old=/tmp/omdroid-ui.old.sh new=/tmp/omdroid-ui.new.sh" bash ui-miss-probe.sh
#
# For each script: one run to settle the copy, then RUNS forced reruns that have nothing
# to change. One line per script: the forced runs in ms, how many of them replaced
# shell.json and looknfeel.lua (a new inode), and how many "command not found" lines
# they logged.
set -u
SCRIPTS=${UI_SCRIPTS:-current=/etc/phoshdroid/omdroid-ui.sh}
ETC=${UI_ETC:-/etc/phoshdroid}
FROM=${UI_HOME:-${HOME:-/home/omarchy}}
RUNS=${RUNS:-3}
scratch=$(mktemp -d "${TMPDIR:-/tmp}/ui-miss-probe.XXXXXX") || exit 1
cleanup() {
    case "$scratch" in */ui-miss-probe.*) rm -rf "$scratch" ;; esac
}
trap cleanup EXIT

seed=$scratch/seed
to=$seed/home/omarchy
mkdir -p "$to/.config/omarchy" "$to/.config/hypr" "$to/.local/state" "$to/.local/share" \
    "$seed/etc/phoshdroid" "$seed/usr/local/bin" "$seed/usr/share"
copy() { # path under the home
    [ -e "$FROM/$1" ] && cp -a "$FROM/$1" "$to/$1"
}
copy .config/omdroid
copy .config/omarchy/shell.json
copy .config/omarchy/shell.toml
copy .config/omarchy/plugins
copy .config/hypr/looknfeel.lua
copy .local/state/omdroid
copy .local/share/applications
# The session file can start programs; the probe must not.
rm -f "$to/.config/omdroid/session.env"
cp -a "$ETC/omamobile" "$seed/etc/phoshdroid/omamobile"
for tree in omarchy icons pixmaps; do
    [ -e "/usr/share/$tree" ] && ln -s "/usr/share/$tree" "$seed/usr/share/$tree"
done

inode() {
    stat -c %i "$1" 2>/dev/null
}
for item in $SCRIPTS; do
    name=${item%%=*}
    script=${item#*=}
    if [ ! -f "$script" ]; then
        echo "$name: no script at $script"
        continue
    fi
    root=$scratch/$name
    cp -a "$seed" "$root"
    shell_json=$root/home/omarchy/.config/omarchy/shell.json
    look=$root/home/omarchy/.config/hypr/looknfeel.lua
    env OMDROID_ROOT="$root" OMDROID_SESSION_ENV_READ=1 bash "$script" > "$scratch/$name.settle.log" 2>&1
    times=""
    json_replaced=0
    look_replaced=0
    not_found=0
    for ((run = 1; run <= RUNS; run++)); do
        json_before=$(inode "$shell_json")
        look_before=$(inode "$look")
        started=$(date +%s%N)
        env OMDROID_ROOT="$root" OMDROID_SESSION_ENV_READ=1 bash "$script" --force > "$scratch/$name.$run.log" 2>&1
        ended=$(date +%s%N)
        times="$times $(((ended - started) / 1000000))"
        [ "$(inode "$shell_json")" = "$json_before" ] || json_replaced=$((json_replaced + 1))
        [ "$(inode "$look")" = "$look_before" ] || look_replaced=$((look_replaced + 1))
        not_found=$((not_found + $(grep -c 'command not found' "$scratch/$name.$run.log")))
    done
    echo "$name: forced_ms=${times# } shell_json_replaced=$json_replaced/$RUNS looknfeel_replaced=$look_replaced/$RUNS command_not_found=$not_found script=$(sha256sum < "$script" | cut -c1-12)"
done
echo "tools: cmp=$(command -v cmp || echo missing) sha256sum=$(command -v sha256sum || echo missing) jq=$(command -v jq || echo missing)"
