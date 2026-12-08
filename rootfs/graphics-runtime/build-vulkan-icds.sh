#!/bin/bash
# Build Omnihome's per-vendor Vulkan ICDs natively on aarch64, inside an Arch Linux ARM root that
# uses the guest's own frozen package snapshot (see .github/workflows/gpu-drivers.yml).
#
#   build-vulkan-icds.sh <panvk|radv-xclipse> <work-dir> <out-dir>
#
# Sources are the pins in sources.json. The output directory receives, per component,
#   <component>/<library>.so, <component>/<manifest>.json, <component>/BUILDINFO.json
# with the manifest's library_path already pointing at /etc/phoshdroid/vulkan/<component>/,
# where the APK's guest overlay installs it. GL for these GPUs is Zink in the main Mesa root;
# these are Vulkan-only builds.
#
# The build refuses to finish unless the library is an aarch64 glibc ELF that needs nothing newer
# than the guest's glibc, and every shared library it links resolves to a package of the guest's
# lock (rootfs/guest-packages.lock.json), so it loads in the guest exactly as built here.
set -euo pipefail
component=$1
work=$(realpath -m "$2")
out=$(realpath -m "$3")
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
jobs=${JOBS:-$(nproc)}
mkdir -p "$work" "$out"

spec() { python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["components"][sys.argv[2]][sys.argv[3]])' "$here/sources.json" "$component" "$1"; }
fetch() { # url file sha256
    if [ ! -f "$2" ]; then
        curl -fsSL --retry 3 -o "$2.partial" "$1"
        mv "$2.partial" "$2"
    fi
    echo "$3  $2" | sha256sum -c - >/dev/null || { echo "checksum mismatch: $2" >&2; exit 1; }
}

common=(
    -Dbuildtype=release -Dprefix=/usr -Dlibdir=lib -Dplatforms=x11,wayland
    -Dgallium-drivers= -Dopengl=false -Degl=disabled -Dgles1=disabled -Dgles2=disabled
    -Dglx=disabled -Dgbm=disabled -Dvulkan-layers= -Dvideo-codecs= -Dlibunwind=disabled
    -Dvalgrind=disabled -Dbuild-tests=false
    # Diagnostics must not embed the builder's paths.
    -Dc_args=-ffile-prefix-map=$work=/usr/src/omnihome-build
    -Dcpp_args=-ffile-prefix-map=$work=/usr/src/omnihome-build
)

case "$component" in
panvk)
    src=$work/panvk-mesa
    layer=$work/panvk-layer
    if [ ! -d "$layer" ]; then
        fetch "$(spec layer_url)" "$work/$(spec layer_archive)" "$(spec layer_sha256)"
        mkdir -p "$layer"
        # Only the patch layer's own inputs: the archive also holds large test captures.
        bsdtar -xf "$work/$(spec layer_archive)" -C "$layer" --strip-components 1 \
            --include '*/patches/*' --include '*/scripts/*' --include '*/LICENSES/*' \
            --include '*/NOTICE.md' --include '*/sources.lock'
    fi
    [ "$(python3 -I -c 'import json,sys;print(json.load(open(sys.argv[1]))["mesaCommit"])' "$layer/sources.lock")" = "$(spec mesa_sha)" ] \
        || { echo "panvk layer pins a different Mesa commit" >&2; exit 1; }
    if [ ! -d "$src/.git" ]; then
        git init -q "$src"
        git -C "$src" fetch -q --depth=1 "$(spec mesa_repo)" "$(spec mesa_sha)"
        git -C "$src" checkout -q --detach "$(spec mesa_sha)"
        git -C "$src" config user.name omnihome-build
        git -C "$src" config user.email build@invalid
        # The layer's own strict series script: no offset, no fuzz, Mesa commit checked.
        sh "$layer/scripts/prepare-rc5-tree.sh" --mesa "$src" --csf-max "$(spec csf_max)" --wip-max "$(spec wip_max)"
    fi
    options=(-Dvulkan-drivers=panfrost -Dpanfrost-kmds=kbase -Dzstd=disabled)
    built=src/panfrost/vulkan/libvulkan_panfrost.so
    manifest=panfrost_icd.json
    ;;
radv-xclipse)
    src=$work/radv-xclipse
    if [ ! -d "$src" ]; then
        archive=$work/$(spec archive)
        fetch "$(spec source_url)" "$archive" "$(spec archive_sha256)"
        mkdir -p "$src"
        bsdtar -xf "$archive" -C "$src" --strip-components 1
    fi
    # As the project's own build-glibc.sh: ACO only, and its libdrm (which knows Samsung's sgpu
    # DRM 3.42) built in statically rather than the guest's.
    options=(-Dvulkan-drivers=amd -Dllvm=disabled -Dzstd=disabled
        -Dallow-fallback-for=libdrm --force-fallback-for=libdrm -Dlibdrm:default_library=static)
    built=src/amd/vulkan/libvulkan_radeon.so
    manifest=radeon_icd.json
    ;;
*) echo "unknown component $component" >&2; exit 2 ;;
esac

build=$work/build-$component
rm -rf "$build"
meson setup "$build" "$src" "${common[@]}" "${options[@]}"
ninja -C "$build" -j "$jobs"

dest=$out/$component
guest_dir=/etc/phoshdroid/vulkan/$component
rm -rf "$dest" && mkdir -p "$dest"
lib=$(basename "$built")
cp "$build/$built" "$dest/$lib"
strip --strip-unneeded "$dest/$lib"
# Licences travel with the binary: Mesa's, plus the PanVK patch layer's MIT text and NOTICE.
cp "$src/docs/license.rst" "$dest/LICENSE.mesa.rst"
if [ "$component" = panvk ]; then
    cp "$layer/LICENSES/MIT.txt" "$dest/LICENSE.panvk-kbase-layer.txt"
    cp "$layer/NOTICE.md" "$dest/NOTICE.panvk-kbase-layer.md"
fi
python3 -I - "$dest/$manifest" "$guest_dir/$lib" <<'EOF'
import json, sys
json.dump({'file_format_version': '1.0.1', 'ICD': {'library_path': sys.argv[2], 'api_version': '1.4.0'}},
          open(sys.argv[1], 'w'), indent=2)
open(sys.argv[1], 'a').write('\n')
EOF

# ---- checks: it must load in the guest -------------------------------------------------------
file -b "$dest/$lib" | grep -q 'ELF 64-bit LSB shared object, ARM aarch64' || { echo "not an aarch64 shared object" >&2; exit 1; }
guest_glibc=$(python3 -I -c 'import json,sys;print(next(p["version"] for p in json.load(open(sys.argv[1]))["packages"] if p["name"]=="glibc").split("+")[0])' "$repo/rootfs/guest-packages.lock.json")
newest=$(objdump -T "$dest/$lib" | grep -o 'GLIBC_[0-9.]*' | sed 's/GLIBC_//' | sort -V | tail -1)
[ "$(printf '%s\n%s\n' "$newest" "$guest_glibc" | sort -V | tail -1)" = "$guest_glibc" ] \
    || { echo "needs GLIBC_$newest, the guest has $guest_glibc" >&2; exit 1; }
needed=$(readelf -dW "$dest/$lib" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p')
deps=()
for so in $needed; do
    path=$(ldconfig -p | awk -v so="$so" '$1 == so && /AArch64|aarch64|libc6/ {print $NF; exit}')
    [ -n "$path" ] || path=$(find /usr/lib -maxdepth 1 -name "$so" | head -1)
    [ -n "$path" ] || { echo "cannot resolve $so" >&2; exit 1; }
    pkg=$(pacman -Qqo "$path")
    ver=$(pacman -Q "$pkg" | cut -d' ' -f2)
    locked=$(python3 -I -c 'import json,sys;print(next((p["version"] for p in json.load(open(sys.argv[1]))["packages"] if p["name"]==sys.argv[2]),"MISSING"))' "$repo/rootfs/guest-packages.lock.json" "$pkg")
    [ "$locked" != MISSING ] || { echo "$so comes from $pkg, which the guest does not have" >&2; exit 1; }
    [ "$locked" = "$ver" ] || echo "warning: $so built against $pkg $ver, the guest has $locked" >&2
    deps+=("$so=$pkg $ver")
done

python3 -I - "$dest" "$lib" "$component" "$here/sources.json" "$newest" "${deps[@]}" <<'EOF'
import hashlib, json, os, subprocess, sys
dest, lib, component, sources, glibc, *deps = sys.argv[1:]
data = open(os.path.join(dest, lib), 'rb').read()
info = {
    'component': component,
    'library': lib,
    'sha256': hashlib.sha256(data).hexdigest(),
    'bytes': len(data),
    'source': json.load(open(sources))['components'][component],
    'needs_glibc': glibc,
    'needed': deps,
    'compiler': subprocess.check_output(['cc', '--version'], text=True).splitlines()[0],
    'meson': subprocess.check_output(['meson', '--version'], text=True).strip(),
    'ci_run': os.environ.get('GITHUB_SERVER_URL', '') + '/' + os.environ.get('GITHUB_REPOSITORY', '') + '/actions/runs/' + os.environ.get('GITHUB_RUN_ID', 'local'),
}
json.dump(info, open(os.path.join(dest, 'BUILDINFO.json'), 'w'), indent=2)
print(json.dumps(info, indent=2))
EOF
echo "OK $component -> $dest"
