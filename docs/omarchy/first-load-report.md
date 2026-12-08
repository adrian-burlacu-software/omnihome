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
| Round 2: guest scripts without `cmp` | PASS in the harness with `cmp` and `diff` shadowed. In a guest: **PENDING**, not run while the phone was back (it was busy with the series) |
| Round 3: the current image in frames, without the packager | PASS: same decompressed stream (sha256), same tree (`52154ad5e22fa07f`, 68,343 entries) |
| Round 3: frames decompressed side by side | PASS on the Fold: decompression 6,828 ms streaming → 1,705 ms with three decoders (2,608 → 1,283 ms at two and six); extraction warm 7,660-11,121 ms → 5,408-5,744 ms. Same tree on the phone |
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
against 4,031 ms for the reading thread alone; on a warm one 5,933 against 5,721 ms;
the bootstrap 1,151-1,155 against 1,067-1,101 ms. The series did not show it faster,
which is what its own section said to check, so it was reverted in step 8. The host
could not have settled it: one run each there, 10,682 ms (round 1), 9,498 (step 4),
9,504 (this step), on a desktop JVM that never pays for the tar walk this step moves.
