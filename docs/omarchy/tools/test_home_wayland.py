#!/usr/bin/env python3
"""Exercise the actual Wayland protocol against ARM64 clients, using an in-memory display.

Build docs/omarchy/home-wayland-lab/build.sh first. Linux needs bwrap with
temporary overlays plus native AArch64 or a binfmt_misc QEMU interpreter.
Use a disposable, freshly extracted Omdroid desktop guest without personal files.
This checks the Kotlin server, JNI and guest protocol. Android activities,
PRoot, SurfaceFlinger, physical input and display performance are outside it.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time


ROOT = Path(__file__).resolve().parents[3]
SERVER = ROOT / "docs/omarchy/home-wayland-lab/serve.sh"
OVERLAY = ROOT / "rootfs/overlay/etc/phoshdroid"
BASELINE = ROOT / "app/src/homePreview/assets/home-apps.json"


def guest_command(guest, runtime, desktop_id, mounts=()):
    env = dict(
        HOME="/home/omarchy", USER="omarchy", LOGNAME="omarchy", LANG="C.UTF-8", LC_ALL="C.UTF-8",
        PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", TMPDIR="/tmp",
        TERM="xterm-256color", WAYLAND_DISPLAY="wayland-0", WAYLAND_DEBUG="client",
        XDG_RUNTIME_DIR="/run/user/1000", XDG_SESSION_TYPE="wayland",
        OMARCHY_PATH="/usr/share/omarchy", OMARCHY_PROOT="1", OMARCHY_GPU_MODE="software",
        OMDROID_GPU="software", OMDROID_GPU_SOURCE="setting",
        MESA_LOADER_DRIVER_OVERRIDE="swrast", GALLIUM_DRIVER="llvmpipe", LIBGL_ALWAYS_SOFTWARE="1",
        LD_LIBRARY_PATH="/opt/omarchy-android/mesa/root/usr/lib",
        LIBGL_DRIVERS_PATH="/opt/omarchy-android/mesa/root/usr/lib/dri",
    )
    args = [
        "bwrap", "--unshare-all", "--die-with-parent", "--new-session", "--uid", "1000", "--gid", "1000",
        "--clearenv", "--overlay-src", guest, "--tmp-overlay", "/", "--dev", "/dev", "--proc", "/proc",
        "--tmpfs", "/tmp", "--tmpfs", "/dev/shm", "--bind", runtime, "/run/user/1000",
        "--ro-bind", OVERLAY, "/etc/phoshdroid", "--chdir", "/home/omarchy",
        "--ro-bind", "/dev/null", "/usr/share/dbus-1/services/org.freedesktop.portal.Desktop.service",
    ]
    for local, remote in mounts:
        args.extend(["--ro-bind", local, remote])
    for key, value in env.items():
        args.extend(["--setenv", key, value])
    return args + ["--", "/usr/bin/dbus-run-session", "--", "/usr/bin/bash",
                   "/etc/phoshdroid/complete/home-window.sh", desktop_id]


def check_shortcuts(guest):
    """Simulate guest package updates and higher-priority XDG overrides in temporary overlays."""
    with tempfile.TemporaryDirectory() as runtime:
        work = Path(runtime)
        stub = work / "omacalc"
        stub.write_text('#!/usr/bin/bash\nprintf "%s\\n" "$@" > "$XDG_RUNTIME_DIR/args"\n')
        stub.chmod(0o700)
        output = work / "args"
        entry = work / "omacalc.desktop"
        system = "/usr/share/applications/omacalc.desktop"
        user = "/home/omarchy/.local/share/applications/omacalc.desktop"

        def launch(*mounts):
            output.unlink(missing_ok=True)
            cmd = guest_command(guest, runtime, entry.name, [(stub, "/usr/bin/omacalc"), *mounts])
            return subprocess.run(cmd, timeout=20, capture_output=True)

        # A stock selection succeeds even when the GIO Python helper is unavailable.
        stock = launch((guest / "usr/bin/false", "/etc/phoshdroid/complete/home-app.py"))
        if stock.returncode or output.read_bytes() != b"\n":
            raise RuntimeError(f"Expected direct launch: {stock.stderr!r}")
        entry.write_text('[Desktop Entry]\nType=Application\nName=Calculator\nExec=omacalc "two words" %U\n')
        for target in [system, user]:
            changed = launch((entry, target))
            if changed.returncode or output.read_bytes() != b"two words\n":
                raise RuntimeError(f"Override ignored for {target}: {changed.stderr!r}")
        entry.write_text("[Desktop Entry]\nType=Application\nName=Calculator\nExec=omacalc\nHidden=true\n")
        hidden = launch((entry, user))
        if hidden.returncode != 76 or output.exists() or b"no longer installed or visible" not in hidden.stderr:
            raise RuntimeError(f"Hidden entry was not rejected: {hidden.stderr!r}")
        # Entries outside the ten direct launchers use the same registry and GIO expansion.
        terminal = "/home/omarchy/.local/share/applications/guest-cli.desktop"
        entry.write_text('[Desktop Entry]\nType=Application\nName=CLI Test\nTerminal=true\n'
                         'Exec=omacalc "two words" %c %% %F\n')
        cmd = guest_command(guest, runtime, "guest-cli.desktop", [(stub, "/usr/bin/foot"), (entry, terminal)])
        launched = subprocess.run(cmd, timeout=20, capture_output=True)
        if launched.returncode or output.read_bytes() != b"--\nomacalc\ntwo words\nCLI Test\n%\n":
            raise RuntimeError(f"Terminal arguments changed: {launched.stderr!r}")
        for key, status in (("Docker.desktop", 72), ("qvidcap.desktop", 73), ("omaview.desktop", 75)):
            result = subprocess.run(guest_command(guest, runtime, key), timeout=20, capture_output=True)
            if result.returncode != status:
                raise RuntimeError(f"{key} expected {status}, got {result.returncode}: {result.stderr!r}")
    print("PASS direct launch, changed and hidden entries, Foot arguments and missing dependencies", flush=True)


def probe(guest, results, desktop_id, interactive, media=None):
    name = desktop_id.removesuffix(".desktop")
    frame = results / (name + ".ppm")
    output = results / (name + ".log")
    error = results / (name + "-guest.log")
    with tempfile.TemporaryDirectory() as work, output.open("w") as log, error.open("w") as details:
        if media:
            shutil.copyfile(media, Path(work) / "input")
        socket = Path(work) / "wayland-0"
        env = os.environ.copy()
        env.pop("WL_EXERCISE", None)
        if name == "foot":
            # Closing a live terminal hangs up its shell and returns status 1.
            env["WL_EXERCISE"] = "exit"
        elif name == "nvim":
            env["WL_EXERCISE"] = "nvim"
        elif interactive and name == "omacalc":
            env["WL_EXERCISE"] = "calculator"
        server = subprocess.Popen([SERVER, socket, frame], env=env, stdout=log, stderr=subprocess.STDOUT)
        client = None
        try:
            until = time.monotonic() + 10
            while "READY" not in output.read_text():
                if time.monotonic() >= until or server.poll() is not None:
                    raise RuntimeError(f"Compositor failed to start. See {output}")
                time.sleep(0.05)
            client = subprocess.Popen(guest_command(guest, work, desktop_id), stdout=details, stderr=subprocess.STDOUT)
            server.wait(timeout=50)
            client.wait(timeout=6)
        finally:
            for process in (client, server):
                if process and process.poll() is None:
                    process.kill()
                    process.wait()
    trace = output.read_text()
    hangup = (name == "btop" and client.returncode == 1 and "FRAME foot" in trace
              and "slave exited with signal 1 (Hangup)" in error.read_text())
    success = (server.returncode == 0 and (client.returncode == 0 or hangup) and "FRAME " in trace
               and re.search(r"PIXELS \d+x\d+ varying=[1-9]\d*", trace) and frame.is_file()
               and frame.stat().st_size >= 960 * 640 * 3)
    if interactive and name == "omacalc":
        first = results / (name + ".ppm.touch.ppm")
        success = (success and first.is_file() and first.read_bytes().startswith(b"P6\n1280 720\n")
                   and frame.read_bytes().startswith(b"P6\n960 640\n"))
    print("PASS" if success else "FAIL", name, "server", server.returncode, "guest", client.returncode,
          "log", output, flush=True)
    return bool(success)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("guest", help="Extracted desktop guest", type=Path)
    parser.add_argument("results", help="New directory for framebuffer snapshots and traces", type=Path)
    parser.add_argument("--interactive", action="store_true",
                        help="Exercise Calculator input and resize. Inspect its snapshots for 42 then 43.")
    parser.add_argument("--extended", action="store_true",
                        help="Exercise extra stock launchers and Vector Run. The bundled btop icon is the test image.")
    parser.add_argument("--video", type=Path,
                        help="Also stage a short test video for mpv and Omacut. Use a local disposable fixture.")
    args = parser.parse_args()
    if args.video and not args.video.is_file():
        parser.error("Missing video fixture")
    if not (SERVER.parent / ".build/test.jar").is_file():
        parser.error("Run docs/omarchy/home-wayland-lab/build.sh first")
    if not (args.guest / "usr/bin/dbus-run-session").is_file():
        parser.error("Expected an extracted ARM64 Omarchy desktop rootfs")
    catalog = json.loads(BASELINE.read_text())
    entries = [a["id"] for a in catalog if a["window"]]
    media = {}
    if args.extended:
        entries.extend(("btop.desktop", "lstopo.desktop", "qv4l2.desktop", "vector-run.desktop"))
        entries.append(next(a["id"] for a in catalog if a["name"] == "Disk Usage"))
        for key in ("imv.desktop", "omaview.desktop", "omasnap.desktop"):
            media[key] = args.guest / "usr/share/icons/hicolor/48x48/apps/btop.png"
    if args.video:
        media.update({"mpv.desktop": args.video, "omacut.desktop": args.video})
    entries.extend(media)
    if not entries or not all(re.fullmatch(r"[\w+.-]{1,180}\.desktop", entry) for entry in entries):
        parser.error("Missing or invalid bundled window IDs")
    args.results.mkdir(parents=True)
    check_shortcuts(args.guest.resolve())
    passed = [probe(args.guest.resolve(), args.results.resolve(), key, args.interactive, media.get(key))
              for key in entries]
    return 0 if all(passed) else 1


if __name__ == "__main__":
    raise SystemExit(main())
