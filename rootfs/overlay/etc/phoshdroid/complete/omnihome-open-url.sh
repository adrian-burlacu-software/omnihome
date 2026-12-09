#!/bin/bash
# Omnihome: open a web link in Android's browser.
#
#   omnihome-open-url.sh <http(s)-link>
#
# The desktop's default browser while OMNIHOME_LINKS_IN_ANDROID is on (omnihome-agents.sh
# registers omnihome-android-browser.desktop): links from desktop apps, and sign-in pages such as
# Claude Code's, open in Android's browser, where the Android keyboard and voice typing work. The
# guest shares the phone's network, so a link to a server on localhost here opens there too.
#
# Same mailbox as omnihome-android-open.sh; the host (androidapps/AndroidAppsBridge.kt) opens only
# an http or https link with a host, one line, at most 3000 characters.
set -u
url=${1:-}
case $url in
  file://*) exit 2 ;;
esac
if [[ ! $url =~ ^[Hh][Tt][Tt][Pp][Ss]?://[^[:space:][:cntrl:]]+$ ]] || (( ${#url} > 3000 )); then
  echo "usage: $0 <http or https link>" >&2
  exit 2
fi
box=${OMNIHOME_ANDROID_MAILBOX:-/tmp/omdroid-host/android-open}
mkdir -p "$box" || exit 1
name=$(date +%s%N)-$$
printf 'url %s %s\n' "$url" "$(date +%s)" > "$box/.$name.tmp" && mv "$box/.$name.tmp" "$box/$name.req"
