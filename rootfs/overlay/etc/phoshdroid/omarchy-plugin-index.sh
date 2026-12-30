#!/bin/bash
# Build the plugin index that Quickshell's PluginRegistry reads under proot.
#
# In proot mode (OMARCHY_PROOT=1) the registry does not run its own manifest
# scanner: a QML Process-based scan returns an empty stream under proot, so it
# reads $XDG_RUNTIME_DIR/omarchy-plugin-scan.txt instead. Upstream
# omarchy-launch-shell builds that file, but only inside
# `if [[ $(uname -r) == *PRoot* ]]`. This guest runs proot-distro, whose kernel
# release is the Android one (6.6.x-android15), so the test never matches: the
# index is never written, the registry loads zero plugins, the bar draws its
# background with no widgets, and the background plugin never draws the
# wallpaper. Building the index here, before Hyprland and the shell start, makes
# the shell come up complete and keeps the index valid for shell restarts.
#
# Format expected by PluginRegistry.parseScanOutput (same as upstream):
#   ===firstparty::<source dir>===
#   <raw manifest.json>
#   === EOM ===
# Bash built-ins plus cat/read only, no subprocess scanning.
set -u
runtime="${XDG_RUNTIME_DIR:-/run/user/$UID}"
omarchy_path="${OMARCHY_PATH:-/usr/share/omarchy}"
guest_home="${HOME:-/home/omarchy}"
framed=0
[[ -f $omarchy_path/omdroid-platform ]] && framed=1
output="$runtime/omarchy-plugin-scan.txt"
temporary="${output}.new"

mkdir -p "$runtime"
: > "$temporary"

emit_manifest() {
  local kind="$1" manifest="$2" sub line
  local -a lines=()
  case ${manifest##*/} in
    manifest.json) sub=${manifest%/manifest.json} ;;
    *) sub=${manifest%/*} ;;
  esac
  if [[ $framed == 1 ]]; then
    # Length framing is required by 4.6: a third-party manifest must not be
    # able to inject a new first-party header into the index stream.
    [[ $sub != *$'\n'* ]] || return
    mapfile -t lines < "$manifest"
    printf '===%s::%d::%s===\n' "$kind" "${#lines[@]}" "$sub"
    if (( ${#lines[@]} )); then printf '%s\n' "${lines[@]}"; fi
    printf '=== EOM ===\n'
    return
  fi
  printf '===%s::%s===\n' "$kind" "$sub"
  while IFS= read -r line || [[ -n $line ]]; do
    printf '%s\n' "$line"
  done < "$manifest"
  printf '\n=== EOM ===\n'
}

shopt -s nullglob
# The mobile UI lays out its own dock and app drawer (omamobile.launcher).
# Omarchy's floating-workspace dock is a service plugin that draws a second
# app grid over it, so leave it out of the index in mobile mode.
ui_mode=$(cat "$guest_home/.config/omdroid/ui" 2>/dev/null || echo mobile)
mobile_ui=0
[[ $ui_mode == mobile ]] && mobile_ui=1
plugin_root="$omarchy_path/shell/plugins"
manifests=(
  "$plugin_root"/*/manifest.json
  "$plugin_root"/*/*/manifest.json
  "$plugin_root"/*/*/*.manifest.json
)
{
  for manifest in "${manifests[@]}"; do
    if [[ $mobile_ui == 1 && $manifest == "$plugin_root/dock/manifest.json" ]]; then
      continue
    fi
    # Remote-session probes (Sunshine/Wayvnc via bash+id+pgrep) have no daemon
    # under PRoot and burn shell CPU on window events. Set OMDROID_REMOTE_SESSION=1
    # in session.env to keep it indexed.
    if [[ ${OMARCHY_PROOT:-0} == 1 && ${OMDROID_REMOTE_SESSION:-0} != 1 && $manifest == "$plugin_root/services/remote-session/manifest.json" ]]; then
      continue
    fi
    # The pinned 4.6 payload carries its Android adapters in the original
    # first-party directories, as the new registry's trust checks require.
    if [[ $framed == 1 ]]; then
      emit_manifest firstparty "$manifest"
      continue
    fi
    emit_manifest firstparty "$manifest"
  done

  for sub in "$guest_home/.config/omarchy/plugins"/*/; do
    [[ -f $sub/manifest.json ]] || continue
    emit_manifest thirdparty "${sub%/}/manifest.json"
  done
} > "$temporary"

mv -f -- "$temporary" "$output"
