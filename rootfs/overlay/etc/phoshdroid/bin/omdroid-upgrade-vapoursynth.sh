#!/bin/bash
# Install the official package once, retaining its files and pacman metadata.
# An optional root prefix permits verification against an isolated fixture.
set -euo pipefail

root=${1:-/}
version=81-1
package="$root/etc/phoshdroid/packages/vapoursynth-$version-aarch64.pkg.tar.xz"
sha256=ed98272865ca1f0e23f4c175e19d74fc98bad9bf936fcdf3d3fd2a31e6b5fee6

# No subprocesses on normal starts after this package has been installed.
[[ -f "$root/var/lib/pacman/local/vapoursynth-$version/desc" ]] && exit 0
installed=$(pacman --root "$root" --arch aarch64 -Q vapoursynth 2>/dev/null) || exit 0
# Respect removal and newer versions installed by the user.
[[ $(vercmp "${installed#vapoursynth }" "$version") -lt 0 ]] || exit 0
printf '%s  %s\n' "$sha256" "$package" | sha256sum --check --status

# The host starts the fake-root broker either eagerly or lazily on first sudo
# (when the watcher file is present). Only wait if no watcher is advertising.
for ((attempt=0; attempt<50; attempt++)); do
    [[ -S "$root/tmp/omdroid-root/sock" || -f "$root/tmp/omdroid-root/watcher" ]] && break
    sleep 0.1
done
[[ -S "$root/tmp/omdroid-root/sock" || -f "$root/tmp/omdroid-root/watcher" ]] || { echo "vapoursynth: root broker unavailable" >&2; exit 1; }
"$root/etc/phoshdroid/sudo" pacman --root "$root" --arch aarch64 -U --needed --noconfirm "$package"
