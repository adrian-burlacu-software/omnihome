#!/bin/bash
# frame-size-cost.sh <rootfs.bin> <scratch dir> [frame MiB ...]
#
# What it costs in size to cut the image's tar stream into independent zstd frames, the
# form a decoder could unpack on several threads. Each frame starts with an empty window,
# so matches no longer reach back across a cut; this prints how much that gives up.
#
# First the packager's own command line is run on the same stream: when that reproduces
# the shipped size, the stream and the settings are the real ones. Then, for each frame
# size, the stream is cut at that many MiB and every piece is compressed on its own with
# the same level and window. Nothing is kept: only the byte counts are printed.
#
# Needs about twice the tar stream in the scratch directory while it runs.
set -euo pipefail
IMAGE=${1:?usage: frame-size-cost.sh <rootfs.bin> <scratch dir> [frame MiB ...]}
SCRATCH=${2:?scratch dir}
shift 2
SIZES=${*:-16 32 64 128 256}
LEVEL=${OMDROID_ZSTD_LEVEL:-19}
EXTRA=${OMDROID_ZSTD_EXTRA:---long=26}
JOBS=${JOBS:-8}
mkdir -p "$SCRATCH"
TAR=$SCRATCH/image.tar
zstd -dc "$IMAGE" > "$TAR"
echo "zstd $(zstd --version | sed 's/.*v\([0-9.]*\).*/\1/'), level $LEVEL $EXTRA"
echo "stream $(stat -c %s "$TAR") B, shipped $(stat -c %s "$IMAGE") B"
echo "one frame, packager flags (-T8): $(zstd "-$LEVEL" $EXTRA -T8 -q -c < "$TAR" | wc -c) B"
for mib in $SIZES; do
    rm -rf "$SCRATCH/chunks"
    mkdir "$SCRATCH/chunks"
    split -b "${mib}M" -a 4 -d "$TAR" "$SCRATCH/chunks/c"
    count=$(find "$SCRATCH/chunks" -type f | wc -l)
    total=$(find "$SCRATCH/chunks" -type f -print0 \
        | xargs -0 -P "$JOBS" -I{} sh -c "zstd -$LEVEL $EXTRA -q -c '{}' | wc -c" \
        | awk '{sum += $1} END {print sum}')
    echo "frames of $mib MiB: $count frames, $total B"
    rm -rf "$SCRATCH/chunks"
done
rm -f "$TAR"
echo "ALLDONE $(date -u +%FT%T)"
