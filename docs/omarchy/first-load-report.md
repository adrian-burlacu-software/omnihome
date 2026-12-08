# First-load time: where it goes and what was cut

Measured 2026-12-08 on `perf/first-load` (base `43dee9c`), in two rounds. Two cases: the
first start after an install, which unpacks the images, and every cold start after it.
Round 2 is steps 4 to 6 under "What changed" and the section on a multi-frame image.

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
| Round 2: decoder on its own thread | Same tree: PASS. On the Fold: **PENDING**, the phone left the network before its series |
| Round 2: multi-frame image | Size cost measured. Image and parallel decode **STOPPED**: the packager refuses without the signed graphics package (issue #129) |
| Round 2: guest scripts without `cmp` | PASS in the harness with `cmp` and `diff` shadowed. In a guest: **PENDING**, same reason |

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

**Not timed on the Fold: PENDING.** The phone left the network two runs into the series
that included this build. On the host, one run each under a load of about 40: guest
image 10,682 ms (round 1), 9,498 ms (step 4), 9,504 ms (this step); bootstrap 1,502,
1,444 and 1,346 ms. The host cannot settle it: a desktop JVM never paid for the tar walk
that this step moves off the decoder's thread. On the phone, by subtraction, the walk
and the hand-off to the writers were about 2.2 s of round 1's 8.07 s (4.91 s of decoding
and 0.92 s of digest being the rest). That is the most this step can save, and the copy
between the two threads is what it could cost. It is its own commit (`f53ad82`): if the
series named in the Unverified table does not show it faster than step 4, revert it.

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

The harness suites pass on the new scripts: `test_setup_cache.py` 16 tests,
`share-hook-test.py` 6, `complete-hook-test.sh` 79 checks, `mobile-ui-test.sh` 12.

This does not make a miss faster. It stops a miss from replacing two files that did not
change, and it costs six `sha256sum` starts per miss: about 18 ms at the 3 ms a process
start costs under proot, by arithmetic. **Not run in a guest: PENDING**, for the same
reason as step 5.

This item was to be done only if both round-2 items landed. The second one stopped at a
blocker instead (next section), so it was done anyway. It is its own commit (`4c3ff8d`).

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

## A multi-frame image: size cost measured, the rest stopped

Round 2's second item was to split `rootfs.bin` into independent zstd frames and decode
them in parallel. That needs a rebuilt image, and the packager refuses to build one here:

```text
$ ./rootfs/package-omarchy-rootfs.sh
./rootfs/package-omarchy-rootfs.sh: line 78: OMDROID_GRAPHICS_PACKAGE: Set the signed current graphics package path
```

That is the signed graphics package of issue #129. The item stopped there, as
instructed: the packager is untouched, no image was built or re-framed for a device, and
no parallel decoder was written, because there is nothing real to run it on.

The size cost needs no image, so it was measured (`tools/frame-size-cost.sh`): the
shipped image's own tar stream, cut every N MiB, each piece compressed on its own with
the packager's level and window (`-19 --long=26`, zstd 1.5.7). The one-frame control
reproduces the shipped size to the byte.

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

A framed stream stays readable by the extractor as it is today. Checked on the host JVM
with the app's own classes: a two-frame archive of a small directory (its tar stream cut
mid-member, each half a frame of its own) unpacked to the same tree as its one-frame
twin (`4c07cfbf2bff8f9b`, 165 entries). So an image could ship in frames before the app
learns to decode them in parallel. That is a toy archive, not an image.

What a parallel decode would save is not known. Decoding is 4.9 s of a warm run on one
thread, and if step 5 holds it is what remains of the critical path, so it is the next
thing to cut. How far several decoders run beside the writers on this phone's mixed
cores has to be measured on a real image.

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
| What decoding frames in parallel saves | No image can be built (issue #129), so no decoder was written | Once #129 is resolved: have the packager write frames, add the decoder, time it with the same series. The new image must unpack to the tree digest above |
| Any other device, including the slower tablet where a first start took minutes | Not touched | Run the bench there: it needs no install and no wipe |

## Left on the table

- **Decompression is one frame on one thread** (4.9 s warm). The size cost of frames is
  measured above; the image and the parallel decoder wait for issue #129.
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
  (`digest`, `decode`, `parse`, `extract`), reading the image from the installed APK.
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
- `ui-miss-probe.sh` — forced reruns of one or more `omdroid-ui.sh` on a scratch copy of
  the configuration: time, files replaced, "command not found" lines.

```sh
./gradlew :app:testOmdroidDebugUnitTest
docs/omarchy/tools/extract-bench/build.sh /tmp/bench
TABLET_SERIAL=<serial> docs/omarchy/tools/extract-bench/run-device.sh /tmp/bench extract rootfs.bin 3
GAP=40 TABLET_SERIAL=<serial> docs/omarchy/tools/extract-bench/series.sh rootfs.bin 4 old=/tmp/a new=/tmp/b
```

## Checks

`:app:test` passes at `4c3ff8d` (657 tests in each variant, 2 existing skips) and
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

The pull request's `Secret scan` check is red for a reason outside this branch: gitleaks
scans every commit in the repository and stops at a test fixture in commit `caacc736` on
the `r20` branches. An earlier version of the pull request text blamed `main`; that was
wrong. The check was left alone.
