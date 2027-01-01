# Steam on Android · experimental IPC support

The Fold returned ENOSYS for semget and shmget. Steam waited indefinitely
before writing its first update log. A temporary, session-specific library
let Valve’s updater install and verify the full ARM64 client. The next failure during startup was a SIGSEGV in steamclient.so.
The same guest returned ENOSYS for get_robust_list(0), even though its
glibc robust mutexes work. Making that query unavailable in a disposable
ARM64 guest reproduced the failure. With only the main process fixed, the
web helper kept exiting. Both executables require the compatibility code.

The Steam launcher checks the kernel result and the library’s digest. It
adds the library to the client environment only for systems without SysV
semaphores. Each launch uses a fresh private directory. The session can
synchronize processes with shared memory, lock-protected counters and futex
waits. A PID-based check recovers semaphore adjustments from exited owners.
The preload also loads Xrandr early for the updater on Android. The launcher
leaves Steam’s optional HTTP libraries off the Arch library search path.

## Current thread lock list

The bundled `robust.c` handles a narrow ARM64 glibc case. The caller must be
`steam`, `steamwebhelper` or the `steamclient.so` module running inside
another process such as Wine. Only a self-query with pid zero that returns
ENOSYS is eligible. The normal syscall runs first. All other results, including
permission errors, pass through. The helper uses a private robust pthread
mutex to identify the current thread's glibc list, checks the ARM64 layout
and releases the mutex before returning. No replacement list is registered.
The client must provide valid output pointers. This relies on the pinned
glibc layout and requires retesting on glibc or Steam upgrades.

Run `test-robust.c` in an isolated ARM64 glibc guest where the native query
works and seccomp filtering is available. The test imposes restrictions
only in its own threads. The numbers select success, EPERM or ENOSYS.

```sh
set -eu
d=$(mktemp -d)
so="$PWD/rootfs/overlay/etc/phoshdroid/complete/steam-ipc-arm64.so"
cc -pthread -Wall -Wextra -Werror -O2 rootfs/steam-runtime/test-robust.c -o "$d/steam"
ln "$d/steam" "$d/steamwebhelper"
ln "$d/steam" "$d/unrelated"
for name in steam steamwebhelper unrelated; do
    mode=0
    if [ "$name" = unrelated ]; then mode=38; fi
    LD_PRELOAD="$so" "$d/$name" "$mode"
    LD_PRELOAD="$so" "$d/$name" 1
done
cc -O2 -fPIC -shared -DTEST_SHARED_CALLER -fno-optimize-sibling-calls \
   rootfs/steam-runtime/test-robust.c -o "$d/steamclient.so"
ln "$d/steamclient.so" "$d/other.so"
for module in steamclient.so other.so; do
    mode=0
    if [ "$module" = other.so ]; then mode=38; fi
    LD_PRELOAD="$so" "$d/unrelated" "$mode" "$d/$module"
    LD_PRELOAD="$so" "$d/unrelated" 1 "$d/$module"
done
rm "$d/steam" "$d/steamwebhelper" "$d/unrelated" "$d/steamclient.so" "$d/other.so"
rmdir "$d"
```

## Rebuild

Pass a clean, extracted ARM64 Arch guest as a sysroot, including its development
headers, to `./rootfs/steam-runtime/build-ipc.sh /path/to/arch-root`. This uses
Clang and LLD. Verify the resulting file against the size and SHA-256 pinned in
`rootfs/overlay/etc/phoshdroid/complete/steam_arm64.py`. Compiler changes can
affect the resulting bytes. Review any change before adjusting the pinned values.

Run the Python guest unit tests in `docs/omarchy/tools`. For the IPC smoke test
use a clean Linux environment or disposable VM with Python and a matching ABI.

```bash
set -eu
d=$(mktemp -d)
trap 'rm -f "$d/state" && rmdir "$d"' EXIT
cc -Wall -Wextra -Werror -shared -fPIC -pthread rootfs/steam-runtime/ipc3.c -o "$d/test.so"
OMDROID_STEAM_IPC="$d" LD_PRELOAD="$d/test.so" timeout 15 python3 rootfs/steam-runtime/test-ipc.py
rm -f "$d/test.so"
```

The compatibility code implements a limited subset of SysV IPC. No IPC
namespaces, kernel permission management, system-wide key visibility or message
queues are provided. It supports 1,024 sets of up to 32 semaphores, 12 undo
owners per set, and memory segments up to 256 MiB. It cannot guarantee cleanup
after a killed process, PID reuse or a crashed lock owner. Shared segments with
fixed address requirements and reattachment after IPC_RMID are unsupported.
Keep test data and untrusted apps apart. Use the library only for this experiment.

## Web helper connections

After the crash was fixed, Steam could run seven web helpers while
showing an unexpected transport error (0x3008). Its logs reported a
missing `lsof`. When the system TCP table is readable, the client
prefers an installed tool. For a guest without one, the launcher adds
Valve's ARM64 `lsof` and its missing `libselinux.so.1` dependency to
the private launch directory. The desktop environment stays unchanged.

Android may restrict the system TCP table. In the IPC profile, if a
one-byte read of that table fails or returns nothing, Steam instead gets
a private command for its exact loopback listing query. On a local
connection, the compatibility library in Steam and steamwebhelper starts
a per-process listener in the private session directory. Each listener
can report the two ports of its own established IPv4 loopback TCP sockets
(including IPv4-mapped addresses). It reads those numbers from live file
descriptors on demand. It never sends traffic contents or file descriptors.

The command checks the kernel's peer PID and UID, then reads the responding
process's name and parent from its status file. It reports the effective
guest UID shared by the participants. A stale or ambiguous result, a
non-loopback address, a process outside the supported set, or an unsupported
query produces no match. Steam still performs its own connection checks.
This requires Unix seqpacket sockets, access to each process's own
descriptors and permission to read the status of the app's child processes.
The session directory is temporary. Other programs running as the same
user in the guest share the app's trust boundary.

To exercise real loopback connections from disposable processes in the
ARM64 guest, run the following with a private working directory.

```sh
python3 -I rootfs/steam-runtime/test-loopback.py rootfs/overlay/etc/phoshdroid/complete
```

The test compares the owner, parent and endpoints to the processes and
sockets it created. It checks an unrelated program, a different port,
a non-loopback query, closing the socket and exiting the process.

If a listener cannot be registered, a later loopback connection retries.
Old names are skipped, leaving cleanup to the launch directory owner.
The test also forces that recovery path.
