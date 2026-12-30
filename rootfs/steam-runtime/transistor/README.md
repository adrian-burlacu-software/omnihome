# Transistor on Omdroid Home 11.10

This optional profile was tested on a Xiaomi 25091RP04G tablet with a 4 KiB
ARM64 guest and an Adreno 830. It targets the Linux build 19223368 of
Transistor, Steam app 237930. With Steam already running, Android Play
reached **Press Any Key** in about a minute. The test stopped there. No
profile selection, gameplay, audible quality or save round-trip was tested.

The test tablet already has the profile. This kit is for reproducing it
on the same build. Never replace a custom launch option or another game's
files. Restore the original option before removing the profile.

## How it works

Steam still starts the game from the user's own library and runs its
launcher and reaper. The profile recognizes only the recorded FEX, Soldier,
Scout and Linux shell command for Transistor. It starts the exact Linux
x86-64 executable selected by the game's script using the pinned Debian
Box64 build. Steam's manifests, client, runtimes and game files stay intact.
The system FEX root and global Steam compatibility settings stay unchanged.

The child gets a private home directory for its SDK lookup. Its config,
cache, data paths, Steam directory and command pipe point back to the
user's regular guest. The real x86-64 steamclient.so comes from the installed
ARM64 Steam client. The [pthread helper](pthread/README.md) handles an
unavailable self-query using the calling thread's actual mutex list. The
profile keeps Omdroid's existing IPC library in the process. It restores
Omdroid's desktop graphics selection, uses the managed Mesa library directory
and routes FMOD through the ARM64 Steam runtime's ALSA PulseAudio plug-in to
Omdroid's existing output. Only this game's process tree uses that ALSA config.

## Reproduce with local files

Use an intact Omdroid Home 11.10 installation with Steam signed in, the
Linux game installed in the default library and its standard runtime setup
complete. Leave all Steam permissions and Cloud choices with the player.

1. Prepare two local files named `box64` and `libmvec.so.1`. The existing
   `rootfs/overlay/etc/phoshdroid/complete/steam_play.py` list named
   `FILES` gives the reviewed archives, members and hashes. Only those
   two extracted files are required. The installer takes a local directory.
   It has no download step. No Valve or game content is supplied here.
2. Verify the distribution checksums. In the guest, from this folder,
   run `python3 -I install.py /path/to/inputs`. This stages a new directory
   under `~/.local/share/omdroid/games/237930` and prints the launch option.
   It refuses an existing destination. Keep games closed during setup.
3. In Omdroid Home open **Games → Steam Library → Manage · Transistor →
   Properties in Steam → General**. If Launch Options was blank, set it to
   exactly the printed line. On this tablet it is
   `/home/omarchy/.local/share/omdroid/games/237930/play %command%`.
4. Close Properties and use **Play · Transistor** in Android. A Steam
   process alone does not prove that the game opened. Check the title
   screen. Do not advance past it during a save-preserving test.

Steam updates can change the launch command, runtime layout or build.
An unrecognized build, missing library or changed command stops the launcher.
Keep this setting on this tablet only. If Steam offers the same setting on
a computer without this launcher, clear the field there.

## Undo

Close Transistor. In the same game properties, restore the previous Launch
Options field, blank on the test tablet. The profile is then inactive.
Keep its directory if in doubt. It contains links to user data. Never
follow those links during removal. No global configuration or APK rollback
is needed. Clearing the option restores the original FEX path, which failed
on this 11.10 installation.

## Verification

In the source snapshot run
`python3 -B -m unittest discover -s docs/omarchy/tools -p 'test_steam*.py'`.
The nine profile tests use fixtures. The ARM64 helper has a separate
diskless VM harness and seven checks. See `pthread/README.md` for inputs.
The device trial used the same files staged individually. The installer's
publication and refusal behavior were tested with fixtures.
