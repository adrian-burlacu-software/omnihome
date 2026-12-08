#!/usr/bin/env python3
"""reframe-image.py <image.zst> <out.zst> [--frame-mib N] [--level N] [--long N] [--jobs N]

Writes the same image in another container: the decompressed stream of <image.zst>, cut
every N MiB, each piece compressed as a zstd frame of its own that declares its size.

Nothing in the stream changes, so the result unpacks to the same tree. What changes is
that a reader may decompress the frames side by side, which the extractor does for
frames that declare their size and fit its memory budget (ZstdFrameInputStream).

zstd's own threads (-T) do not produce this: they write one frame whatever the job
count, and one frame can only be decoded front to back.

The stream is hashed on the way in, and the output is read back and hashed again. The
tool fails unless the two digests are equal. It needs no packager and no package: it
re-containers bytes that already exist. The packager should write its image this way
itself once it can be run; until then this is how a framed image is made from a built one.
"""
import argparse
import collections
import concurrent.futures
import hashlib
import os
import subprocess
import sys


def compress(chunk, level, long_window):
    command = ["zstd", "-q", "-c", f"-{level}", f"--stream-size={len(chunk)}"]
    if long_window:
        command.append(f"--long={long_window}")
    return subprocess.run(command, input=chunk, stdout=subprocess.PIPE, check=True).stdout


def stream_digest(path):
    sha = hashlib.sha256()
    size = 0
    with subprocess.Popen(["zstd", "-dc", path], stdout=subprocess.PIPE) as source:
        assert source.stdout is not None
        while True:
            block = source.stdout.read(1 << 20)
            if not block:
                break
            sha.update(block)
            size += len(block)
    if source.returncode != 0:
        raise SystemExit(f"zstd could not read {path}")
    return sha.hexdigest(), size


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("image")
    parser.add_argument("out")
    parser.add_argument("--frame-mib", type=int, default=16)
    parser.add_argument("--level", type=int, default=19)
    parser.add_argument("--long", type=int, default=26, dest="long_window", help="0 leaves --long out")
    parser.add_argument("--jobs", type=int, default=os.cpu_count() or 4)
    args = parser.parse_args()
    if args.frame_mib < 1 or args.jobs < 1:
        parser.error("--frame-mib and --jobs must be at least 1")

    frame_bytes = args.frame_mib << 20
    sha = hashlib.sha256()
    stream_bytes = 0
    frames = 0
    written = 0
    pending = collections.deque()
    part = args.out + ".part"
    with subprocess.Popen(["zstd", "-dc", args.image], stdout=subprocess.PIPE) as source, open(
        part, "wb"
    ) as out, concurrent.futures.ThreadPoolExecutor(args.jobs) as pool:

        assert source.stdout is not None

        def write_oldest():
            nonlocal frames, written
            data = pending.popleft().result()
            out.write(data)
            frames += 1
            written += len(data)

        while True:
            chunk = source.stdout.read(frame_bytes)
            if not chunk:
                break
            sha.update(chunk)
            stream_bytes += len(chunk)
            pending.append(pool.submit(compress, chunk, args.level, args.long_window))
            # Frames are written in stream order; this also bounds what is held in memory.
            while len(pending) >= 2 * args.jobs:
                write_oldest()
        while pending:
            write_oldest()
    if source.returncode != 0:
        os.unlink(part)
        raise SystemExit(f"zstd could not read {args.image}")
    if frames == 0:
        os.unlink(part)
        raise SystemExit(f"{args.image} holds no data")
    os.replace(part, args.out)

    source_bytes = os.path.getsize(args.image)
    read_back, read_back_bytes = stream_digest(args.out)
    same = read_back == sha.hexdigest() and read_back_bytes == stream_bytes
    flags = f"-{args.level}" + (f" --long={args.long_window}" if args.long_window else "")
    print(f"frames    {frames} of {args.frame_mib} MiB, zstd {flags}")
    print(f"stream    {stream_bytes} B sha256 {sha.hexdigest()}")
    print(f"source    {source_bytes} B")
    print(f"output    {written} B ({(written - source_bytes) * 100 / source_bytes:+.2f} %)")
    print(f"read back {read_back_bytes} B sha256 {read_back} {'same' if same else 'DIFFERENT'}")
    return 0 if same else 1


if __name__ == "__main__":
    sys.exit(main())
