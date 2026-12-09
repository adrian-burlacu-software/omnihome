#!/bin/bash
# run-device.sh <out dir from build.sh> <mode> <asset> [runs] [label]
#
# Times the app's extractor on the test device with app_process, as the shell user, in
# /data/local/tmp/omdroid-extract-bench. The image is read out of the installed APK
# (asset = bootstrap.bin or rootfs.bin), so nothing large is pushed and the installed
# guest is never opened. The bench removes only its own tree.
#
# It refuses to run while a model server is up on the device: a measurement series there
# must not share the cores with this one.
set -euo pipefail
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
D=${TABLET_SERIAL:?set TABLET_SERIAL to the adb serial of the test device}
OUT=${1:?out dir}; MODE=${2:?mode}; ASSET=${3:?asset}; RUNS=${4:-1}; LABEL=${5:-bench}
PKG=${OMDROID_PACKAGE:-com.phoshdroid.app}
S=/data/local/tmp/omdroid-extract-bench
# An unreachable device must not read as a busy one: the count below is empty then.
if [ "$(adb -s "$D" get-state 2> /dev/null | tr -d '\r')" != "device" ]; then
    echo "device not reachable; not starting" >&2; exit 4
fi
if [ "$(adb -s "$D" shell 'ps -A -o NAME | grep -c llama-server' | tr -d '\r')" != "0" ]; then
    echo "a model server is running on the device; not starting" >&2; exit 3
fi
APK=$(adb -s "$D" shell pm path "$PKG" | head -1 | sed 's/package://' | tr -d '\r')
adb -s "$D" shell "mkdir -p $S"
adb -s "$D" push "$OUT/extract-bench.dex" "$S/$LABEL.dex" > /dev/null
adb -s "$D" push "$OUT/libzstd-jni.so" "$S/libzstd-jni.so" > /dev/null
# An asset given as an absolute path is a file already on the device, e.g. a framed copy
# of the image pushed beside the bench; anything else is an asset of the installed APK.
case "$ASSET" in
    /*) SOURCE="$ASSET -"; NAME=$(basename "$ASSET") ;;
    *) SOURCE="$APK assets/$ASSET"; NAME=$ASSET ;;
esac
FORWARD=""
for name in OMDROID_BENCH_TREE_DIGEST OMDROID_BENCH_DECODERS OMDROID_BENCH_FRAME_MIB; do
    if [ -n "${!name:-}" ]; then FORWARD="$FORWARD $name=${!name}"; fi
done
adb -s "$D" shell "cd $S && $FORWARD CLASSPATH=$S/$LABEL.dex app_process -DZstdNativePath=$S/libzstd-jni.so /data/local/tmp ExtractBench $MODE $SOURCE $S $RUNS" 2>&1 \
    | sed "s#^#$LABEL $NAME #"
