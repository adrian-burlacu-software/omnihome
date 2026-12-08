#!/bin/bash
# Host floor for the first-start extraction: what the codec, the digest and a plain
# tar unpack cost for the exact assets, each run three times.
#   host_floor.sh <rootfs.bin> <bootstrap.bin> <scratch dir>
set -u
ROOTFS=$1; BOOT=$2; SCRATCH=$3
TIMEFORMAT='%R s wall  %U user  %S sys'
mkdir -p "$SCRATCH"
echo "host: $(nproc) cpus, load $(cut -d' ' -f1-3 /proc/loadavg), fs $(stat -f -c %T "$SCRATCH")"
echo "--- rootfs: zstd decode to /dev/null"
for i in 1 2 3; do time zstd -dc "$ROOTFS" > /dev/null; done
echo "--- rootfs: expanded bytes"; zstd -dc "$ROOTFS" | wc -c
echo "--- rootfs: sha256 of the asset"
for i in 1 2 3; do time sha256sum "$ROOTFS" > /dev/null; done
echo "--- rootfs: zstd decode + tar unpack to disk (GNU tar)"
for i in 1 2; do
    rm -rf "$SCRATCH/t"; mkdir -p "$SCRATCH/t"
    time (zstd -dc "$ROOTFS" | tar -xf - -C "$SCRATCH/t" 2>/dev/null)
done
echo "--- rootfs: files / dirs / symlinks on disk"
find "$SCRATCH/t" -type f | wc -l; find "$SCRATCH/t" -type d | wc -l; find "$SCRATCH/t" -type l | wc -l
du -sb --apparent-size "$SCRATCH/t" | cut -f1
chmod -R u+rwX "$SCRATCH/t" 2>/dev/null; rm -rf "$SCRATCH/t"
echo "--- bootstrap: gzip decode to /dev/null"
for i in 1 2 3; do time gzip -dc "$BOOT" > /dev/null; done
echo "--- bootstrap: expanded bytes"; gzip -dc "$BOOT" | wc -c
echo "--- bootstrap: sha256"; for i in 1 2 3; do time sha256sum "$BOOT" > /dev/null; done
echo "--- bootstrap: gzip decode + tar unpack to disk"
for i in 1 2; do
    rm -rf "$SCRATCH/b"; mkdir -p "$SCRATCH/b"
    time (gzip -dc "$BOOT" | tar -xf - -C "$SCRATCH/b" 2>/dev/null)
done
find "$SCRATCH/b" -type f | wc -l; find "$SCRATCH/b" -type l | wc -l; du -sb --apparent-size "$SCRATCH/b" | cut -f1
chmod -R u+rwX "$SCRATCH/b" 2>/dev/null; rm -rf "$SCRATCH/b"
echo "ALLDONE $(date -u +%FT%T)"
