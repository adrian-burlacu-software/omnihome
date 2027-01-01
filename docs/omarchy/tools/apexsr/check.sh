#!/usr/bin/env bash
# Mesa surfaceless test of the same GLES programs and drawing code as Home.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$(cd "$here/../../../../app/src/main/cpp/homewindow" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
cd "$work"
cmake -P "$src/embed_shader.cmake"
cc -std=c11 -O2 -Wall -Wextra -Werror -I"$src" -I. "$here/check.c" "$src/apex_gl.c" -lEGL -lGLESv2 -lm -o check
export EGL_PLATFORM=surfaceless
if [[ "${1:-}" == --host-gpu ]]; then
    ./check spatial
    exit 0
fi
# Pin Mesa even on hybrid machines where GLVND would otherwise select NVIDIA.
mesa=/usr/share/glvnd/egl_vendor.d/50_mesa.json
if [[ -r "$mesa" ]]; then export __EGL_VENDOR_LIBRARY_FILENAMES="$mesa"; fi
export LIBGL_ALWAYS_SOFTWARE=1
MESA_GLES_VERSION_OVERRIDE=3.1 ./check spatial
MESA_GLES_VERSION_OVERRIDE=3.0 ./check linear
