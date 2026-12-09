#!/bin/bash
# Omnihome: recent apps (omamobile.switcher) asks the host about Android apps.
#
#   recents            write ~/.local/share/omnihome/android-recents.json now
#   forget <id>        take that app out of recent apps until it is used again
#   usage-access       show Android's Usage access page, which recent apps needs
#   files-access       show Android's All files access page, which ~/Phone's photos and
#                      downloads need (without it those folders list as empty)
#
# Same mailbox and rules as omnihome-android-open.sh: the request names a verb and at most an id the
# host exported; the host (androidapps/AndroidAppsBridge.kt) acts on nothing else.
set -u
verb=${1:-}
id=${2:-}
case $verb in
  recents|usage-access|files-access) [ -z "$id" ] || exit 2; line="$verb" ;;
  forget) [[ $id =~ ^[a-z0-9][a-z0-9._-]{0,180}$ ]] || exit 2; line="forget $id" ;;
  *) echo "usage: $0 recents | forget <id> | usage-access | files-access" >&2; exit 2 ;;
esac
# A forgotten app also leaves the desktop's own launch log (see omnihome-android-open.sh).
if [ "$verb" = forget ]; then
  log=${OMNIHOME_ANDROID_LAUNCH_LOG:-$HOME/.local/state/omnihome/android-launched}
  [ -f "$log" ] && { grep -v "^$id " "$log" > "$log.tmp"; mv "$log.tmp" "$log"; }
fi
box=${OMNIHOME_ANDROID_MAILBOX:-/tmp/omdroid-host/android-open}
mkdir -p "$box" || exit 1
name=$(date +%s%N)-$$
printf '%s %s\n' "$line" "$(date +%s)" > "$box/.$name.tmp" && mv "$box/.$name.tmp" "$box/$name.req"
