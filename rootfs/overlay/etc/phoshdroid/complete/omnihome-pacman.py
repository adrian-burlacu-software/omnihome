#!/usr/bin/env python3
"""pacman for the Omnihome guest: install new packages, never move installed ones.

start.sh links this as /usr/local/bin/pacman, ahead of /usr/bin/pacman on the
session's PATH (and sudo keeps PATH), so `sudo pacman ...`, Omarchy's Install
package menu, makepkg -s and yay all come through here.

Why: the guest is an image snapshot. Hyprland, aquamarine and Mesa in /opt are
builds pinned against the image's own libraries, so upgrading part of the
system can stop the desktop from starting, and Arch Linux ARM keeps no dated
archive to pin pacman to. What is safe is installing packages that need
nothing newer than what is installed. So:

  -Su / -Syu (any sysupgrade)   refused, with the reason
  -S <targets> (install)        the sync databases are downloaded first when
                                -y is given or the last refresh is older than
                                REFRESH_HOURS (a stale database names package
                                files the mirrors no longer have: 404s), then
                                the transaction is previewed with --print, and
                                refused if it would upgrade any installed
                                package; otherwise it runs as asked (minus -y,
                                already done)
  anything else                 /usr/bin/pacman unchanged (-S queries such as
                                -Ss and -Si, -Sy alone, -Q, -R, -U, ...)

On purpose anyway: sudo env OMDROID_ALLOW_UPGRADE=1 pacman ... - the same switch
Omdroid's root broker (omdroid-rootd.py) already uses for the -Syu it refuses
behind sudo; this guard adds the -S half, which the broker lets through. The
refusal says
"could not satisfy dependencies" so the yay shim's fallback still sees a
dependency problem.
"""
import os
import subprocess
import sys
import time

REAL = os.environ.get("OMNIHOME_REAL_PACMAN", "/usr/bin/pacman")
SYNC_DIR = os.environ.get("OMNIHOME_PACMAN_SYNC_DIR", "/var/lib/pacman/sync")
REFRESH_HOURS = 6
# When this guard last downloaded the databases. Not the database files' own times: the
# image's are stamped with its unpack time, newer than the mirrors' copies, so a plain
# -Sy (If-Modified-Since) keeps the image's old lists forever. The guard always forces
# the download (-Syy) and keeps its own clock.
STAMP = os.path.join(os.path.dirname(SYNC_DIR.rstrip("/")), "omnihome-refreshed")

# Options whose value is the next argument (so it is not a target).
VALUE_OPTIONS = {
    "-b", "--dbpath", "-r", "--root", "--arch", "--cachedir", "--color", "--config",
    "--gpgdir", "--hookdir", "--logfile", "--sysroot", "--ignore", "--ignoregroup",
    "--assume-installed", "--overwrite", "--print-format",
}
OPERATION_LONG = {
    "--sync": "S", "--upgrade": "U", "--remove": "R", "--query": "Q",
    "--database": "D", "--files": "F", "--deptest": "T", "--version": "V", "--help": "h",
}
# -S flags that make it a query, a download or a cache job, never an install.
QUERY_SHORT = set("silgcpw")
QUERY_LONG = {"--search", "--info", "--list", "--groups", "--clean", "--print", "--downloadonly"}


class Parsed:
    def __init__(self):
        self.operation = None
        self.refresh = 0
        self.sysupgrade = 0
        self.query = False
        self.targets = []


def parse(args):
    p = Parsed()
    skip = False
    only_targets = False
    for arg in args:
        if skip:
            skip = False
            continue
        if only_targets or not arg.startswith("-") or arg == "-":
            p.targets.append(arg)
            continue
        if arg == "--":
            only_targets = True
            continue
        if arg.startswith("--"):
            name = arg.split("=", 1)[0]
            if name in OPERATION_LONG:
                p.operation = p.operation or OPERATION_LONG[name]
            elif name == "--refresh":
                p.refresh += 1
            elif name == "--sysupgrade":
                p.sysupgrade += 1
            elif name in QUERY_LONG:
                p.query = True
            if "=" not in arg and name in VALUE_OPTIONS:
                skip = True
            continue
        if arg in VALUE_OPTIONS:
            skip = True
            continue
        for ch in arg[1:]:
            if ch in "SURQDFTV" and p.operation is None:
                p.operation = ch
            elif ch == "y":
                p.refresh += 1
            elif ch == "u":
                p.sysupgrade += 1
            elif ch in QUERY_SHORT:
                p.query = True
    return p


def without_refresh(args):
    """The arguments minus -y / --refresh (the guard refreshes first itself)."""
    out = []
    skip = False
    only_targets = False
    for arg in args:
        if skip or only_targets:
            out.append(arg)
            skip = False
            continue
        if arg == "--":
            only_targets = True
        elif arg == "--refresh":
            continue
        elif arg.startswith("--"):
            if "=" not in arg and arg in VALUE_OPTIONS:
                skip = True
        elif arg.startswith("-") and arg != "-":
            if arg in VALUE_OPTIONS:
                skip = True
            else:
                arg = "-" + arg[1:].replace("y", "")
                if arg == "-":
                    continue
        out.append(arg)
    return out


def stale():
    try:
        return time.time() - os.stat(STAMP).st_mtime > REFRESH_HOURS * 3600
    except OSError:
        return True


def refresh():
    code = subprocess.run([REAL, "-Syy"]).returncode
    if code == 0:
        try:
            with open(STAMP, "w"):
                pass
        except OSError:
            pass
    return code


def installed_versions(names):
    if not names:
        return {}
    run = subprocess.run([REAL, "-Q", "--"] + names, capture_output=True, text=True)
    out = {}
    for line in run.stdout.splitlines():
        parts = line.split()
        if len(parts) == 2:
            out[parts[0]] = parts[1]
    return out


def allowed():
    return os.environ.get("OMDROID_ALLOW_UPGRADE") == "1"


def say(text):
    sys.stderr.write(text.rstrip("\n") + "\n")


def refuse_sysupgrade():
    say(
        "error: Omnihome does not do system upgrades from inside the desktop.\n"
        "  The desktop's Hyprland, aquamarine and Mesa in /opt are built against the\n"
        "  image's exact libraries; upgrading them can stop the desktop from starting.\n"
        "  The app and its desktop are updated together with `omarchy update`.\n"
        "  New packages install normally: sudo pacman -S <package>\n"
        "  To upgrade anyway, at your own risk: sudo env OMDROID_ALLOW_UPGRADE=1 pacman -Syu"
    )
    return 1


def refuse_upgrades(upgrades):
    say("error: could not satisfy dependencies without upgrading installed packages:")
    for name, old, new in upgrades:
        say(f"  {name} {old} -> {new}")
    say(
        "  Omnihome keeps installed packages at the image's versions: the desktop's\n"
        "  Hyprland, aquamarine and Mesa in /opt are built against them, and upgrading\n"
        "  part of the system can stop the desktop from starting.\n"
        "  Instead: a static build or AppImage from the project's releases in ~/.local/bin,\n"
        "  or wait for an Omnihome update that moves the base system.\n"
        "  To install anyway, at your own risk: sudo env OMDROID_ALLOW_UPGRADE=1 pacman ..."
    )
    return 1


def main(args):
    p = parse(args)
    if p.operation != "S":
        os.execv(REAL, [REAL] + args)
    if p.sysupgrade and not allowed():
        return refuse_sysupgrade()
    if p.query or not p.targets or p.sysupgrade:
        os.execv(REAL, [REAL] + args)

    rest = without_refresh(args)
    if p.refresh or stale():
        code = refresh()
        if code != 0:
            return code

    preview = subprocess.run(
        [REAL] + rest + ["--print", "--print-format", "%n %v", "--noconfirm"],
        capture_output=True,
        text=True,
    )
    if preview.returncode != 0:
        sys.stdout.write(preview.stdout)
        sys.stderr.write(preview.stderr)
        return preview.returncode
    planned = {}
    for line in preview.stdout.splitlines():
        parts = line.split()
        if len(parts) == 2 and not line.startswith(("::", "warning:", "error:")):
            planned[parts[0]] = parts[1]
    have = installed_versions(sorted(planned))
    upgrades = [(n, have[n], v) for n, v in sorted(planned.items()) if n in have and have[n] != v]
    if upgrades and not allowed():
        return refuse_upgrades(upgrades)
    os.execv(REAL, [REAL] + rest)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
