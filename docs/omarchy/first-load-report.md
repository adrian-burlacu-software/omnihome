# First-load time: where it goes and what was cut

Measured 2026-12-08 on `perf/first-load` (base `43dee9c`). Two cases: the first start
after an install, which unpacks the images, and every cold start after it.

No APK can be built from this tree (the signed graphics package is not published,
issue #129), so nothing here was measured inside the app. The extraction numbers come
from the app's own extractor classes run on the test phone outside the app (see
"Instruments"); everything that needs a build is in the **Unverified** table.

Device: the Fold test phone (Android 17, 8 cores, f2fs). No other device was touched.
Nothing on it was wiped: the guest was read, never written, and every probe worked in
its own directory under `/data/local/tmp` and removed only that directory.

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

## Unverified

| What | Why | How to settle it |
| --- | --- | --- |
| First start inside the app with these changes | No bootable APK from this tree (issue #129) | Build, install on a phone with no guest, read `launch: prefix-extracted`, `host-runtime-ready` and `rootfs-extracted` from `startup-benchmark.py`'s host log |
| That the image and the host side really overlap on a device, and what it saves | Same | Same log: `rootfs-extracted` should land about one image-time after `decision start`, not after the two bootstrap passes |
| Saving from dropping the payload copy | Not timed on its own, needs the app | Same log, `host-runtime-ready` minus `prefix-extracted` |
| In-app extraction speed in debuggable mode | The bench is not debuggable | Same build; or run the bench with a debuggable runtime |
| Two controlled cold starts on the Fold and their spread | The owner was using the phone in every window, and a model server series ran before that | `TABLET_SERIAL=<serial> python3 docs/omarchy/tools/startup-benchmark.py --runs 2` |
| Host-side cold-start phases (activity creation to the first script line) | logcat had rolled past the last start | The same command |
| Any other device, including the slower tablet where a first start took minutes | Not touched | Run the bench there: it needs no install and no wipe |

## Left on the table

- **The digest shares the decoder's thread** (0.92 s on the Fold). A reading thread in
  front of the decoder would take it off the critical path.
- **Decompression is one frame on one thread** (4.9 s). Splitting the image into
  independent frames would let it decode in parallel, at a size cost that has to be
  measured, and it needs an image rebuild.
- **The bootstrap is still unpacked twice**, into the prefix and into the host runtime.
  It is off the critical path now, not gone.
- **`omdroid-ui.sh` calls `cmp`, and the guest has none** (the session log shows
  `cmp: command not found` twice per miss). On a cache miss its two `cmp -s` tests fail
  and `shell.json` and `looknfeel.lua` are rewritten with the same bytes. Not changed
  here: it only costs on a miss.
- **Stale `proot-<pid>-*` sockets** dated over five days sit in `files/usr/tmp` on the
  Fold although `SessionPrep` is meant to clear them at each start. Not investigated.

## Instruments

All under `docs/omarchy/tools/`.

- `extract-bench/` — `build.sh` packs the compiled extractor classes with
  `ExtractBench` into a jar and a dex; `run-device.sh` runs a mode on the phone
  (`digest`, `decode`, `parse`, `extract`), reading the image from the installed APK.
  `OMDROID_BENCH_CLASSES` points it at classes saved from another commit, which is how
  old and new were timed side by side; `OMDROID_BENCH_TREE_DIGEST=1` prints the tree
  digest. It refuses to start while a model server is running on the phone.
- `fsprobe.sh` — small-file create cost with one and four writers, and a bulk write.
- `tar-members.py`, `extraction-mtime-profile.py` — the member list of an image, and
  the per-second profile of a past extraction from a stat walk.
- `host-floor.sh` — decompress, hash and `tar -x` timings for both assets.

```sh
./gradlew :app:testOmdroidDebugUnitTest
docs/omarchy/tools/extract-bench/build.sh /tmp/bench
TABLET_SERIAL=<serial> docs/omarchy/tools/extract-bench/run-device.sh /tmp/bench extract rootfs.bin 3
```

## Checks

`:app:test` passes (646 tests in each variant, 2 existing skips) and `:app:lintDebug`
reports 0 errors. New unit tests: the pipelined path against the
serial one on a generated archive (same tree, same digest, both codecs), repeated
member names, a failed write on either path, `TarReader` against the commons-compress
reader on GNU long-name and pax archives, a ustar prefix, and corrupt, cut-off and
sparse input; four more for the host runtime.
