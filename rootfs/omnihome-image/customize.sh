#!/bin/bash
# Omnihome's changes to the desktop image.
#
# .github/workflows/desktop-image.yml runs this as root in a chroot of the guest tree: Omdroid's
# published image (the base the release APK ships) with every Omnihome overlay published so far
# already applied. Whatever this script changes becomes the next overlay, rootfs-<versionCode>.tar.zst,
# which phones apply on top of the desktop they have (docs/omarchy/image-updates-formats.md).
#
# It must be idempotent: it runs on a tree that already has every earlier version's changes, and
# only what is new may differ afterwards. So: install with omh_install (which does nothing for a
# package that is there), write files whole rather than appending, and test before you change.
#
# Files to copy in live under files/ beside this script: files/<path> is installed as /<path>.
#
# Environment: OMNIHOME_IMAGE_VERSION (the overlay's versionCode), OMNIHOME_IMAGE_DIR (this
# directory, inside the chroot). /home/omarchy is not the place for changes: the installer never
# overwrites a user's home.
set -euo pipefail
: "${OMNIHOME_IMAGE_VERSION:?}" "${OMNIHOME_IMAGE_DIR:?}"

# pacman with the chroot's quirks handled in a throwaway config, so the image's own
# /etc/pacman.conf is never changed: no mount table for CheckSpace, no Landlock for the sandbox.
omh_pacman() {
    local conf=/tmp/omnihome-pacman.conf
    if [ ! -f "$conf" ]; then
        sed -e 's/^CheckSpace/#CheckSpace/' /etc/pacman.conf > "$conf"
        grep -q '^DisableSandbox' "$conf" || sed -i '/^\[options\]/a DisableSandbox' "$conf"
        pacman --config "$conf" -Sy >&2
    fi
    pacman --config "$conf" "$@"
}

# Install packages, refusing anything that would upgrade a package already in the image. The image
# is one tested set of versions; a partial upgrade is how an Arch system breaks. If this refuses,
# the package needs a newer system than the base: that is a base update, not an overlay.
omh_install() {
    local plan name version
    plan=$(omh_pacman -S --needed --print --print-format '%n %v' "$@")
    while read -r name version; do
        [ -n "$name" ] || continue
        if pacman -Q "$name" >/dev/null 2>&1; then
            echo "omh_install $*: would upgrade $name $(pacman -Q "$name" | cut -d' ' -f2) -> $version (partial upgrade); refusing" >&2
            return 1
        fi
    done <<< "$plan"
    [ -z "$plan" ] || omh_pacman -S --needed --noconfirm "$@"
}

# Copy files/ into the image, keeping their modes.
if [ -d "$OMNIHOME_IMAGE_DIR/files" ]; then
    cp -a --no-preserve=ownership "$OMNIHOME_IMAGE_DIR/files/." /
fi

# ---- Omnihome's changes ------------------------------------------------------------------------

# Which Omnihome image this desktop carries (cat /etc/omnihome/image on the phone).
install -d -m 755 /etc/omnihome
printf 'version=%s\nbase=%s\n' "$OMNIHOME_IMAGE_VERSION" "${OMNIHOME_IMAGE_BASE:-unknown}" > /etc/omnihome/image
chmod 644 /etc/omnihome/image
