#!/usr/bin/env python3
"""pacman for the Omnihome guest: upgrades that keep the desktop's graphics working.

start.sh links this as /usr/local/bin/pacman, ahead of /usr/bin/pacman on the
session's PATH (and sudo keeps PATH), so `sudo pacman ...`, Omarchy's Install
package menu, makepkg -s and yay all come through here.

Why: Hyprland, aquamarine and Mesa in /opt, and the app's own binaries in
/etc/phoshdroid, are builds made against particular versions of the guest's
libraries. The package omdroid-graphics-runtime owns /opt and declares the
library versions (sonames) it needs, so pacman itself refuses an upgrade that
would take one away. The mirrors are Omarchy's stable channel: tested batches
of Arch Linux ARM, not the rolling repos. So (the tripwire):

  -Su / -Syu (any sysupgrade)   the databases are refreshed, the upgrade is
                                previewed with --print, and every package whose
                                new version would take away a library version
                                the graphics need is held back (--ignore), with
                                the reason: either pacman says so (the graphics
                                package's dependencies) or the app's own ELFs in
                                /etc/phoshdroid need a soname the new version no
                                longer provides. A package whose new version
                                needs a held one is held too. Everything else is
                                upgraded. When no consistent set remains, nothing
                                changes and pacman's own error is shown. Held
                                packages move once Omnihome ships graphics built
                                against their new versions.
  -S <targets> (install)        the sync databases are downloaded first when
                                -y is given or the last refresh is older than
                                REFRESH_HOURS (a stale database names package
                                files the mirrors no longer have: 404s), then
                                the transaction is previewed with --print, and
                                refused if it would upgrade any installed
                                package (a partial upgrade): `omarchy update`
                                first, then the install
  anything else                 /usr/bin/pacman unchanged (-S queries such as
                                -Ss and -Si, -Sy alone, -Q, -R, -U, ...)

Without the tripwire, on purpose: sudo env OMDROID_ALLOW_UPGRADE=1 pacman ... - the same switch
Omdroid's root broker (omdroid-rootd.py) already uses for the -Syu it refuses
behind sudo; this guard adds the -S half, which the broker lets through. The
refusal says
"could not satisfy dependencies" so the yay shim's fallback still sees a
dependency problem.
"""
import os
import re
import struct
import subprocess
import sys
import tarfile
import time

REAL = os.environ.get("OMNIHOME_REAL_PACMAN", "/usr/bin/pacman")
SYNC_DIR = os.environ.get("OMNIHOME_PACMAN_SYNC_DIR", "/var/lib/pacman/sync")
REFRESH_HOURS = 6
# When this guard last downloaded the databases. Not the database files' own times: the
# image's are stamped with its unpack time, newer than the mirrors' copies, so a plain
# -Sy (If-Modified-Since) keeps the image's old lists forever. The guard always forces
# the download (-Syy) and keeps its own clock.
STAMP = os.path.join(os.path.dirname(SYNC_DIR.rstrip("/")), "omnihome-refreshed")
LOCAL_DIR = os.environ.get("OMNIHOME_PACMAN_LOCAL_DIR", os.path.join(os.path.dirname(SYNC_DIR.rstrip("/")), "local"))
# The app's own builds, not owned by any package: their sonames are checked by the guard.
APP_ELF_DIRS = os.environ.get("OMNIHOME_APP_ELF_DIRS", "/etc/phoshdroid").split(":")
# Directories whose libraries the app ships itself (a soname found there needs no package).
APP_LIB_DIRS = os.environ.get(
    "OMNIHOME_APP_LIB_DIRS", "/etc/phoshdroid:/opt/omarchy-android").split(":")
MAX_ROUNDS = 25
GRAPHICS = "omdroid-graphics-runtime"  # owns /opt's Hyprland, aquamarine and Mesa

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


# ----- the tripwire -----------------------------------------------------------------------------

def parse_desc(text):
    """A pacman database `desc` file as {FIELD: [lines]}."""
    out, key = {}, None
    for line in text.splitlines():
        if line.startswith("%") and line.endswith("%") and len(line) > 2:
            key = line[1:-1]
            out[key] = []
        elif line and key:
            out[key].append(line)
    return out


def soname_provides(desc):
    """{'libfoo.so': '13'} from PROVIDES entries such as libfoo.so=13-64."""
    out = {}
    for entry in desc.get("PROVIDES", []):
        m = re.match(r"^(lib[^=<>]*\.so)=([^-\s]+)", entry)
        if m:
            out[m.group(1)] = m.group(2)
    return out


def local_packages():
    """name -> desc of every installed package."""
    out = {}
    try:
        names = os.listdir(LOCAL_DIR)
    except OSError:
        return out
    for entry in names:
        try:
            with open(os.path.join(LOCAL_DIR, entry, "desc")) as fh:
                desc = parse_desc(fh.read())
        except OSError:
            continue
        if desc.get("NAME"):
            out[desc["NAME"][0]] = desc
    return out


def sync_packages(names):
    """name -> desc in the first sync database that has it (pacman's repository order)."""
    wanted, out = set(names), {}
    if not wanted:
        return out
    order = repo_order()
    try:
        files = sorted(f for f in os.listdir(SYNC_DIR) if f.endswith(".db"))
    except OSError:
        return out
    files.sort(key=lambda f: order.index(f[:-3]) if f[:-3] in order else len(order))
    for db in files:
        try:
            with tarfile.open(os.path.join(SYNC_DIR, db)) as tar:
                for member in tar:
                    if not member.name.endswith("/desc"):
                        continue
                    name = member.name.split("/")[0].rsplit("-", 2)[0]
                    if name not in wanted or name in out:
                        continue
                    desc = parse_desc(tar.extractfile(member).read().decode("utf-8", "replace"))
                    if desc.get("NAME", [""])[0] == name:
                        out[name] = desc
        except (OSError, tarfile.TarError):
            continue
    return out


def repo_order():
    try:
        with open(os.environ.get("OMNIHOME_PACMAN_CONF", "/etc/pacman.conf")) as fh:
            return [m.group(1) for m in re.finditer(r"^\[([^\]]+)\]", fh.read(), re.M) if m.group(1) != "options"]
    except OSError:
        return []


def elf_needed(path):
    """DT_NEEDED sonames of a 64-bit little-endian ELF, or None when it is not one."""
    try:
        with open(path, "rb") as fh:
            data = fh.read()
    except OSError:
        return None
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return None
    shoff, = struct.unpack_from("<Q", data, 0x28)
    shentsize, shnum = struct.unpack_from("<HH", data, 0x3A)
    sections = []
    for i in range(shnum):
        off = shoff + i * shentsize
        if off + 64 > len(data):
            return None
        sh_type, = struct.unpack_from("<I", data, off + 4)
        sh_offset, sh_size = struct.unpack_from("<QQ", data, off + 0x18)
        sh_link, = struct.unpack_from("<I", data, off + 0x28)
        sections.append((sh_type, sh_offset, sh_size, sh_link))
    needed = []
    for sh_type, offset, size, link in sections:
        if sh_type != 6 or link >= len(sections):  # SHT_DYNAMIC
            continue
        str_off = sections[link][1]
        for pos in range(offset, offset + size - 15, 16):
            tag, val = struct.unpack_from("<qQ", data, pos)
            if tag == 0:
                break
            if tag == 1:  # DT_NEEDED
                end = data.find(b"\0", str_off + val)
                needed.append(data[str_off + val:end].decode("utf-8", "replace"))
    return needed


def app_sonames():
    """Sonames the app's own ELFs need from packages: {'libfoo.so': {'13': [user, ...]}}."""
    shipped, wants = set(), {}
    for root in APP_LIB_DIRS:
        for top, _dirs, files in os.walk(root):
            shipped.update(files)
    for root in APP_ELF_DIRS:
        for top, _dirs, files in os.walk(root):
            for name in files:
                path = os.path.join(top, name)
                if os.path.islink(path):
                    continue
                for soname in elf_needed(path) or []:
                    m = re.match(r"^(.*\.so)\.([0-9]+)", soname)
                    if soname in shipped or not m:
                        continue
                    wants.setdefault(m.group(1), {}).setdefault(m.group(2), []).append(path)
    return wants


def preview_upgrade(rest, held):
    command = [REAL] + rest + ["--print", "--print-format", "%n %v", "--noconfirm"]
    if held:
        command += ["--ignore", ",".join(sorted(held))]
    run = subprocess.run(command, capture_output=True, text=True)
    plan = {}
    for line in run.stdout.splitlines():
        parts = line.split()
        if len(parts) == 2 and not line.startswith(("::", "warning:", "error:")):
            plan[parts[0]] = parts[1]
    return run, plan


def breaking(stderr):
    """(package, dependency, required by) from pacman's "installing X (v) breaks dependency 'D'
    required by R": X's new version takes away D, which the installed R needs."""
    return re.findall(r"installing (\S+) \([^)]*\) breaks dependency '([^']+)' required by (\S+)", stderr)


def unmet(stderr):
    """(dependency, required by) pairs from pacman's dependency errors: R's new version needs D,
    which nothing to be installed provides (typically: D's provider is held)."""
    found = re.findall(r"unable to satisfy dependency '([^']+)' required by (\S+)", stderr)
    found += [(d, r) for d, r in re.findall(r'cannot resolve "([^"]+)", a dependency of "([^"]+)"', stderr)]
    return found


def provider(dependency, local):
    name = re.split(r"[<>=]", dependency, 1)[0]
    if name in local:
        return name
    for pkg, desc in local.items():
        for entry in desc.get("PROVIDES", []):
            if re.split(r"[<>=]", entry, 1)[0] == name:
                return pkg
    return None


def upgradable():
    run = subprocess.run([REAL, "-Qu"], capture_output=True, text=True)
    out = {}
    for line in run.stdout.splitlines():
        parts = line.split()
        if len(parts) >= 4 and parts[2] == "->":
            out[parts[0]] = parts[3]
    return out


def tripwire(rest):
    """Plans the sysupgrade: (held {name: why}, pacman's error or None)."""
    local = local_packages()
    candidates = upgradable()
    wants = None
    held = {}
    for _ in range(MAX_ROUNDS):
        run, plan = preview_upgrade(rest, held)
        if run.returncode != 0:
            # pacman prints the reasons (":: installing ... breaks ...") on stdout, the error on stderr.
            said = run.stdout + run.stderr
            added = False
            for pkg, dependency, requirer in sorted(breaking(said), key=lambda b: b[2] != GRAPHICS):
                # The graphics package's need is the one worth naming, when it is among them.
                if pkg in candidates and pkg not in held:
                    held[pkg] = "%s needs %s" % (requirer, dependency)
                    added = True
            for dependency, requirer in unmet(said):
                if requirer in candidates and requirer not in held:
                    held[requirer] = "its new version needs %s, which stays as it is" % dependency
                    added = True
                    continue
                pkg = provider(dependency, local)
                if pkg and pkg in candidates and pkg not in held:
                    held[pkg] = "%s needs %s" % (requirer, dependency)
                    added = True
            if not added:
                return held, run.stderr + "".join(l + "\n" for l in run.stdout.splitlines() if l.startswith("::"))
            continue
        # pacman agrees; now the app's own ELFs, which no package declares.
        if wants is None:
            wants = app_sonames()
        upgrades = {n: v for n, v in plan.items() if n in local and local[n].get("VERSION", [""])[0] != v}
        news = sync_packages(upgrades)
        added = False
        for name in sorted(upgrades):
            old = soname_provides(local[name])
            new = soname_provides(news.get(name, {}))
            for lib, version in old.items():
                if lib in wants and version in wants[lib] and new.get(lib) != version:
                    users = wants[lib][version]
                    held[name] = "%s needs %s.%s" % (os.path.basename(users[0]), lib, version)
                    added = True
                    break
        if not added:
            return held, None
    return held, "error: the upgrade did not settle on a set of packages to hold back\n"


def run_sysupgrade(args):
    rest = without_refresh(args)
    p = parse(args)
    if p.refresh or stale():
        code = refresh()
        if code != 0:
            return code
    held, error = tripwire(rest)
    if error is not None:
        sys.stderr.write(error)
        say(
            "  Nothing was changed. Omnihome's graphics (Hyprland, aquamarine and Mesa in /opt,\n"
            "  and the app's own binaries) need some of these libraries as they are; the upgrade\n"
            "  goes through once Omnihome ships graphics built against the new ones.\n"
            "  Without this check, at your own risk: sudo env OMDROID_ALLOW_UPGRADE=1 pacman -Syu"
        )
        return 1
    if held:
        say(":: Held back for Omnihome's graphics, until it ships a build for their new versions:")
        for name in sorted(held):
            say("   %s (%s)" % (name, held[name]))
        rest = rest + ["--ignore", ",".join(sorted(held))]
    os.execv(REAL, [REAL] + rest)


def refuse_upgrades(upgrades):
    say("error: could not satisfy dependencies without upgrading installed packages:")
    for name, old, new in upgrades:
        say(f"  {name} {old} -> {new}")
    say(
        "  Upgrading part of the system leaves packages built for each other's other\n"
        "  versions side by side (a partial upgrade), which can stop programs, the\n"
        "  desktop's graphics among them, from starting.\n"
        "  Update the whole system first (`omarchy update`, or sudo pacman -Syu), then\n"
        "  install: the update keeps the desktop's graphics working (the tripwire).\n"
        "  To install anyway, at your own risk: sudo env OMDROID_ALLOW_UPGRADE=1 pacman ..."
    )
    return 1


def main(args):
    p = parse(args)
    if p.operation != "S":
        os.execv(REAL, [REAL] + args)
    if p.sysupgrade and not allowed() and not p.query:
        return run_sysupgrade(args)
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
