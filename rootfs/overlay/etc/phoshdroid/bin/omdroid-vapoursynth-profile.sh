#!/bin/bash
# Avoid importing Python and VapourSynth in every login shell merely to find
# VSScript. The pinned image provides this stable, package-owned library link.
# An optional root prefix lets the image packager use the same migration.
set -euo pipefail

root=${1:-}
profile="$root/etc/profile.d/vapoursynth.sh"
library="$root/usr/lib/libvapoursynth-script.so"

[[ -f "$profile" && ! -L "$profile" && -r "$library" ]] || exit 0
# Only migrate the known package hook. Keep custom or newer package profiles.
[[ $(< "$profile") == 'export VSSCRIPT_PATH=$(vapoursynth get-vsscript)' ]] || exit 0

temporary=$(mktemp "$profile.omdroid.XXXXXX")
trap 'rm -f -- "$temporary"' EXIT
printf '%s\n' \
    '# Omdroid: discover no libraries until an application uses VapourSynth.' \
    ': "${VSSCRIPT_PATH:=/usr/lib/libvapoursynth-script.so}"' \
    'export VSSCRIPT_PATH' > "$temporary"
chmod --reference="$profile" "$temporary"
mv -f -- "$temporary" "$profile"
echo "vapoursynth: login profile uses the packaged library link"
