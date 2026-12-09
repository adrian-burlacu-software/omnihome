#!/bin/bash
# series.sh <asset> <rounds> <label>=<out dir>[:<mode>[:<asset>[:<decoders>[:<budget MiB>]]]] ...
#
# Times several builds of the extractor on the test device under the same conditions.
#
# A phone does not run the same code at the same speed twice: one build unpacked the
# guest image in 4.7 s on a cool phone and in 8.0 s a minute later. A comparison is only
# worth reading when every build meets the same phone. So each round runs every build
# once, starting one position later than the round before, and before each run the
# phone has to report thermal status 0 and then rest for GAP seconds.
#
# <out dir> is a build.sh output. <mode> is extract unless given; decode times the
# decompression alone, the floor for an image that is one zstd frame. A variant may name
# its own asset, for instance a framed copy of the image pushed to the device (an absolute
# path there), and the frame decoders and frame budget its run gets.
#
# The series ends early, between two runs and never inside one, when the device cannot be
# reached or when STOP_AFTER seconds have passed (0, the default, means no limit).
#
#   GAP=40 TABLET_SERIAL=<serial> series.sh rootfs.bin 4 old=/tmp/a new=/tmp/b floor=/tmp/b:decode
set -uo pipefail
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
D=${TABLET_SERIAL:?set TABLET_SERIAL to the adb serial of the test device}
HERE=$(cd "$(dirname "$0")" && pwd)
ASSET=${1:?asset}
ROUNDS=${2:?rounds}
shift 2
GAP=${GAP:-40}
COOL_MAX=${COOL_MAX:-300}
STOP_AFTER=${STOP_AFTER:-0}
BEGAN=$(date +%s)
VARIANTS=("$@")
COUNT=${#VARIANTS[@]}
thermal() {
    adb -s "$D" shell dumpsys thermalservice 2>/dev/null | sed -n 's/.*Thermal Status: *\([0-9]*\).*/\1/p' | head -1
}
for ((round = 0; round < ROUNDS; round++)); do
    for ((slot = 0; slot < COUNT; slot++)); do
        variant=${VARIANTS[$(((round + slot) % COUNT))]}
        label=${variant%%=*}
        rest=${variant#*=}
        IFS=: read -r dir mode asset decoders budget <<< "$rest"
        mode=${mode:-extract}
        asset=${asset:-$ASSET}
        if [ "$(adb -s "$D" get-state 2> /dev/null | tr -d '\r')" != "device" ]; then
            echo "round=$((round + 1)) $(date -u +%T) device not reachable; stopping"
            exit 4
        fi
        if [ "$STOP_AFTER" -gt 0 ] && [ $(($(date +%s) - BEGAN)) -ge "$STOP_AFTER" ]; then
            echo "round=$((round + 1)) $(date -u +%T) STOP_AFTER=${STOP_AFTER}s reached; stopping"
            echo "ALLDONE $(date -u +%FT%T)"
            exit 0
        fi
        waited=0
        while [ "$(thermal)" != "0" ] && [ "$waited" -lt "$COOL_MAX" ]; do
            sleep 10
            waited=$((waited + 10))
        done
        sleep "$GAP"
        echo "round=$((round + 1)) $(date -u +%T) thermal=$(thermal) cooled_s=$waited $(env ${decoders:+OMDROID_BENCH_DECODERS=$decoders} ${budget:+OMDROID_BENCH_FRAME_MIB=$budget} "$HERE/run-device.sh" "$dir" "$mode" "$asset" 1 "$label" 2>&1 | tail -1)"
    done
done
echo "ALLDONE $(date -u +%FT%T)"
