#!/usr/bin/env python3
"""Per-second profile of a past on-device extraction, from file mtimes.

The extractor never restores a member's mtime, so every file it wrote carries the
moment it was closed. Joined with the image's member list (tar_members.py) that
gives files/s and bytes/s for each second of the run, with nothing run on the device
but a stat walk.

    adb exec-out run-as <package> sh -c 'cd files/usr && find . -xdev -print0 |
        xargs -0 -n 400 stat -c "%y|%s|%F|%n"' > walk.txt
    zstd -dc rootfs.bin | tar-members.py > members.tsv
    extraction-mtime-profile.py walk.txt members.tsv \
        ./var/lib/proot-distro/installed-rootfs/omarchy 2026-12-05T23:28:30 2026-12-05T23:30:10

The window is UTC, around the extraction being profiled.
"""
import collections, datetime, re, sys

walk, members, prefix, start, end = sys.argv[1:6]
def ts(text):
    return datetime.datetime.strptime(text, "%Y-%m-%dT%H:%M:%S").replace(tzinfo=datetime.timezone.utc).timestamp()
start, end = ts(start), ts(end)
image = {}
for line in open(members):
    index, kind, size, offset, name = line.rstrip("\n").split("\t", 4)
    image[name.rstrip("/")] = (int(index), kind, int(size), int(offset))
rows = []
for line in open(walk, errors="replace"):
    parts = line.rstrip("\n").split("|", 3)
    if len(parts) != 4:
        continue
    y, size, kind, name = parts
    m = re.match(r"(\d+-\d+-\d+) (\d+:\d+:\d+)\.(\d+)", y)
    if not m or not name.startswith(prefix):
        continue
    t = ts(m.group(1) + "T" + m.group(2)) + int(m.group(3)) / 1e9
    if start <= t <= end:
        rows.append((t, int(size), kind, name[len(prefix):].lstrip("/")))
rows.sort()
matched = [(t, image[n]) for t, s, k, n in rows if n in image]
print(f"entries in window {len(rows)}, matching image members {len(matched)} of {len(image)}")
if not matched:
    sys.exit(0)
first, last = matched[0][0], matched[-1][0]
print(f"first member written {datetime.datetime.fromtimestamp(first, datetime.timezone.utc):%H:%M:%S.%f}, "
      f"last {datetime.datetime.fromtimestamp(last, datetime.timezone.utc):%H:%M:%S.%f}, span {last - first:.2f} s")
buckets = collections.OrderedDict()
for t, (index, kind, size, offset) in matched:
    b = int(t - first)
    files, nbytes, lo, hi = buckets.get(b, (0, 0, None, None))
    buckets[b] = (files + (kind == "f"), nbytes + size, offset if lo is None else min(lo, offset), offset + size if hi is None else max(hi, offset + size))
print("sec  files   MiB written  stream MiB advanced")
for b, (files, nbytes, lo, hi) in buckets.items():
    print(f"{b:>3} {files:>6} {nbytes / 1048576:>10.1f} {(hi - lo) / 1048576:>10.1f}")
total_files = sum(v[0] for v in buckets.values()); total_bytes = sum(v[1] for v in buckets.values())
print(f"total regular files {total_files}, {total_bytes / 1048576:.0f} MiB, mean {total_bytes / 1048576 / max(last - first, 1e-9):.0f} MiB/s, {total_files / max(last - first, 1e-9):.0f} files/s")
