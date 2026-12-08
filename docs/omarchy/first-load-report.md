# First-load time: where it goes and what was cut

Measured 2026-12-08 on `perf/first-load` (base `43dee9c`), in three rounds. Two cases: the
first start after an install, which unpacks the images, and every cold start after it.
Round 2 is steps 4 to 6 under "What changed"; round 3 is steps 7 and 8 and "A framed
image".

No APK can be built from this tree (the signed graphics package is not published,
issue #129), so nothing here was measured inside the app. The extraction numbers come
from the app's own extractor classes run on the test phone outside the app (see
"Instruments"); everything that needs a build is in the **Unverified** table.

Device: the Fold test phone (Android 17, 8 cores, f2fs). No other device was touched.
Nothing on it was wiped: the guest was read, never written, and every probe worked in
its own directory under `/data/local/tmp` and removed only that directory.

One thing is left on it. The phone left the network in the middle of round 2's last
series, so the bench's directory `/data/local/tmp/omdroid-extract-bench` still holds the
dex files and the zstd library that were pushed (a few MB; no unpacked tree, the last
run that started had finished and removed its own). `adb shell rm -r` on that directory
clears it.

## Three corrections to the starting assumptions

- `rootfs.bin` is **zstd**, not gzip (magic `28 b5 2f fd`, `zstd -19 --long=26` since
  0.0.18). Only `bootstrap.bin` is gzip.
- The extraction path **can** be measured on a device without giving up its guest: the
  extractor is plain JVM code, so it runs from a dex with `app_process`, reads the image
  out of the installed APK and unpacks into a scratch directory.
- The storage is not the limit. A shell loop creates a 3 KB file on the phone in under
  30 µs and wrote 512 MiB in 0.2 s, while the extractor needed 200 to 600 µs per member.
  The time was in the app's own reading thread.

## Status

| Item | State |
| --- | --- |
| First-start phases measured (host floor, device components, device history) | PASS |
| Cold-start phases from the last real start on the Fold | PASS, one start, taken from its logs |
| Two controlled cold starts on the Fold | **PENDING**, see Unverified |
| Extractor change: same tree as before, byte for byte | PASS, both real images |
| Extractor change: timed on the Fold, old against new | PASS, outside the app |
| First-start pipeline and host-runtime changes on a device | **PENDING**, need an APK |
| `:app:test`, `:app:lintDebug` | PASS |
| Round 2: image read and hashed ahead of the decoder, timed on the Fold | PASS for the bootstrap (−8 %); the guest-image series warmed the phone, see step 4 |
| Round 2: decoder on its own thread | PASS, timed on the Fold: no gain (3,862 against 4,031 ms rested, 5,933 against 5,721 ms warm). Removed again in step 8 |
| Round 2: a framed image through the packager | **STOPPED**: the packager refuses without the signed graphics package (issue #129). Size cost measured |
| Round 2: guest scripts without `cmp` | PASS, measured inside the live guest: the old script replaced both files 5/5 and logged ten "command not found"; the new one 0/5 and none (66 ms more per miss) |
| Round 3: the current image in frames, without the packager | PASS: same decompressed stream (sha256), same tree (`52154ad5e22fa07f`, 68,343 entries) |
| Round 3: frames decompressed side by side | PASS on the Fold: extraction 4,010 → 2,710 ms rested (median of three, same build and source) and 11,684 → 6,861 ms throttled (median of two); decompression 6,828 → 1,705 ms with three decoders. Same tree on the phone |
| Round 3: the second decoding stage removed again | PASS: same tree on the phone for both real images and the framed image; extraction equal to step 5 rested, within the noise warm |

## The images

| | `rootfs.bin` | `bootstrap.bin` |
| --- | ---: | ---: |
| Asset | 999,547,702 B zstd | 91,623,594 B gzip |
| Tar stream | 3,568,015,360 B | 292,003,840 B |
| Members | 68,343 | 14,657 |
| Regular files | 54,811 (3,517,712,523 B) | 12,494 (280,791,484 B) |
| Directories / symlinks / hard links | 6,435 / 5,265 / 1,832 | 772 / 1,391 / 0 |
| Files of 4 KiB or less | 65.9 % of files, 1.4 % of bytes | 68.3 %, 3.3 % |
| Files of 256 KiB or less | 97.6 % of files, 19.0 % of bytes | 98.8 %, 41.0 % |

This `rootfs.bin` (sha256 `a028344c…`) is the image installed on the Fold, so the host
and device numbers below are about the same bytes.

## First start: the phases

### What the launcher did, in order

At `43dee9c` a first start ran strictly in series:

1. unpack `bootstrap.bin` into `files/usr`;
2. copy `bootstrap.bin` to `files/host-runtime/.download-<sha>` with an fsync, hash it,
   then unpack that copy into `files/host-runtime/<sha>`;
3. unpack `rootfs.bin`;
4. desktop payload, overlay sync, session.

So the bootstrap was read three times, hashed three times, unpacked twice and copied
once before the guest image was opened.

### Host floor

24-thread desktop, btrfs, three runs each (`tools/host-floor.sh`):

| Step | `rootfs.bin` | `bootstrap.bin` |
| --- | ---: | ---: |
| Decompress to `/dev/null` | 2.48 – 2.64 s | 0.54 – 0.56 s |
| sha256 of the asset | 0.54 – 0.59 s | 0.05 s |
| Decompress and `tar -x` to disk | 5.78 – 6.04 s | 0.84 s |

### The Fold, one part at a time

The app's extractor at `43dee9c`, run with `app_process` (`tools/extract-bench/`):

| Pass over `rootfs.bin` | Time | What it adds |
| --- | ---: | --- |
| Read and sha256 the asset | 0.92 s | |
| Read and zstd-decompress | 4.91 s | |
| Decompress and walk the tar members, writing nothing | 9.82 s | **4.9 s of tar header handling** |
| Full extraction | 11.09 – 13.12 s, median 11.34 s (7 runs) | about 1.5 s: the digest, and about 0.6 s for all 57,000 files and 3.5 GB of writes |

For `bootstrap.bin`: digest 0.06 – 0.10 s, gzip decompress **3.72 – 4.40 s**, full
extraction 2.34 – 5.76 s, median 2.47 s (7 runs). The host inflates the same file in
0.54 s; on the phone `GZIPInputStream`'s default 512-byte input buffer meant about
180,000 calls into the inflater.

Storage floor on the same phone (`tools/fsprobe.sh`, three runs, a shell loop in
`/data/local/tmp`): 25 – 29 µs per created 3 KB file, which is the cost of the loop
itself (21 – 32 µs against `/dev/null`); four writers reach 60,500 – 61,400 files/s
together; 512 MiB written in 0.17 – 0.20 s.

### The Fold, what its own history says

The extractor never restores a member's mtime, so every file carries the moment it was
closed. A stat walk of the installed guest, joined with the image's member list
(`tools/extraction-mtime-profile.py`), gives the profile of extractions that already
happened, inside the app:

| Run | What | Time |
| --- | --- | ---: |
| First install, prefix | 14,654 of 14,657 members | 4.03 s |
| First install, guest image | first member to the session's first socket | at most 17.4 s |
| In-place re-extraction by the 0.0.37 build, over the existing tree | 54,473 files, 3,339 MiB | 33.9 s |

In the 33.9 s run the seconds made of small files wrote 1,480 – 3,382 files/s at
2 – 30 MiB/s, and the seconds made of large files wrote 155 – 357 MiB/s. Modelled as
bytes plus a per-member cost, about a third of the time was bytes and two thirds was
per-member overhead. (An image update no longer re-extracts in place, so the fresh
numbers are the ones that describe a first start today.)

The in-app runs are slower than the same code under `app_process` (17 s against 11 s
for a fresh guest image). The shipped APK is the debug build, which Android runs in
debuggable mode; that is the likely reason and it was not measured.

### Ranking, guest image on the Fold

| # | Contributor | Time | Share of 11.34 s |
| --- | --- | ---: | ---: |
| 1 | zstd decompression (one thread, one frame) | 4,910 ms | 43 % |
| 2 | tar header handling in the general-purpose reader | 4,910 ms | 43 % |
| 3 | Writing 57,000 files and 3.5 GB, hard-link copies, the rest | about 600 ms | 5 % |
| 4 | sha256 of the asset | 920 ms | 8 % |

And in front of it, in series: the bootstrap twice (2 × 2.47 s) and its copy.

## Cold start: the phases

From the last real cold start on the Fold (2026-12-07 18:25:03, mobile UI, 1080x2412,
scale 2, KGSL), read back from `omarchy-session.log`, `omarchy-watch.log` and the
runtime directory's mtimes. One start, not a series: the phone was in its owner's hands
in every window where two controlled starts could have been taken.

| Phase | Start | Duration |
| --- | --- | ---: |
| X server lock created by the host | 18:25:03.838 | |
| `start.sh` first line (inside proot) | 03.896 | 58 ms after the X lock |
| `omdroid-net-prep.py` | 03.896 | 86 ms |
| VapourSynth check, sudo / fakeroot / yay links | 03.982 | 36 ms |
| `omdroid-migrate-xwayland.py` | 04.018 | 87 ms |
| `omdroid-ui.sh` | 04.105 | **638 ms** |
| repair-links, backgrounds, plugin index, fit-x11 launch | 04.743 | 75 ms |
| session hooks (`mem` 34, `share` 14, `complete` 90, `audio` 10) | 04.818 | 148 ms |
| `exec dbus-run-session` … cage … Hyprland, to the first enabled monitor | 04.966 | **656 ms** |
| Quickshell: monitor up to background and bar fitting, marker written | 05.622 | **1,028 ms** |
| `omarchy-ready` | 06.650 | |

Guest total, first script line to marker: **2,754 ms**. The host side before the first
script line is not in this table: logcat no longer held that launch.

Ranking: the shell's first layers 1,028 ms, the compositor chain 656 ms,
`omdroid-ui.sh` 638 ms.

The third one is not what a steady start pays. Timed in the live guest on a copy of the
configuration (five runs), `omdroid-ui.sh` took 2,340 ms on a cache miss and
**72 – 86 ms** on a hit. The sampled start was a miss because the APK overlay had just
been re-synced over files pushed during another test, which changes the script's cache
key. With a hit, the guest setup before the compositor is about 0.5 s and the guest
total about 2.2 s.

Nothing in the cold start was changed. The remaining 2.2 s is the compositor chain and
the shell's own start, both in the pinned desktop payload, and the `LaunchReadiness`
fallbacks (25 s, 120 s) are never reached when the marker is written. A process spawn
under proot costs about 3 ms, so the two Python helpers at about 86 ms each are the
largest removable items left, and they are below the run-to-run spread.

## What changed

### 1. The extractor is a pipeline with its own tar reader

`AssetExtractor`, new `TarReader`.

- **Tar headers.** The commons-compress reader builds an entry object with a dozen
  decoded fields per member. On the phone that cost 72 µs a member, as much as the
  decompression; on a desktop JVM it does not show. (A charset decoder per string field
  is the likely cause; only the total was measured.) `TarReader` reads ustar and GNU
  headers, GNU long names and pax `path`,
  `linkpath` and `size`, and decodes only the two names a member has. Sparse members,
  which neither packager writes, are refused.
- **Writes leave the reading thread.** The reader decompresses, walks the archive and
  creates directories, symlinks and hard-link copies in archive order. Files of 256 KiB
  or less go whole to up to four writer threads; larger files go chunk by chunk to one
  more thread. A fixed set of buffers bounds what is in flight to a few megabytes.
- **Archive order still decides the result.** A member whose name is still queued is
  waited for before anything touches that path, and a hard link waits for every write.
- The gzip inflater gets a 64 KiB input buffer instead of 512 bytes.
- The stat that asked whether a file exists now runs only for members the caller would
  keep, and the directory cache key is a plain string instead of a normalised `Path`.
- The overlay applier keeps the old serial loop and the commons-compress reader: its
  hooks read the tree as it is written.

Same tree, proven on both real images: one digest over every path, kind, size, execute
bits, content hash and link target.

| Image | Old extractor | New extractor |
| --- | --- | --- |
| `rootfs.bin` | `52154ad5e22fa07f`, 68,343 entries | `52154ad5e22fa07f`, 68,343 entries |
| `bootstrap.bin` | `c7bde8060c19da8c`, 14,657 entries | `c7bde8060c19da8c`, 14,657 entries |

Timed on the Fold, old and new alternating, four pairs, same instrument:

| Image | Old (ms) | New (ms) | Median |
| --- | --- | --- | --- |
| `bootstrap.bin` | 2415, 2336, 2470, 4718 | 770, 807, 1070, 1280 | 2443 → 939 (**−62 %**) |
| `rootfs.bin` | 11281, 11220, 11395, 13124 | 8067, 7938, 8071, 9429 | 11338 → 8069 (**−29 %**, 3.3 s) |

The phone's thermal status rose from 0 to 2 during the series; the fourth pair is the
slow one on both sides.

One step on the way is worth recording because it failed: writer threads alone, with
the commons-compress reader kept, measured 6.26, 11.39 and 10.19 s for the guest image
against 11.34 s. The reading thread was the limit, so more writers could not help. The
tar reader is what moved the number.

On the host (load about 30 from other jobs, so wide spread): guest image 15.10, 9.85,
16.49 s old against 11.37, 9.05, 9.26 s new; bootstrap 2.51, 2.41, 2.42 s old against
1.30, 1.28, 1.20 s new.

### 2. The host runtime is verified in place

`HostRuntimeUpdate` no longer copies the payload to `.download-<sha>` before unpacking
it. It hashes the asset where it lies, then unpacks from a second read that is counted
and hashed again. The two guarantees stay: nothing is unpacked before the archive has
matched its manifest (the existing test still proves the extractor is not called on a
bad checksum), and nothing is published unless the bytes that were unpacked matched
too (new test: a payload that changes between the two reads). A leftover copy from an
older build is removed. This drops a 91.6 MB write, an fsync and a delete from every
first start. Not timed on its own.

### 3. The guest image unpacks while the host side is prepared

`LauncherActivity.extractHostAndGuest`. The prefix, the host runtime and the guest
root share no file, so on a first start the image starts first and the prefix and
host runtime are prepared beside it. The free-space check asks for the host side's
space up front in that case. Every later launch takes the same path as before: three
markers, nothing to unpack.

### 4. The image is read and hashed ahead of the decoder (round 2)

`ReadAheadInputStream`, used by `AssetExtractor.extract` on the full-image path. A thread
of its own reads the asset and feeds the sha256, at most 4 MiB ahead of the decoder,
through a fixed set of buffers. The decoder no longer waits for the read or for the
digest. The digest is taken only after that thread has ended, a read error reaches the
caller after the bytes that were read before it, and progress is still reported on the
calling thread. The overlay applier keeps the serial path.

Both real images still unpack to the same tree (`52154ad5e22fa07f` / 68,343 and
`c7bde8060c19da8c` / 14,657, host JVM).

Timed on the Fold, round 1's build against this one, four alternating pairs (ABBA ABBA):

| Image | Round 1 (ms) | This step (ms) | Median |
| --- | --- | --- | --- |
| `bootstrap.bin` | 917, 826, 830, 787 | 766, 797, 753, 752 | 828 → 760 (**−8 %**) |
| `rootfs.bin` | 4736, 7641, 8017, 6363 | 6952, 5765, 6857, 5989 | 7002 → 6423 (−8 %, weak, see below) |

The bootstrap series is clean: thermal status 0, and only one run of the new build (797)
is slower than any run of the old (787). The guest-image series is not. It began on a
cool phone and ended at thermal status 2, and its fastest run is the old build's first
one, 4.7 s, before the phone had warmed. The new build was the faster one in the three
pairs after that (5765 against 7641, 6857 against 8017, 5989 against 6363). So the
medians say −8 %, 0.58 s of the 0.92 s the digest costs alone, and the series is weak
evidence for it.

**What the phone's temperature does to these numbers.** A series that rests the phone
before every run (`extract-bench/series.sh`: thermal status 0, then 40 s) got two runs in
before the phone left the network: 6,630 ms for the extractor at `43dee9c` and 4,734 ms
for round 1's. The same two builds measured 11,338 and 8,069 ms in round 1's
back-to-back series. The ratio is the same, 0.71; the absolute numbers are not. Every
other device number in this report is a warm-phone number.

### 5. The decoder has its own thread (round 2)

`AssetExtractor`, the same read-ahead stage placed behind the decoder as well.
Decompression and the tar walk took turns on the calling thread. Now a thread decodes,
at most 4 MiB ahead, while the calling thread walks the members and hands the files to
the writers. The decoding thread is ended before the compressed side is drained for the
digest and before the decoder is closed. An image cut short fails on either path with
every thread ended (new test, both codecs).

Same tree on both real images, host JVM: `52154ad5e22fa07f` / 68,343 and
`c7bde8060c19da8c` / 14,657.

**Timed on the Fold, and removed again.** On a rested phone this build took 3,862 ms
against 4,031 ms for the reading thread alone; on a warm one 5,933 against 5,721 ms; the
bootstrap 1,151-1,155 against 1,067-1,101 ms. The series did not show it faster, which is
what this section said to check, so it was reverted in step 8. The host could not have
settled it: one run each there, 10,682 ms (round 1), 9,498 (step 4), 9,504 (this step),
on a desktop JVM that never pays for the tar walk this step moves off the decoder.

### 6. Guest scripts compare files without `cmp` (round 2)

`omdroid-ui.sh` and `share/session-start.sh` asked `cmp -s` whether a rebuilt file equals
the one in place. The image has no diffutils: its member list holds `usr/bin/sha256sum`
and neither `usr/bin/cmp` nor `usr/bin/diff`. The call failed as "command not found",
which the scripts read as "different". On every cache miss `shell.json` and
`looknfeel.lua` were replaced with the same bytes, and the share hook treated its
bookmarks file the same way. Both scripts now compare with `sha256sum`, as
`complete/omdroid-bwrap.sh` already does.

| Check | Old script | New script |
| --- | --- | --- |
| `test_setup_cache.py`, new case: a forced rerun with `cmp` and `diff` shadowed by failing stubs | FAIL, both files replaced (new inode) | PASS |
| `ui-miss-probe.sh` on the host, same stubs, three forced reruns | `shell.json` replaced 3/3, `looknfeel.lua` 3/3, six "command not found" | 0/3, 0/3, none |
| The same probe with `cmp` present | 0/3, 0/3 | 0/3, 0/3 |
| **The same probe inside the live guest** (`gx.sh`, five forced reruns each, on a copy of the configuration) | `shell.json` 5/5, `looknfeel.lua` 5/5, ten "command not found" | **0/5, 0/5, none** |

The guest reports `cmp=missing` and `sha256sum=/usr/bin/sha256sum`, so the assumption the
fix rests on is now measured rather than read off the member list.

The harness suites pass on the new scripts: `test_setup_cache.py` 16 tests,
`share-hook-test.py` 6, `complete-hook-test.sh` 79 checks, `mobile-ui-test.sh` 12.

This does not make a miss faster. It stops a miss from replacing two files that did not
change, and it costs six `sha256sum` starts: measured in the guest, five forced reruns took
1,039 ms as the old script had it and 1,105 ms as the new one does, **66 ms more per miss**
(medians of five). A size check before the hash would take that back on a rerun whose
files did change, since then the sizes differ and no hash is needed; not done, so that what
ships is what was measured.

This item was to be done only if both round-2 items landed. The second one stopped at a
blocker instead (next section), so it was done anyway. It is its own commit (`4c3ff8d`).

### 7. The frames of a framed image are decompressed side by side (round 3)

`ZstdFrameInputStream`, which `AssetExtractor` now puts behind every zstd image on the
full-image path.

A zstd stream is one frame or several, and no frame refers to another. A frame that
declares its content size, and is small enough, is read whole and handed to one of the
decoding threads while the walk is still busy with an earlier frame. The frames come out
in stream order. Where a frame ends is found by walking its block headers, three bytes
each.

- **Memory is bounded.** What is held for the frames in flight, compressed and decoded,
  stays within a budget: a quarter of what the process may allocate, 128 MiB at most. A
  frame may be a quarter of the budget, so that two are being decoded while a third is
  read. The frames sit in direct buffers, and Android takes those from the Java heap: with
  the usual 256 MiB heap limit the budget is 64 MiB and the largest frame 16 MiB.
- **Everything else is decoded as before.** A frame that does not declare its size or is
  too large, bytes that do not parse as such a frame, a stream that ends inside one: from
  there the streaming decoder gets the rest of the stream on one thread, with what was
  already read in front of it, and it is the one to report what is wrong.
- **Nothing changes for the images that exist.** They are one frame without a declared
  size, so they take the streaming path from their first byte and no frame thread is
  started. On the host the shipped image unpacks in the same time as with step 5
  (5,442 and 5,430 ms against 6,480 and 5,394 ms). This step only does something for an
  image written in frames.

What it does for such an image is in "A framed image" below.

### 8. The second decoding stage is gone again (round 3)

Round 2 gave the decoder a thread of its own behind a read-ahead stage ([step 5]). It
measured no gain on the phone, and this round's series said the same: on a rested phone
the guest image took 4,031 ms with the reading thread alone and 3,862 ms with the decoder
thread; on a warm one, 5,721 against 5,933 ms. Only about a fifth of a warm extraction is
left beside the decoder, and the copy between the two threads costs that much. Step 5's
own section said to revert it if the series did not show it faster, so it goes
(`eb2fbc6`): a single-stream image is decoded on the walking thread behind a 256 KiB
buffer again, as in step 4. The reading thread in front of the decoder ([step 4]) stays,
because it measured a gain on the bootstrap (1,204 ms of round 1's build against
1,067-1,101 ms). The frame reader ([step 7]) still decodes its frames on threads of its
own, which the phone does show, below.

Final tree, on the Fold: the guest image `52154ad5e22fa07f`, the bootstrap
`c7bde8060c19da8c` and the framed image the same guest tree, all three unpacked on the
phone, so the reverts changed nothing in what lands on disk.

### What a first start should cost now

Arithmetic from the medians above, not a measurement:

| | Before | After |
| --- | ---: | ---: |
| Prefix | 2.44 s | 0.94 s, beside the image |
| Payload copy and fsync | not timed | gone |
| Host runtime | 2.44 s | 0.94 s, beside the image |
| Guest image | 11.34 s | 8.07 s |
| In series | **16.2 s** plus the copy | **about 8.1 s** |

That is the extractor under `app_process`, and it assumes the image and the host side
do not slow each other on eight cores. Inside the app the old path took about 21 s
for prefix plus image on this phone (history table), so the absolute numbers will be
larger; the in-app figure is PENDING.

Round 2 leaves this table as it is. Step 4's gain on the guest image is not cleanly
measured and step 5 has no device number yet. The table is also made of warm-phone
medians: on a rested phone round 1's build unpacked the guest image in 4.7 s (one run).
Round 3 is not in it either: step 7 needs a framed image, and the phone's storage is
the floor under those numbers (828 MB/s sustained, 4.3 s for the image alone).

## A framed image

### Through the packager: stopped (round 2)

Round 2's second item was to split `rootfs.bin` into independent zstd frames and decode
them in parallel. Rebuilding the image through the packager is not possible here:

```text
$ ./rootfs/package-omarchy-rootfs.sh
./rootfs/package-omarchy-rootfs.sh: line 78: OMDROID_GRAPHICS_PACKAGE: Set the signed current graphics package path
```

That is the signed graphics package of issue #129. Round 2 stopped there, as instructed:
the packager is untouched and no image was built. It measured the size cost, which needs
no image (`tools/frame-size-cost.sh`): the shipped image's own tar stream, cut every
N MiB, each piece compressed on its own with the packager's level and window
(`-19 --long=26`, zstd 1.5.7). The one-frame control reproduces the shipped size to the
byte.

| Frame size | Frames | Image size | Against one frame |
| --- | ---: | ---: | ---: |
| one frame (shipped) | 1 | 999,547,702 B | |
| 256 MiB | 14 | 1,008,173,338 B | +0.86 % (8.6 MB) |
| 128 MiB | 27 | 1,015,577,992 B | +1.60 % (16.0 MB) |
| 64 MiB | 54 | 1,028,584,769 B | +2.91 % (29.0 MB) |
| 32 MiB | 107 | 1,050,044,486 B | +5.05 % (50.5 MB) |
| 16 MiB | 213 | 1,082,206,853 B | +8.27 % (82.7 MB) |

The window is 64 MiB, so a frame of 64 MiB or more still sees a whole window of its own
data. Below that the cost rises faster.

### Without the packager: the same image in another container (round 3)

Round 3's instruction was to leave the packager out: re-container the tar stream that is
already inside the current asset, prove the content equal, implement the parallel decode
against that file and time old against new on the Fold. It proposed this command:

```text
zstd -dc app/src/main/assets/rootfs.bin | zstd -T0 -19 -o rootfs-multiframe.bin
```

**That command does not write frames.** zstd's threads compress one frame on several
threads; they do not cut the stream into several. Checked before building on it:
`zstd -l` reports `Frames 1` for `-T0` and for `-T8`, from a file and from a pipe (on
600 MiB of the image's own stream), and the shipped image, which the packager writes
with `-T8`, is one frame itself. One frame decodes front to back on one thread, whoever
wrote it. So the frames are cut explicitly, which the instruction named as the
alternative: `tools/reframe-image.py` reads the decompressed stream, cuts it every N MiB
and compresses each piece as a frame of its own that declares its size
(`zstd -19 --long=26 --stream-size=<bytes>`).

**Same content.** The tool hashes the stream on the way in, reads its own output back
and fails unless the two digests are equal.

| Image | Frames | Size | Decompressed stream |
| --- | ---: | ---: | --- |
| shipped | 1 | 999,547,702 B | 3,568,015,360 B, sha256 `83941e9a054c…cb99d055` |
| 64 MiB frames | 54 | 1,028,584,928 B (+2.91 %) | the same bytes, the same sha256 |
| 32 MiB frames | 107 | 1,050,044,486 B (+5.05 %) | the same bytes, the same sha256 |
| 16 MiB frames | 213 | 1,082,206,853 B (+8.27 %) | the same bytes, the same sha256 |

**Same tree.** Unpacked by the new extractor with all 213 frames decoded side by side,
the 16 MiB image gives `52154ad5e22fa07f`, 68,343 entries: round 1's digest, taken the
same way, over every path, kind, size, execute bits, content hash and link target (host
JVM).

**Decompression alone, on the host** (`ExtractBench frames`, 24 threads, load about 12,
one run each):

| Image | Decoders | Budget | Time | Held at most |
| --- | ---: | ---: | ---: | ---: |
| shipped, streaming decoder | 1 | | 3,460 ms | |
| 16 MiB frames, streaming decoder | 1 | | 3,417 ms | |
| shipped, through the frame reader | 1 | | 3,504 ms | nothing |
| 16 MiB frames | 2 | 64 MiB | 1,952 ms | 64 MiB |
| 16 MiB frames | 3 | 96 MiB | 1,328 ms | 96 MiB |
| 16 MiB frames | 4 | 128 MiB | 1,147 ms | 128 MiB |
| 16 MiB frames | 6 | 256 MiB | 889 ms | 255 MiB |

**The whole extraction, on the host** (two rounds in this order, load about 12):

| Build and image | Run 1 | Run 2 |
| --- | ---: | ---: |
| step 5, shipped image | 6,480 ms | 5,394 ms |
| step 7, shipped image (streams, `frames=0`) | 5,442 ms | 5,430 ms |
| step 7, 16 MiB frames, the extractor's own settings (`frames=213`) | 4,613 ms | 4,531 ms |
| step 7, 64 MiB frames, three decoders and a 256 MiB budget (`frames=54`) | 5,166 ms | 5,035 ms |

The host spends its time in its file system, not in the decoder, and still gains about
0.9 s from the 16 MiB frames. On the phone the decoder is the larger part: 4.9 s of a
warm run that took 8.07 s.

**Decoders alone, on the Fold** (`ExtractBench frames`, one run each, phone warm from the
series before, thermal status 1, large cores capped at 3.19 GHz):

| Configuration | Time |
| --- | ---: |
| shipped image, streaming decoder | 6,828 ms |
| 16 MiB frames, 2 decoders, 128 MiB budget | 2,608 / 1,795 ms |
| 16 MiB frames, 3 decoders, 128 MiB budget | 1,705 / 1,772 ms |
| 16 MiB frames, 4 decoders, 192 MiB budget | 1,287 ms |
| 16 MiB frames, 6 decoders, 256 MiB budget | 1,283 ms |
| 16 MiB frames, 2 decoders, 64 MiB budget | 3,876 / 3,843 ms |

The decoders scale on the phone, which is why the frames pay there and not on the host.
The budget matters as much as the count: 16 MiB frames need three in flight for three
decoders (each reserves twice its size while it is read), so with the 64 MiB a 256 MiB
heap allows, two frames fit and the frame reader was no faster than the streaming decoder.
The Fold's 512 MiB heap gives a 128 MiB budget, which is what the numbers above use.

**Whole extraction, same build, same source, rested phone** (`series5`: the final tree on
the image as shipped against the same image in 16 MiB frames, both read from a file pushed
beside the bench, alternating, thermal status 0 before every run, three runs each):

| Run | Single stream (ms) | 16 MiB frames (ms) |
| --- | ---: | ---: |
| 1 | 4,311 | 2,771 |
| 2 | 4,010 | 2,710 |
| 3 | 3,947 | 2,706 |
| **Median** | **4,010** | **2,710** |

**1,300 ms less, 32 %.** This is the comparison the decision rests on: one build, one kind
of source, the only difference the container.

**Whole extraction, same build, thermal status 3** (the final tree again, the phone
throttled to 2.2 GHz after the series before it, two runs each):

| Build and image | Run 1 | Run 2 | Median |
| --- | ---: | ---: | ---: |
| final tree, shipped image | 11,549 | 11,819 | **11,684 ms** |
| final tree, 16 MiB frames | 6,825 | 6,896 | **6,861 ms** |

**4,823 ms less, 41 %**, and the gap widens as the phone gets hotter.

**Old build against frames on a warm phone**, step 5 (the image as shipped) against step 7
(16 MiB frames), back to back, thermal status 2 to 3, large cores capped at 1.22 GHz, four
runs each:

| Run | Old (ms) | New framed (ms) |
| --- | ---: | ---: |
| 1 | 7,660 | 5,408 |
| 2 | 9,427 | 5,641 |
| 3 | 9,403 | 5,637 |
| 4 | 11,121 | 5,744 |
| **Median** | **9,415** | **5,639** |

**Extraction rounds on the real series** (`series3`, every run rested to thermal status 0
first, one run each, in the order taken; the phone still creeps up across a round, so
later rounds are slower on every build):

| Run | Build | Image | ms |
| --- | --- | --- | ---: |
| 1 | round 1 | shipped | 4,785 |
| 1 | step 4 | shipped | 4,031 |
| 1 | step 5 | shipped | 3,862 |
| 1 | step 7, defaults | 16 MiB frames | 3,835 |
| 1 | step 7, 96 MiB budget | 16 MiB frames | 3,424 |
| 2 | step 4 | shipped | 5,721 |
| 2 | step 5 | shipped | 5,933 |
| 2 | step 7, defaults | 16 MiB frames | 3,523 |
| 2 | step 7, 96 MiB budget | 16 MiB frames | 3,243 |
| 3 | round 1 | shipped | 5,517 |
| 3 | step 5 | shipped | 5,176 |
| 3 | step 7, defaults | 16 MiB frames | 3,347 |

Read down the columns: the shipped-image builds drift with the phone, the framed ones
hold. The framed image unpacked on the phone with all 213 frames decoded side by side gave
`52154ad5e22fa07f` / 68,343 entries in 4,657 ms with the tree digest on.

**The bootstrap on the final tree**, three runs each, medians (`series3`): round 1's build
1,339 ms (1,339 / 1,379 / 1,289), step 4 1,101 (1,101 / 1,284 / 1,066), step 5 1,142
(1,151 / 1,155 / 1,142), the final tree 996 (1,091 / 996 / 943). The final tree is 26 %
under round 1. On a throttled phone, medians of three: step 4 805 ms, step 5 782, the
final tree 771.

**The floor under all of it is the storage.** A bulk write on the phone, the size of the
image (`fsprobe.sh 0 3400`: 3,400 MiB in files of 512 MiB, then a sync):

| Written | Seconds | Rate |
| --- | ---: | ---: |
| 512 MiB | 0.25 | 2.1 GB/s (absorbed by memory) |
| 3,400 MiB | 1.92 | 828 MB/s, sustained |

3.5 GB at that rate is 4.3 s for the writes alone, which is about where the single-stream
build sits and what decoding on several threads gets under. The next useful cut is not the
decoder.

**What shipping it would take.**

- **The packager writes the frames.** A framed asset has to come out of the build, so the
  packager should do at build time what `reframe-image.py` does to a built image, once
  issue #129 lets it run. Until then the tool is the documented way to make one, and its
  check is the proof to repeat: same stream digest, same tree digest.
- **A frame size.** Smaller frames cost download size, larger ones memory:

  | Frames | Size cost | Held for three decoders | With the heap budget as it is |
  | --- | ---: | ---: | --- |
  | 16 MiB | +8.27 % (82.7 MB) | 96 MiB | Three decoders on a 512 MiB heap (128 MiB budget); one stream on a 256 MiB heap |
  | 32 MiB | +5.05 % (50.5 MB) | about 190 MiB | Three decoders on a 512 MiB heap (192 MiB budget is over the default); more than one stream on a 256 MiB heap |
  | 64 MiB | +2.91 % (29.0 MB) | about 380 MiB | Streams on a 512 MiB heap |

  The budget is a quarter of the heap, 128 MiB at most, and a frame may be a quarter of
  the budget. Frames of 32 or 64 MiB at three decoders would need their buffers outside
  the Java heap (`android.os.SharedMemory`). That is not built: it cannot run on a JVM,
  and the phone's heap budget would have to be raised with it.
- **The digest moves with the container.** The asset's sha256 is the framed file's, so
  whatever pins the image digest has to be produced from the framed file.
- **The call: keep the frames, and write the asset in them.** On one build, one kind of
  source and a rested phone they unpack the guest image in 2,710 ms against 4,010 ms
  (median of three, −32 %), and 6,861 against 11,684 ms on a throttled one (−41 %). The
  reader costs nothing on the images that exist (a single-frame image takes the streaming
  path from its first byte), so the only price is the asset's 8.3 %: 82.7 MB more to
  download, for 1.3 s to 4.8 s off the first start. That price is paid once per install
  and the saving once per install too, and the saving is larger than the download at any
  speed above about 60 Mbit/s.
- **What would make them lose.** A phone whose heap gives a 64 MiB budget: two 16 MiB
  frames fit, and the frame reader was no faster than the streaming decoder (3,876 and
  3,843 ms against a stream of the same data). The frames then pay nothing for their 8.3 %.
  Before shipping a framed asset, the budget rule has to be settled for a 256 MiB heap:
  either a larger share of it, or frames of 8 MiB for those devices, which cost more size
  (the cost curve steepens below 16 MiB).


## Unverified

| What | Why | How to settle it |
| --- | --- | --- |
| First start inside the app with these changes | No bootable APK from this tree (issue #129) | Build, install on a phone with no guest, read `launch: prefix-extracted`, `host-runtime-ready` and `rootfs-extracted` from `startup-benchmark.py`'s host log |
| That the image and the host side really overlap on a device, and what it saves | Same | Same log: `rootfs-extracted` should land about one image-time after `decision start`, not after the two bootstrap passes |
| Saving from dropping the payload copy | Not timed on its own, needs the app | Same log, `host-runtime-ready` minus `prefix-extracted` |
| In-app extraction speed in debuggable mode | The bench is not debuggable | Same build; or run the bench with a debuggable runtime |
| Two controlled cold starts on the Fold and their spread | The owner was using the phone in every window, and a model server series ran before that | `TABLET_SERIAL=<serial> python3 docs/omarchy/tools/startup-benchmark.py --runs 2` |
| Host-side cold-start phases (activity creation to the first script line) | logcat had rolled past the last start | The same command |
| Step 5 on the Fold (decoder on its own thread), and whether it beats step 4 | The phone left the network at 08:46 UTC, two runs into the series | Build each commit's bench with `extract-bench/build.sh`, then `GAP=40 TABLET_SERIAL=<serial> docs/omarchy/tools/extract-bench/series.sh rootfs.bin 4 r1=<dir> step4=<dir> step5=<dir> floor=<dir>:decode`. Revert `f53ad82` if step 5 is not the faster one |
| Step 4's gain on the guest image | Its series warmed the phone from thermal status 0 to 2 | The same series: it rests the phone before every run |
| The `cmp` fix inside a guest, and what its `sha256sum` starts cost on a miss | The phone was gone before the probe | Put `ui-miss-probe.sh` and the old and new `omdroid-ui.sh` in the guest's `/tmp`, then `gx.sh 'UI_SCRIPTS="old=/tmp/old.sh new=/tmp/new.sh" RUNS=5 bash /tmp/ui-miss-probe.sh'`. It works on a scratch copy and removes it |
| A first start inside the app with a framed image | No APK (issue #129), and no build carries a framed asset yet | Build with the packager writing frames, install on a phone with no guest, read the same markers as above |
| Frames on a 256 MiB heap, where the budget is 64 MiB | No such phone was measured; the decode-only run at that budget was no faster than one thread | Run `series.sh` with `:frames:<file>:2:64` on such a phone, or settle the budget rule first: a larger share of the heap, or 8 MiB frames |
| The frame budget inside the app: 64 MiB of a 256 MiB heap, beside everything else a first start allocates | No APK (issue #129) | A first start of a build that carries a framed image |
| The packager writing the frames | The packager cannot run here (issue #129) | Have it write frames at build time. The image must give the stream digest and the tree digest above |
| Any other device, including the slower tablet where a first start took minutes | Not touched | Run the bench there: it needs no install and no wipe |

## Left on the table

- **The asset is still one frame.** The extractor and the tool are ready (step 7), the
  call is to write the asset in frames, and the packager cannot yet: issue #129. Until it
  can, `reframe-image.py` is the documented way to make one from a built image, and the
  held frame budget is the risk to settle first on a 256 MiB heap.
- **Frame buffers come out of the Java heap**, which holds a framed image to 16 MiB
  frames (+8.3 % size) on a 256 MiB heap. Buffers outside the heap would allow 64 MiB
  frames (+2.9 %).
- **The bootstrap is still unpacked twice**, into the prefix and into the host runtime.
  It is off the critical path now, not gone.
- **A miss of `omdroid-ui.sh` starts a process for most of what it does** (`jq`,
  `mktemp`, a `basename` and a `sed | head` per launcher entry), at about 3 ms each
  under proot. Not counted and not changed: a miss is paid on the first start and after
  an update.
- **Stale `proot-<pid>-*` sockets** dated over five days sit in `files/usr/tmp` on the
  Fold although `SessionPrep` is meant to clear them at each start. Not investigated.

Done in round 2 and no longer in this list: the digest on the decoder's thread (step 4)
and the `cmp` calls in the guest scripts (step 6).

## Instruments

All under `docs/omarchy/tools/`.

- `extract-bench/` — `build.sh` packs the compiled extractor classes with
  `ExtractBench` into a jar and a dex; `run-device.sh` runs a mode on the phone
  (`digest`, `decode`, `parse`, `frames`, `extract`), reading the image from the installed APK
  or, given an absolute path, from a file pushed to the phone. `frames` is the extractor's
  frame reader alone; `OMDROID_BENCH_DECODERS` and `OMDROID_BENCH_FRAME_MIB` set its
  decoders and budget.
  `OMDROID_BENCH_CLASSES` points it at classes saved from another commit, which is how
  old and new were timed side by side; `OMDROID_BENCH_TREE_DIGEST=1` prints the tree
  digest. It refuses to start while a model server is running on the phone, and says
  so separately when the phone cannot be reached.
- `extract-bench/series.sh` — times several builds under the same conditions: each
  round runs every build once, one position later than the round before, and each run
  waits for thermal status 0 and then rests the phone. `<dir>:decode` adds the
  decompression alone as a floor. It ends between two runs, never inside one, when the
  phone cannot be reached or a time limit has passed.
- `fsprobe.sh` — small-file create cost with one and four writers, and a bulk write.
- `tar-members.py`, `extraction-mtime-profile.py` — the member list of an image, and
  the per-second profile of a past extraction from a stat walk.
- `host-floor.sh` — decompress, hash and `tar -x` timings for both assets.
- `frame-size-cost.sh` — the size of an image's tar stream cut into independent zstd
  frames of several sizes. Byte counts only; nothing is kept.
- `reframe-image.py` — writes an image in frames: the same decompressed stream, cut every
  N MiB, each piece a zstd frame that declares its size. It reads its output back and
  fails unless the stream digest is unchanged. No packager, no package.
- `ui-miss-probe.sh` — forced reruns of one or more `omdroid-ui.sh` on a scratch copy of
  the configuration: time, files replaced, "command not found" lines.

```sh
./gradlew :app:testOmdroidDebugUnitTest
docs/omarchy/tools/extract-bench/build.sh /tmp/bench
TABLET_SERIAL=<serial> docs/omarchy/tools/extract-bench/run-device.sh /tmp/bench extract rootfs.bin 3
GAP=40 TABLET_SERIAL=<serial> docs/omarchy/tools/extract-bench/series.sh rootfs.bin 4 old=/tmp/a new=/tmp/b
```

## Checks

`:app:test` passes at `840483d` (672 tests in each variant, 2 existing skips) and
`:app:lintDebug` reports 0 errors. Round 1's unit tests: the pipelined path against the
serial one on a generated archive (same tree, same digest, both codecs), repeated
member names, a failed write on either path, `TarReader` against the commons-compress
reader on GNU long-name and pax archives, a ustar prefix, and corrupt, cut-off and
sparse input; four more for the host runtime.

Round 2 added eleven: seven for the read-ahead stream (every byte in order across chunk
boundaries, short reads, a source failure after the bytes read before it, never further
ahead than its chunks, the thread ended by close, by stop and at the end of the source)
and four for the extractor (a source that fails part-way, no thread left behind, an
image cut short on either path, progress on the calling thread while another thread
reads). The guest-script harnesses pass too, with the new case in `test_setup_cache.py`.

Round 3 added fifteen. Thirteen for the frame reader: frames against the streaming
decoder, a stream whose frames hold raw, run-length and compressed blocks (each measured
its own way, and the test fails if a frame is not cut where it ends), short reads across
frames, each way into the streaming path (no declared size, too large for the budget,
one decoder, a single undeclared frame with no frame thread started), a failed checksum,
a frame that holds more than it declares, a stream cut inside a frame, the budget, stop
and close. Two through the extractor: a framed image against its single-frame twin
(same tree, the framed asset's digest, on the pipelined path, with one decoder and on
the serial path), and a framed image cut short. The extraction tests were run seven
times over without a failure.

The pull request's `Secret scan` check is red for a reason outside this branch: gitleaks
scans every commit in the repository and stops at a test fixture in commit `caacc736` on
the `r20` branches. An earlier version of the pull request text blamed `main`; that was
wrong. The check was left alone.
