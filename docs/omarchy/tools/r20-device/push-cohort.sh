#!/bin/bash
# Write the agent runtime cohort into the installed agent guest, in place.
# usage: push-cohort.sh <staging-dir> [package]
set -eu
STAGE=${1:?staging dir}
PKG=${2:-com.phoshdroid.tensorfold}
ADB=${ADB:-/home/phil/Android/Sdk/platform-tools/adb}
SERIAL=${SERIAL:-100.85.66.247:45591}
ROOT=/data/data/$PKG/files/usr/var/lib/proot-distro/installed-rootfs/omarchy

adb_shell() { "$ADB" -s "$SERIAL" shell "$@"; }

# make the target directories (run-as gives the app's uid)
adb_shell "run-as $PKG mkdir -p '$ROOT/usr/share/omdroid'" || true
adb_shell "run-as $PKG mkdir -p '$ROOT/var/lib/pacman/local/omdroid-graphics-runtime-20261202-2-agent1'" || true

push_file() {
  local rel=$1
  "$ADB" -s "$SERIAL" shell "run-as $PKG sh -c 'cat > $ROOT/$rel'" < "$STAGE/$rel"
  echo "pushed $rel"
}

push_file usr/share/omdroid/graphics-runtime.json
push_file usr/share/omdroid/runtime-target
push_file var/lib/pacman/local/omdroid-graphics-runtime-20261202-2-agent1/desc
push_file var/lib/pacman/local/omdroid-graphics-runtime-20261202-2-agent1/files

echo '--- verify ---'
adb_shell "run-as $PKG sha256sum '$ROOT/usr/share/omdroid/graphics-runtime.json'"
adb_shell "run-as $PKG cat '$ROOT/usr/share/omdroid/runtime-target'"
adb_shell "run-as $PKG cat '$ROOT/var/lib/pacman/local/omdroid-graphics-runtime-20261202-2-agent1/desc' | head -6"
