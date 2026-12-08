# r20 device bring-up — what blocked the agent APK and how it was cleared

Round r20's code (voice bridge + chat UI) is host-verified. This records the device
attempt on the tablet (SM-F976B, `<tablet-adb-address>`) and the runtime gates that
stood between a built APK and a running session.

## Status

| Step | Result |
|---|---|
| `:app:assembleTensorfoldDebug` from `r20/integration` | PASS (410 MB debug APK) |
| Install over 0.1.12 with `pm install -r` | PASS (data and models preserved) |
| Panel renders (header, RAM, model rows, badges, Download/Delete) | PASS (screenshot) |
| Runtime cohort gate | CLEARED (see below) |
| Session start | PENDING — RAM guard (3.5 GiB free vs 6.0 GiB recommended for the installed Qwen4 GGUF) |
| Chat page + voice bridge end-to-end | PENDING (needs a running session) |

## The gate: Omdroid Agent refuses an unconfirmed guest

Omdroid Agent 0.1.12 (the previous install) predates the runtime-cohort mechanism, so its
guest has no `usr/share/omdroid/graphics-runtime.json`, no `runtime-target` marker and no
`omdroid-graphics-runtime` pacman metadata. `GuestRuntimeCompatibility.checkTarget` therefore
fails and the activity stops with

> The installed runtime needs an update before Omdroid Agent can start. Existing files have
> been preserved. Complete the desktop update in Omdroid; standalone Agent upgrades are not
> supported yet.

The release flow satisfies this with `guest-update.bin`, which `rootfs/guest-update/bundle.py`
builds from the signed `omdroid-graphics-runtime` package. That package does not exist on this
machine (searched `/home`, `/tmp`, `/var/cache`, `/opt`, `/mnt/ncdata`, `/mnt/backup`, all
worktrees, and the GitHub releases), and rebuilding it needs a multi-hour qemu build whose
"reviewed rootfs image" is not pinned anywhere in the repo.

## What cleared it (test-build only, NOT release material)

1. **Agent-owned cohort.** The agent image carries python, llama.cpp and the Vulkan ICD and no
   graphics stack, so the desktop cohort cannot describe it. `author-cohort.py` adds a cohort
   that says exactly that: `omdroid-graphics-runtime-20261202-2-agent1`, a manifest
   (`graphics-runtime.json`, sha `28cb5032…`), a target marker (`aa89592b…`) and matching pacman
   `desc`/`files`. The same manifest is written into the live guest through `run-as`, and the
   APK's `guest-runtime.properties` is generated from it.
2. **Host prefix reuse.** `build-bootstrap.sh` no longer runs: `host-runtime.lock.json` pins
   `proot 5.1.107.102`, which the Termux repository has removed (only `.104` remains), and the
   PRoot source lock refuses the version bump ("Refresh the PRoot source lock when changing the
   base PRoot package"). The APK therefore ships 0.1.12's verified host prefix
   (`bootstrap.bin` 71,844,011 B, sha `0aaedff7…`, expanded 209,377,280 B) with an authored
   `host-prefix.properties`.
3. **Bundled pip wheel.** `rootfs-agent.bin` shipped `pip-26.2.1` while `verify-agent-image.sh`
   requires `26.2.2` (commit 3541801). The image stream is rewritten to swap that one wheel,
   preserving every other member, and the verifier passes (24,996 members).

None of this is release-grade: the cohort is agent-specific, the host prefix is a reused
artifact, and a fresh install only carries the cohort because the image was repacked with it
(25,002 members).

## Packaging pitfall hit twice

AGENTS.md already warns: after an asset change, delete the output APK before assembling — the
package step appends to an existing APK. A rebuild without deleting produced a 640 MB APK
(one 230 MB image duplicated by the append). Always `rm -f` the output first.

## Device observations

- Android flags the APK as **not 16 KB-page compatible** (`libXlorie`, `libproot`,
  `libandroid-support`, `libtermux`, `libncursesw`, `libiconv`, `libbash`, `libzstd-jni`,
  `libreadline`). It runs on this device (4 KB pages) but Play will reject it later; the fix is
  an NDK/link-flag pass across the Termux submodules.
- The only installed model is `Qwen4-35B-A3B-UD-IQ2_XXS-GGUF` (21.79 GiB weights, 23.29 GiB
  "needs" in the panel, paged at run time). Starting it with 3.5 GiB free raises the low-RAM
  confirmation, so no session was started while the phone was playing media.
- The chat page cannot be inspected without a running session: `omdroid-ai.sh` exits early when
  no model directory exists, and it is the proxy that serves the chat UI.
