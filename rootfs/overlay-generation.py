#!/usr/bin/env python3
"""The generation of the guest-script overlay in this tree: the one number the APK and the packer share.

`rootfs/overlay/GENERATION` holds a single integer. app/build.gradle.kts reads it for the APK's baseline
(BuildConfig.OVERLAY_BASELINE_GENERATION) and rootfs/pack-overlay.sh reads it to refuse a bundle that is not
above it and to record the generation it just built; both go through this script, so there is one parser and
the two cannot disagree about what the file means or accept different spellings of it.

  overlay-generation.py read FILE        print the generation, or fail loudly
  overlay-generation.py record FILE N    set it to N, which must be above the current value

Strict on purpose: anything but `0` or a positive integer without leading zeros (at most 999999999, the
largest the app accepts), optionally followed by one newline, is an error with a message. There is no default:
a missing, empty or garbled file stops the build instead of quietly becoming generation 0, which would let an
older bundle apply over this APK's scripts.
"""
import os
import re
import sys

MAX = 999_999_999
PATTERN = re.compile(r"(0|[1-9][0-9]{0,8})\n?")


class Failure(Exception):
    pass


def parse(text, where):
    if not PATTERN.fullmatch(text):
        raise Failure("%s must hold exactly one integer from 0 to %d (got %r)" % (where, MAX, text[:40]))
    return int(text)


def read(path):
    try:
        with open(path, "rb") as stream:
            data = stream.read(65)
    except OSError as error:
        raise Failure("cannot read %s: %s" % (path, error.strerror or error))
    if len(data) > 64:
        raise Failure("%s is far larger than one integer" % path)
    try:
        text = data.decode("ascii")
    except UnicodeDecodeError:
        raise Failure("%s is not plain ASCII" % path)
    return parse(text, path)


def record(path, value):
    current = read(path)
    new = parse(value, "the new generation")
    if new <= current:
        raise Failure("generation %d is not above the %d already in %s" % (new, current, path))
    temp = "%s.new.%d" % (path, os.getpid())
    try:
        with open(temp, "w") as stream:
            stream.write("%d\n" % new)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temp, path)
    except OSError as error:
        raise Failure("cannot write %s: %s" % (path, error.strerror or error))
    finally:
        if os.path.exists(temp):
            os.unlink(temp)
    return new


def main(argv):
    try:
        if len(argv) == 3 and argv[1] == "read":
            print(read(argv[2]))
        elif len(argv) == 4 and argv[1] == "record":
            print(record(argv[2], argv[3]))
        else:
            raise Failure("usage: overlay-generation.py read FILE | record FILE N")
    except Failure as failure:
        print("overlay-generation: %s" % failure, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
