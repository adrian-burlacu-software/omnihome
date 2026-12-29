#!/usr/bin/env python3
"""Omnihome: live Omarchy updates (docs/omarchy/live-updates.md, stage 2).

Run by `omarchy update` (omnihome-update.sh), as root, after the system packages. When Omarchy's
stable channel has a newer `omarchy` than the desktop runs, this prepares that release the way
the app's desktop payload is prepared, and leaves it next to the running one:

  1. Omarchy's signed package: downloaded from the [omarchy] repository, its checksum compared
     with the repository database and its signature checked with pacman's keyring.
  2. The release's source (the git tag), which is what the patches are written against. Every
     file the signed package installs under /usr/share/omarchy must be in it, byte for byte.
  3. Omnihome's Android patches (omarchy-live/patches), in order, with `git apply`. If one does
     not apply, nothing changes: the running Omarchy stays until an Omnihome update brings
     patches for the new release.
  4. The rest of the payload build (rootfs/package-desktop.py): the Android bridge plugin, the
     QML import preparation, the release files.

The finished tree goes to /usr/share/.omnihome-live-stage. The app swaps it in on the next
start, before the desktop runs (launch/DesktopUpdate.kt applyLive), and puts the old one back if
that start never draws the desktop; this script then skips that release with these patches.

Once the new Omarchy has drawn the desktop, the app keeps the one it replaced
(/usr/share/.omnihome-live-kept, one copy). `omarchy update --previous` (this script with
--previous) stages that one again, and records the release being left as rejected, so a plain
`omarchy update` does not bring it straight back; an Omnihome update with new patches does.
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from omarchy_tree import prepare_qtquick_imports  # noqa: E402

SHARE = os.environ.get("OMNIHOME_LIVE_SHARE", "/usr/share")
LIVE = os.path.join(SHARE, "omarchy")
STAGE = os.path.join(SHARE, ".omnihome-live-stage")
WORK = os.path.join(SHARE, ".omnihome-live-work")
REJECTED = os.path.join(SHARE, ".omnihome-live-rejected")
KEPT = os.path.join(SHARE, ".omnihome-live-kept")
HERE = os.path.dirname(os.path.abspath(__file__))
PATCHES = os.environ.get("OMNIHOME_LIVE_PATCHES", os.path.join(HERE, "omarchy-live/patches"))
ANDROID_PLUGIN = os.environ.get(
    "OMNIHOME_LIVE_ANDROID_PLUGIN", os.path.join(os.path.dirname(HERE), "omamobile/plugins/omdroid.android")
)
SYNC_DIR = os.environ.get("OMNIHOME_PACMAN_SYNC_DIR", "/var/lib/pacman/sync")
PACMAN_CONF = os.environ.get("OMNIHOME_PACMAN_CONF", "/etc/pacman.conf")
PACMAN_KEY = os.environ.get("OMNIHOME_PACMAN_KEY", "pacman-key")
SOURCE_URL = os.environ.get(
    "OMNIHOME_LIVE_SOURCE_URL", "https://codeload.github.com/omacom/omarchy/tar.gz/refs/tags/v{version}"
)
REPO = "omarchy"
PACKAGE = "omarchy"
ID_FILE = ".omdroid-desktop-id"  # the APK desktop the tree was built on (DesktopUpdate.ID_FILE)
LIVE_FILE = ".omnihome-live"  # "<version> <series>" (DesktopUpdate.LIVE_FILE)
FREE_BYTES = 400 * 1024 * 1024


class Skip(Exception):
    """Nothing changes; the message says why."""


def say(text=""):
    print(text, flush=True)


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        for block in iter(lambda: fh.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def read_json(path):
    try:
        with open(path) as fh:
            return json.load(fh)
    except (OSError, ValueError):
        return {}


def read_text(path):
    try:
        with open(path) as fh:
            return fh.read().strip()
    except OSError:
        return ""


def parse_desc(text):
    out, key = {}, None
    for line in text.splitlines():
        if line.startswith("%") and line.endswith("%") and len(line) > 2:
            key = line[1:-1]
            out[key] = []
        elif line and key:
            out[key].append(line)
    return out


def repo_entry(name=PACKAGE, repo=REPO):
    """The package's `desc` in the repository's sync database, or None."""
    try:
        with tarfile.open(os.path.join(SYNC_DIR, repo + ".db")) as tar:
            for member in tar:
                if member.name.endswith("/desc") and member.name.split("/")[0].rsplit("-", 2)[0] == name:
                    desc = parse_desc(tar.extractfile(member).read().decode("utf-8", "replace"))
                    if desc.get("NAME", [""])[0] == name:
                        return desc
    except (OSError, tarfile.TarError):
        pass
    return None


def servers(arch, repo=REPO):
    """The repository's Server lines in pacman.conf, $repo and $arch filled in."""
    out, section = [], None
    try:
        with open(PACMAN_CONF) as fh:
            for line in fh:
                line = line.split("#", 1)[0].strip()
                m = re.match(r"^\[([^\]]+)\]$", line)
                if m:
                    section = m.group(1)
                    continue
                m = re.match(r"^Server\s*=\s*(\S+)$", line)
                if m and section == repo:
                    out.append(m.group(1).replace("$repo", repo).replace("$arch", arch))
    except OSError:
        pass
    return out


def upstream_version(pkgver):
    """4.6.3-1 -> 4.6.3 (no epoch, no package release)."""
    return pkgver.split(":", 1)[-1].rsplit("-", 1)[0]


def newer(candidate, current):
    """pacman's own comparison when vercmp is there, else dotted numbers."""
    try:
        out = subprocess.run(["vercmp", candidate, current], capture_output=True, text=True, check=True).stdout
        return int(out.strip()) > 0
    except (OSError, ValueError, subprocess.CalledProcessError):
        def key(v):
            return [int(p) if p.isdigit() else -1 for p in re.split(r"[.]", v)]
        return key(candidate) > key(current)


def series_id(patches):
    digest = hashlib.sha256()
    for path in patches:
        digest.update(os.path.basename(path).encode() + b"\0")
        with open(path, "rb") as fh:
            digest.update(fh.read())
    return digest.hexdigest()[:12]


def fetch(url, dest):
    subprocess.run(["curl", "-fsSL", "--retry", "3", "-o", dest, url], check=True)


def download_package(desc, work):
    """The signed package file, checked against the database and pacman's keyring."""
    filename = desc["FILENAME"][0]
    path = os.path.join(work, filename)
    arch = (desc.get("ARCH") or ["any"])[0]
    if arch == "any":
        arch = os.uname().machine
    for server in servers(arch):
        try:
            fetch(server.rstrip("/") + "/" + filename, path)
            fetch(server.rstrip("/") + "/" + filename + ".sig", path + ".sig")
            break
        except subprocess.CalledProcessError:
            continue
    else:
        raise Skip("could not download %s from the %s repository" % (filename, REPO))
    want = (desc.get("SHA256SUM") or [""])[0]
    if not want or sha256_file(path) != want:
        raise Skip("%s does not match the repository's checksum" % filename)
    check = subprocess.run([PACMAN_KEY, "--verify", path + ".sig", path], capture_output=True, text=True)
    if check.returncode != 0:
        raise Skip("%s has no valid signature from Omarchy's key" % filename)
    return path


def package_members(package, work):
    """{path in the package: ("file", sha256) or ("link", target)}. Python reads the package
    itself (zstd since 3.14, the guest's); bsdtar unpacks it where Python cannot."""
    members = {}
    try:
        with tarfile.open(package) as tar:
            for m in tar:
                name = m.name.lstrip("./")
                if m.issym():
                    members[name] = ("link", m.linkname)
                elif m.isfile():
                    digest = hashlib.sha256()
                    stream = tar.extractfile(m)
                    for block in iter(lambda: stream.read(1 << 20), b""):
                        digest.update(block)
                    members[name] = ("file", digest.hexdigest())
        return members
    except (tarfile.ReadError, tarfile.CompressionError):
        pass
    out_dir = os.path.join(work, "package")
    os.makedirs(out_dir)
    subprocess.run(["bsdtar", "-xf", package, "-C", out_dir, "usr/share/omarchy", "usr/bin"], check=True,
                   capture_output=True)
    for base, _, names in os.walk(out_dir):
        for n in names:
            path = os.path.join(base, n)
            rel = os.path.relpath(path, out_dir)
            members[rel] = ("link", os.readlink(path)) if os.path.islink(path) else ("file", sha256_file(path))
    return members


def package_files(package, work):
    """{path under usr/share/omarchy: sha256} of what the signed package installs there. The
    package keeps the scripts in /usr/bin and links bin/ to them: a link is followed inside the
    package, so the check is on the script itself."""
    members = package_members(package, work)
    prefix = "usr/share/omarchy/"
    files = {}
    for name in members:
        if not name.startswith(prefix):
            continue
        rel, target = name[len(prefix):], name
        for _ in range(8):
            kind, value = members.get(target, (None, None))
            if kind != "link":
                break
            target = os.path.normpath(value.lstrip("/") if value.startswith("/") else
                                      os.path.join(os.path.dirname(target), value))
        kind, value = members.get(target, (None, None))
        if kind != "file":
            raise Skip("Omarchy's package links %s outside itself" % rel)
        files[rel] = value
    return files


def unpack_source(archive, work):
    out_dir = os.path.join(work, "source")
    os.makedirs(out_dir)
    with tarfile.open(archive) as tar:
        tar.extractall(out_dir, filter="data")
    tops = os.listdir(out_dir)
    if len(tops) != 1 or not os.path.isdir(os.path.join(out_dir, tops[0])):
        raise Skip("the source archive is not one Omarchy tree")
    return os.path.join(out_dir, tops[0])


def verify_source(tree, signed):
    for rel, digest in signed.items():
        path = os.path.join(tree, rel)
        if not (os.path.isfile(path) and not os.path.islink(path) and sha256_file(path) == digest):
            raise Skip("the release's source does not match Omarchy's signed package (%s)" % rel)


def apply_patches(tree, patches):
    for patch in patches:
        name = os.path.basename(patch)
        check = subprocess.run(["git", "apply", "--check", patch], cwd=tree, capture_output=True, text=True)
        if check.returncode != 0:
            raise Skip("Omnihome's patch %s does not apply to it yet" % name)
        subprocess.run(["git", "apply", patch], cwd=tree, check=True, capture_output=True)


def finish_tree(tree, version, series, source_sha256, live_release):
    """What package-desktop.py adds after the patches, and the live update's own marks."""
    shutil.copytree(ANDROID_PLUGIN, os.path.join(tree, "shell/Android"),
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    imports = read_json(os.path.join(LIVE, "omdroid-qml-imports.json"))
    qt = imports.get("qtquick_version", "6.11")
    prepared = prepare_qtquick_imports(Path(tree))
    with open(os.path.join(tree, "omdroid-qml-imports.json"), "w") as fh:
        json.dump({"format": 1, "qtquick_version": qt, "files": prepared,
                   "dynamic_compatibility": "official OmarchyLoadPatch retained"}, fh, indent=2)
        fh.write("\n")
    shutil.copyfile(os.path.join(LIVE, "omdroid-platform"), os.path.join(tree, "omdroid-platform"))
    release = {
        "format": 1,
        "version": version,
        "source_url": SOURCE_URL.format(version=version),
        "source_sha256": source_sha256,
        "omnihome_live": {"series": series, "replaced": live_release.get("version", "")},
    }
    with open(os.path.join(tree, "omdroid-release.json"), "w") as fh:
        json.dump(release, fh, indent=2)
        fh.write("\n")
    shutil.copyfile(os.path.join(LIVE, ID_FILE), os.path.join(tree, ID_FILE))
    with open(os.path.join(tree, LIVE_FILE), "w") as fh:
        fh.write("%s %s\n" % (version, series))
    for need in ("bin/omarchy", "shell/shell.qml"):
        if not os.path.isfile(os.path.join(tree, need)):
            raise Skip("the prepared tree has no %s" % need)


def update():
    live_release = read_json(os.path.join(LIVE, "omdroid-release.json"))
    current = live_release.get("version", "")
    if not current or not os.path.isfile(os.path.join(LIVE, ID_FILE)):
        raise Skip("the installed Omarchy has no release record")
    desc = repo_entry()
    if desc is None:
        raise Skip("the %s repository lists no %s package" % (REPO, PACKAGE))
    version = upstream_version(desc["VERSION"][0])
    if not newer(version, current):
        say("  Omarchy %s is the newest." % current)
        return 0
    patches = sorted(os.path.join(PATCHES, f) for f in os.listdir(PATCHES) if f.endswith(".patch"))
    series = series_id(patches)
    mark = "%s %s" % (version, series)
    if read_text(REJECTED) == mark:
        raise Skip("Omarchy %s did not start the desktop last time" % version)
    if read_text(os.path.join(STAGE, LIVE_FILE)) == mark and read_text(os.path.join(STAGE, ID_FILE)) == read_text(
            os.path.join(LIVE, ID_FILE)):
        say("  Omarchy %s is ready and starts with the desktop next time." % version)
        return 0
    stat = os.statvfs(SHARE)
    if stat.f_bavail * stat.f_frsize < FREE_BYTES:
        raise Skip("it needs %d MB of free storage" % (FREE_BYTES // (1024 * 1024)))

    say("  Omarchy %s is out (this desktop runs %s); preparing it…" % (version, current))
    shutil.rmtree(WORK, ignore_errors=True)
    os.makedirs(WORK)
    try:
        package = download_package(desc, WORK)
        signed = package_files(package, WORK)
        say("    signed package: %d files checked" % len(signed))
        archive = os.path.join(WORK, "source.tar.gz")
        try:
            fetch(SOURCE_URL.format(version=version), archive)
        except subprocess.CalledProcessError:
            raise Skip("could not download Omarchy %s's source" % version)
        source_sha256 = sha256_file(archive)
        tree = unpack_source(archive, WORK)
        verify_source(tree, signed)
        say("    source matches the signed package")
        apply_patches(tree, patches)
        say("    %d Android patches applied" % len(patches))
        finish_tree(tree, version, series, source_sha256, live_release)
        shutil.rmtree(STAGE, ignore_errors=True)
        os.rename(tree, STAGE)
    finally:
        shutil.rmtree(WORK, ignore_errors=True)
    say("  Omarchy %s is ready. It starts with the desktop next time: stop the desktop" % version)
    say("  (Stop in Omnihome's notification) and open Omnihome again.")
    return 0


def previous():
    """Stage the kept Omarchy again (it goes in on the next start, like an update)."""
    if not os.path.isfile(os.path.join(KEPT, "bin/omarchy")):
        raise Skip("there is no previous Omarchy kept")
    if read_text(os.path.join(KEPT, ID_FILE)) != read_text(os.path.join(LIVE, ID_FILE)):
        raise Skip("the kept Omarchy belongs to an earlier Omnihome version")
    back = read_json(os.path.join(KEPT, "omdroid-release.json")).get("version", "?")
    leaving = read_text(os.path.join(LIVE, LIVE_FILE))
    mark = read_text(os.path.join(KEPT, LIVE_FILE))
    if not mark:
        mark = "%s app" % back  # the app's own desktop; DesktopUpdate.applyLive wants a mark
        with open(os.path.join(KEPT, LIVE_FILE), "w") as fh:
            fh.write(mark + "\n")
    shutil.rmtree(STAGE, ignore_errors=True)
    os.rename(KEPT, STAGE)
    if leaving:
        with open(REJECTED, "w") as fh:
            fh.write(leaving + "\n")
    elif read_text(REJECTED) == mark:
        os.remove(REJECTED)  # going back to a release that was set aside: it is wanted again
    say("  Omarchy %s comes back the next time the desktop starts: stop the desktop" % back)
    say("  (Stop in Omnihome's notification) and open Omnihome again.")
    if leaving:
        say("  `omarchy update` skips Omarchy %s from now on, until Omnihome's patches change." % leaving.split()[0])
    return 0


def main():
    say()
    say("Omarchy:")
    try:
        return previous() if "--previous" in sys.argv[1:] else update()
    except Skip as why:
        current = read_json(os.path.join(LIVE, "omdroid-release.json")).get("version", "the installed version")
        say("  Not updated: %s. The desktop stays on Omarchy %s." % (why, current))
        return 0
    except (OSError, subprocess.CalledProcessError, tarfile.TarError) as error:
        say("  Not updated (%s). The desktop stays as it is." % error)
        return 1


if __name__ == "__main__":
    sys.exit(main())
