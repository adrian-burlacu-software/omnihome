#!/bin/bash
# Builds the Omarchy guest rootfs asset for the APK
# (app/src/main/assets/rootfs.bin).
#
# Source: the upstream Omarchy-Android release bundle (MIT), sha256-pinned in
# docs/omarchy/payload-findings.md. Its rootfs.tar.xz is repacked to zstd
# (OMDROID_IMAGE_CODEC=gzip switches back) with this project's overlay applied;
# AssetExtractor picks the decoder from the stream's magic bytes.
#
# Set OMDROID_GRAPHICS_PACKAGE, OMDROID_GRAPHICS_KEY and
# OMDROID_GRAPHICS_FINGERPRINT, then run:
# ./rootfs/package-omarchy-rootfs.sh [--bundle PATH]
# Requires ~6 GB free (staging copy + compressed output).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ASSETS_DIR="$PROJECT_DIR/app/src/main/assets"
OVERLAY_DIR="$SCRIPT_DIR/overlay"
CACHE_DIR="${OMARCHY_PAYLOAD_DIR:-$HOME/omarchy-payload}"
BUNDLE="$CACHE_DIR/omarchy-android-aarch64-0.1.1.bundle.tar"
BUNDLE_SHA256="7e9f1cd67533bc0d3988b5cb3831aef52f1527dd90391d9d868ed9345021cdb2"

# Archive codec and level for the guest image. AssetExtractor picks the decoder
# from the stream's own magic bytes, so a gzip image keeps working (the
# bootstrap stays gzip either way). zstd -19 --long=26 measured 28% smaller than
# gzip -6 and 3x faster to decode here; the 64 MiB window captures 6.9% of the
# 7.4% the maximum window buys while needing ~70 MB to decode instead of ~140 MB
# (docs/omarchy/r10-image-size.md).
IMAGE_CODEC="${OMDROID_IMAGE_CODEC:-zstd}"
ZSTD_LEVEL="${OMDROID_ZSTD_LEVEL:-19}"
ZSTD_EXTRA="${OMDROID_ZSTD_EXTRA:---long=26}"

while [ $# -gt 0 ]; do
    case "$1" in
        --bundle)
            [ $# -ge 2 ] || { echo "ERROR: --bundle needs a path" >&2; exit 2; }
            BUNDLE="$2"
            shift 2
            ;;
        *)
            echo "ERROR: unknown argument: $1" >&2
            echo "usage: $0 [--bundle PATH]" >&2
            exit 2
            ;;
    esac
done
OUTPUT="$ASSETS_DIR/rootfs.bin"

: "${OMDROID_GRAPHICS_PACKAGE:?Set the signed current graphics package path}"
: "${OMDROID_GRAPHICS_KEY:?Set its public signing-key path}"
: "${OMDROID_GRAPHICS_FINGERPRINT:?Set its reviewed public-key fingerprint}"

echo "=== Omarchy rootfs packager ==="

if [ ! -f "$BUNDLE" ]; then
    mkdir -p "$CACHE_DIR"
    echo "Downloading Omarchy release bundle (~1.2 GB)..."
    curl -L --fail --retry 3 \
        "https://github.com/BlackFireAlex/omarchy-android/releases/download/v0.1.1/omarchy-android-aarch64-0.1.1.bundle.tar" \
        -o "$BUNDLE"
fi

actual="$(sha256sum "$BUNDLE" | awk '{print $1}')"
if [ "$actual" != "$BUNDLE_SHA256" ]; then
    echo "ERROR: bundle checksum mismatch:" >&2
    echo "  expected $BUNDLE_SHA256" >&2
    echo "  actual   $actual" >&2
    exit 1
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/omarchy-rootfs.XXXXXX")"
cleanup() {
    # The rootfs contains read-only directories and setuid binaries; make the
    # staging tree writable for the current user before deleting it.
    chmod -R u+rwX "$WORK" 2>/dev/null || true
    rm -rf "$WORK"
}
trap cleanup EXIT

echo "Extracting bundle rootfs.tar.xz..."
tar -xf "$BUNDLE" -C "$WORK" ./rootfs.tar.xz
mkdir -p "$WORK/stage"
xz -dc "$WORK/rootfs.tar.xz" | tar -xf - -C "$WORK/stage"
rm -f "$WORK/rootfs.tar.xz"

# The archive's top-level directory entry is mode 0555 and carries root-only
# paths and setuid binaries. As an unprivileged user, tar cannot write into a
# read-only root and skips some entries, so make the whole tree writable first.
chmod -R u+rwX "$WORK/stage"
chmod 755 "$WORK/stage"

# Fake root (docs/omarchy/launch-contract.md section 7): the broker the host's
# second proot runs (omdroid-rootd.py), the sudo client, the transport every
# broker client imports (omdroid_root.py; the fakeroot shim is the other client)
# and the image-time /usr/local/bin/sudo link. start.sh relinks sudo when it
# starts, so an updated install whose overlay sync only rewrote /etc/phoshdroid
# picks the client up too. Self-contained (it reads only OVERLAY_DIR and WORK),
# so a harness can run it against a scratch stage.
install_root_broker() {
    local file
    for file in omdroid-rootd.py omdroid_root.py sudo; do
        cp -a "$OVERLAY_DIR/etc/phoshdroid/$file" "$WORK/stage/etc/phoshdroid/$file"
        chmod 755 "$WORK/stage/etc/phoshdroid/$file"
    done
    mkdir -p "$WORK/stage/usr/local/bin"
    ln -sfn "/etc/phoshdroid/sudo" "$WORK/stage/usr/local/bin/sudo"
    echo "Installed fake root: /etc/phoshdroid/omdroid-rootd.py omdroid_root.py sudo, /usr/local/bin/sudo -> /etc/phoshdroid/sudo"
}

install_bwrap_shim() {
    # glycin, which gdk-pixbuf uses to decode SVG icons, runs its loader under
    # bwrap. bwrap cannot create user namespaces under proot: it exits 1 with
    # "Can't read /proc/sys/kernel/overflowuid", the icon never loads, and GTK
    # aborts the whole process on its first fatal icon assertion - Brave died
    # opening the save-image dialog this way. Nothing in this sandbox can use
    # bwrap's isolation, so install the shim that discards the flags and execs
    # the payload, and keep the real binary beside it.
    install -Dm755 "$OVERLAY_DIR/etc/phoshdroid/bwrap-shim.sh" "$WORK/stage/etc/phoshdroid/bwrap-shim.sh"
    bash "$OVERLAY_DIR/etc/phoshdroid/complete/omdroid-bwrap.sh" "$WORK/stage"
}

# The signed graphics transaction has already created bin/ and lib/. Merge
# directory contents, otherwise cp nests bin/bin and leaves helpers missing.
# APK-synced copies of package-owned binaries must match the signed payload.
install_native_overlay() {
    local file tree
    for file in lib/libaquamarine.so.15 bin/omdroid-text-focus-cursor.so; do
        if ! cmp -s "$OVERLAY_DIR/etc/phoshdroid/$file" "$WORK/stage/etc/phoshdroid/$file"; then
            echo "ERROR: native overlay differs from signed graphics package: $file" >&2
            return 1
        fi
    done
    for tree in bin lib; do
        cp -a "$OVERLAY_DIR/etc/phoshdroid/$tree/." "$WORK/stage/etc/phoshdroid/$tree/"
    done
}

# Package migrations read the pinned desktop scripts; build them before the
# transaction.
python3 "$SCRIPT_DIR/package-desktop.py" --cache "$CACHE_DIR" --install-to "$WORK/stage"

# Apply the frozen official cohort and the Android graphics package through
# pacman. This replaces the former raw extraction of unregistered compositor
# libraries and makes the new image match the audited runtime.
python3 "$SCRIPT_DIR/upgrade-guest.py" \
    --root "$WORK/stage" \
    --cache "${OMDROID_PACKAGE_CACHE:-$CACHE_DIR/locked-guest-packages}" \
    --graphics-package "$OMDROID_GRAPHICS_PACKAGE" \
    --graphics-key "$OMDROID_GRAPHICS_KEY" \
    --graphics-fingerprint "$OMDROID_GRAPHICS_FINGERPRINT" \
    --manifest-out "$PROJECT_DIR/app/src/main/assets/guest-runtime.properties"
rm -f "$WORK/stage/etc/phoshdroid/guest-packages.txt"

# Existing installs need the same signed cohort as a complete package update;
# replacing desktop.bin alone cannot migrate their system libraries.
python3 "$SCRIPT_DIR/guest-update/bundle.py" \
    --cache "${OMDROID_PACKAGE_CACHE:-$CACHE_DIR/locked-guest-packages}" \
    --output "$WORK/guest-update" \
    --graphics-package "$OMDROID_GRAPHICS_PACKAGE" \
    --graphics-key "$OMDROID_GRAPHICS_KEY" \
    --graphics-fingerprint "$OMDROID_GRAPHICS_FINGERPRINT"
for update_asset in guest-update.bin guest-update.properties; do
    install -m 644 "$WORK/guest-update/$update_asset" "$PROJECT_DIR/app/src/main/assets/$update_asset.new"
    mv "$PROJECT_DIR/app/src/main/assets/$update_asset.new" "$PROJECT_DIR/app/src/main/assets/$update_asset"
done


echo "Applying overlay ..."
mkdir -p "$WORK/stage/etc/phoshdroid"
cp -a "$OVERLAY_DIR/etc/phoshdroid/start.sh" "$WORK/stage/etc/phoshdroid/start.sh"
cp -a "$OVERLAY_DIR/etc/phoshdroid/session-child.sh" "$WORK/stage/etc/phoshdroid/session-child.sh"
cp -a "$OVERLAY_DIR/etc/phoshdroid/omarchy-plugin-index.sh" "$WORK/stage/etc/phoshdroid/omarchy-plugin-index.sh"
cp -a "$OVERLAY_DIR/etc/phoshdroid/omarchy-watch.py" "$WORK/stage/etc/phoshdroid/omarchy-watch.py"
cp -a "$OVERLAY_DIR/etc/phoshdroid/fake-proc" "$WORK/stage/etc/phoshdroid/fake-proc"
# UI mode: the switch reader/installer plus the Omamobile plugin trees it links
# into ~/.config/omarchy/plugins at session start (docs/omarchy/r5-mobile-ui-report.md).
cp -a "$OVERLAY_DIR/etc/phoshdroid/omdroid-ui.sh" "$WORK/stage/etc/phoshdroid/omdroid-ui.sh"
cp -a "$OVERLAY_DIR/etc/phoshdroid/omamobile" "$WORK/stage/etc/phoshdroid/omamobile"
# Fallback wallpapers and startup repair for missing theme backgrounds or a
# dangling current/background symlink.
cp -a "$OVERLAY_DIR/etc/phoshdroid/omdroid-backgrounds.sh" "$WORK/stage/etc/phoshdroid/omdroid-backgrounds.sh"
cp -a "$OVERLAY_DIR/etc/phoshdroid/backgrounds" "$WORK/stage/etc/phoshdroid/backgrounds"
# Fake root for Omarchy's scripts: the broker the host's second proot runs, the
# sudo client and their transport, plus the /usr/local/bin/sudo link.
install_root_broker
# bwrap cannot sandbox anything under proot, and glycin aborts GTK apps when it
# fails; replace it with the flag-discarding shim (install_bwrap_shim).
install_bwrap_shim
# uv is supplied by the signed, locked official package transaction.
# Build tools: the fakeroot shim makepkg calls for packaging (the other client
# of the broker protocol in omdroid_root.py) and the yay shim that installs
# yay-bin on first use (docs/omarchy/r6b-yay-report.md).
cp -a "$OVERLAY_DIR/etc/phoshdroid/fakeroot" "$WORK/stage/etc/phoshdroid/fakeroot"
cp -a "$OVERLAY_DIR/etc/phoshdroid/yay" "$WORK/stage/etc/phoshdroid/yay"
# Hard-link repair for guests an older extractor left without their hard-link
# members (docs/omarchy/r6-sudo-report.md). hardlinks.txt lists them as
# member<TAB>target and must match the image this script builds.
cp -a "$OVERLAY_DIR/etc/phoshdroid/omdroid-repair-links.sh" "$WORK/stage/etc/phoshdroid/omdroid-repair-links.sh"
cp -a "$OVERLAY_DIR/etc/phoshdroid/hardlinks.txt" "$WORK/stage/etc/phoshdroid/hardlinks.txt"
# Current Arch Linux ARM mirror list, installed over the image's stale 2020 copy
# by bin/omdroid-net-prep.py at session start (docs/omarchy/guest-dns.md).
cp -a "$OVERLAY_DIR/etc/phoshdroid/pacman-mirrorlist" "$WORK/stage/etc/phoshdroid/pacman-mirrorlist"
# Omnihome per-vendor Vulkan ICDs (vulkan/README.md); GL for those GPUs is Zink.
if [ -d "$OVERLAY_DIR/etc/phoshdroid/vulkan" ]; then
    cp -a "$OVERLAY_DIR/etc/phoshdroid/vulkan" "$WORK/stage/etc/phoshdroid/vulkan"
fi
# aquamarine with wl_touch (lib/README.md). start.sh puts /etc/phoshdroid/lib first
# in LD_LIBRARY_PATH; the image copy in /opt/omarchy-android/aquamarine stays as is.
install_native_overlay
# Apply signed package updates through pacman on the first guest start, using
# the same payload as an APK update. Keep the package database authoritative.
cp -a "$OVERLAY_DIR/etc/phoshdroid/packages" "$WORK/stage/etc/phoshdroid/packages"
# Per-feature trees (mem, share, complete, audio), each optional; start.sh runs the
# session-start.sh hook of every tree that has one.
for tree in mem share complete audio; do
    if [ -d "$OVERLAY_DIR/etc/phoshdroid/$tree" ]; then
        cp -a "$OVERLAY_DIR/etc/phoshdroid/$tree" "$WORK/stage/etc/phoshdroid/$tree"
    fi
done
bash "$OVERLAY_DIR/etc/phoshdroid/complete/omdroid-uwsm.sh" "$WORK/stage"
# Belt and braces: a host-side test import of an overlay script writes __pycache__.
find "$WORK/stage/etc/phoshdroid" \( -name '__pycache__' -o -name '*.pyc' \) \
    -prune -exec rm -rf {} + 2>/dev/null || true
chmod 755 "$WORK/stage/etc/phoshdroid/start.sh" "$WORK/stage/etc/phoshdroid/session-child.sh" \
    "$WORK/stage/etc/phoshdroid/omarchy-plugin-index.sh" \
    "$WORK/stage/etc/phoshdroid/omarchy-watch.py" \
    "$WORK/stage/etc/phoshdroid/omdroid-ui.sh" \
    "$WORK/stage/etc/phoshdroid/omdroid-backgrounds.sh" \
    "$WORK/stage/etc/phoshdroid/fakeroot" \
    "$WORK/stage/etc/phoshdroid/yay" \
    "$WORK/stage/etc/phoshdroid/omdroid-repair-links.sh"
chmod 644 "$WORK/stage/etc/phoshdroid/bin/omdroid-text-focus-cursor.so"
# The vendored helpers go on the session PATH through /usr/local/bin, so the
# bar and the launcher find them by bare name. The symlinks are image-time; the
# scripts they point at are APK-synced into /etc/phoshdroid every start.
chmod 755 "$WORK/stage/etc/phoshdroid/omamobile/bin"/*
python3 "$SCRIPT_DIR/package-desktop.py" --prepare-overlay "$WORK/stage"
mkdir -p "$WORK/stage/usr/local/bin"
for helper in omamobile-launch omamobile-home omamobile-widget omamobile-browser-setup \
    omamobile-call-watch; do
    ln -sfn "/etc/phoshdroid/omamobile/bin/$helper" "$WORK/stage/usr/local/bin/$helper"
done
# sudo: its image-time link is made by install_root_broker above; start.sh
# relinks it every session so an updated install whose overlay sync only
# rewrote /etc/phoshdroid picks it up too.
# fakeroot and yay: same pattern. /usr/local/bin comes first in the session
# PATH, so the shims win over the real fakeroot that base-devel installs and
# over any /usr/bin/yay the AUR package leaves behind.
ln -sfn "/etc/phoshdroid/fakeroot" "$WORK/stage/usr/local/bin/fakeroot"
ln -sfn "/etc/phoshdroid/yay" "$WORK/stage/usr/local/bin/yay"

# The remaining pmOS-era overlay pieces (pmroot, gschema override, Firefox
# prefs) are Phosh-specific and are deliberately not installed here.

# Prune what no process in the session reads (docs/omarchy/r10-image-size.md).
# The session runs with LC_ALL=C.UTF-8, so no gettext catalog is ever loaded; it
# reads no man/info/doc pages; and Qt apps here install no translator. NEVER add
# usr/include or *.a here: yay builds AUR packages against the headers and static
# libs, and libc_nonshared.a is named by the libc.so linker script.
# OMDROID_PRUNE=0 packs the unpruned tree, which is the baseline the equivalence
# check in docs/omarchy/r10-image-size.md compares against.
if [ "${OMDROID_PRUNE:-1}" = "0" ]; then
    echo "Prune skipped (OMDROID_PRUNE=0)"
else
    echo "Pruning docs, non-English translations and the Python test suite..."
    for prune_dir in usr/share/doc usr/share/man usr/share/info usr/share/gtk-doc usr/share/help; do
        rm -rf "${WORK:?}/stage/$prune_dir"
    done
    # gettext catalogs: keep en*, drop every other language (and their now-empty
    # LC_MESSAGES directories).
    find "$WORK/stage/usr/share/locale" -type f -name '*.mo' \
        ! -path '*/locale/en/*' ! -path '*/locale/en_*/*' -delete 2>/dev/null || true
    find "$WORK/stage/usr/share/locale" -mindepth 2 -type d -empty -delete 2>/dev/null || true
    # Qt's own translations (usr/share/qt6/translations); English is compiled in, the
    # *_en.qm files are kept because they are free.
    find "$WORK/stage/usr/share/qt6/translations" -maxdepth 1 -type f -name '*.qm' \
        ! -name '*_en.qm' -delete 2>/dev/null || true
    # The Python standard library's test suite; nothing imports it.
    rm -rf "$WORK/stage"/usr/lib/python3*/test
fi

# A later `pacman -S` would put the pruned bulk straight back, so the image's
# pacman.conf gets matching NoExtract globs. pacman's globs cannot express
# "everything except en", so a new install skips all catalogs; that is fine
# because nothing in the session reads one (LC_ALL=C.UTF-8). `pacman -Qk` will
# now report the pruned paths as missing (docs/omarchy/r10-image-size.md).
NOEXTRACT="NoExtract   = usr/share/doc/* usr/share/man/* usr/share/info/* usr/share/gtk-doc/* usr/share/help/* usr/share/locale/*/LC_MESSAGES/*.mo usr/share/qt6/translations/*.qm usr/lib/python3*/test/*"
awk -v line="$NOEXTRACT" '
    $0 == "#NoExtract   =" {
        print "# Omdroid image: docs and non-English translations are pruned at packaging"
        print "# time (rootfs/package-omarchy-rootfs.sh); these globs keep a later"
        print "# pacman -S from extracting the bulk again."
        print line
        next
    }
    { print }
' "$WORK/stage/etc/pacman.conf" > "$WORK/stage/etc/pacman.conf.new"
mv "$WORK/stage/etc/pacman.conf.new" "$WORK/stage/etc/pacman.conf"

# Numeric root ownership in every tar header: a plain tar -cf records the
# user and group name of the builder on each of the ~70,000 members, and the
# extractor never applies owners anyway (an Android app cannot chown).
python3 "$SCRIPT_DIR/package-image.py" --root "$WORK/stage" --output "$OUTPUT" \
    --codec "$IMAGE_CODEC" --zstd-level "$ZSTD_LEVEL" --zstd-extra="$ZSTD_EXTRA"
if [ "$IMAGE_CODEC" = "zstd" ]; then TAR_CODEC="--zstd"; else TAR_CODEC="-z"; fi

echo "Wrote $OUTPUT"
ls -lh "$OUTPUT"
sha256sum "$OUTPUT"
echo "Members: $(tar "$TAR_CODEC" -tf "$OUTPUT" | wc -l)"
