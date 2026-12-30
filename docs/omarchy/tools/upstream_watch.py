#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Omnihome's upstream watch: does an upstream change need someone to act?

Run daily by .github/workflows/upstream-watch.yml. It asks the questions a phone's
`omarchy update` asks (docs/omarchy/live-updates.md), with the same code where there is code:

  omarchy   Is there an Omarchy release newer than the one Omnihome's live series is rebased on
            (complete/omarchy-live/series.json), and do the patches still apply to it, in name
            order, the way complete/omnihome-omarchy-update.py applies them? A release they apply
            to needs nothing: phones take it by themselves. One they do not apply to stays off
            every phone until the series is rebased: that needs someone.

  packages  Does `pacman -Syu` on the guest image hold a package back for the graphics? The
            image's package database, Omarchy's current repositories and the real guard,
            complete/omnihome-pacman.py, with a pacman that only previews. A held package stays
            old on every phone until Omnihome ships graphics built against its new version.

Each check writes its finding to the report (--report): "action" is true only when someone has
to do something. Network trouble is not a finding: the check says so and the next run asks again.
With --issues, the report becomes GitHub issues (gh, GITHUB_TOKEN): one open issue per check at
most, opened when action is needed, its text updated without a comment when the finding changes,
closed when it is gone.
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
COMPLETE = os.path.join(REPO, "rootfs/overlay/etc/phoshdroid/complete")
SERIES = os.path.join(COMPLETE, "omarchy-live/series.json")
PATCHES = os.path.join(COMPLETE, "omarchy-live/patches")
GUARD = os.path.join(COMPLETE, "omnihome-pacman.py")
APP_ELF_DIR = os.path.join(REPO, "rootfs/overlay/etc/phoshdroid")
SOURCE_URL = "https://codeload.github.com/omacom/omarchy/tar.gz/refs/tags/v{version}"
PACMAN_CONF = """[options]
Architecture = aarch64
SigLevel = Never
[omarchy]
Server = https://pkgs.omarchy.org/stable/aarch64
[core]
Server = https://arm-stable-mirror.omarchy.org/aarch64/core
[extra]
Server = https://arm-stable-mirror.omarchy.org/aarch64/extra
"""
LABEL = "upstream-watch"
TITLES = {
    "omarchy": "Upstream watch: a new Omarchy needs the live patches rebased",
    "packages": "Upstream watch: packages held back for the graphics",
}


class Unreachable(Exception):
    """Upstream could not be asked; not a finding."""


def log(text):
    print(text, file=sys.stderr, flush=True)


def vercmp(a, b):
    out = subprocess.run(["vercmp", a, b], capture_output=True, text=True, check=True).stdout
    return int(out.strip())


def sync_dbs(work):
    """Omarchy's current repository databases in work/db/sync, as pacman -Sy would fetch them
    (downloaded directly: pacman -Sy wants root even with a database path of its own)."""
    conf = os.path.join(work, "pacman.conf")
    with open(conf, "w") as fh:
        fh.write(PACMAN_CONF)
    sync = os.path.join(work, "db", "sync")
    os.makedirs(sync, exist_ok=True)
    os.makedirs(os.path.join(work, "cache"), exist_ok=True)
    for repo, server in re.findall(r"^\[(\w+)\]\nServer = (\S+)$", PACMAN_CONF, re.M):
        try:
            urllib.request.urlretrieve("%s/%s.db" % (server, repo), os.path.join(sync, repo + ".db"))
        except OSError as e:
            raise Unreachable("the %s repository: %s" % (repo, e))
    return conf


def repo_version(work, name, repo="omarchy"):
    with tarfile.open(os.path.join(work, "db", "sync", repo + ".db")) as tar:
        for member in tar:
            if member.name.endswith("/desc"):
                lines = tar.extractfile(member).read().decode("utf-8", "replace").splitlines()
                if "%NAME%" in lines and lines[lines.index("%NAME%") + 1] == name:
                    return lines[lines.index("%VERSION%") + 1]
    return None


def check_omarchy(work):
    with open(SERIES) as fh:
        base = json.load(fh)["rebased_on"]["version"]
    pkgver = repo_version(work, "omarchy")
    if pkgver is None:
        raise Unreachable("the omarchy repository lists no omarchy package")
    version = pkgver.split(":", 1)[-1].rsplit("-", 1)[0]
    if vercmp(version, base) <= 0:
        return {"action": False, "summary": "Omarchy %s is the newest; the series is rebased on %s." % (version, base)}
    archive = os.path.join(work, "omarchy.tar.gz")
    try:
        urllib.request.urlretrieve(SOURCE_URL.format(version=version), archive)
    except OSError as e:
        raise Unreachable("Omarchy %s's source: %s" % (version, e))
    src = os.path.join(work, "omarchy-src")
    os.makedirs(src)
    with tarfile.open(archive) as tar:
        tar.extractall(src, filter="data")
    (top,) = os.listdir(src)
    tree = os.path.join(src, top)
    patches = sorted(f for f in os.listdir(PATCHES) if f.endswith(".patch"))
    failed = []
    for name in patches:
        path = os.path.join(PATCHES, name)
        check = subprocess.run(["git", "apply", "--check", path], cwd=tree, capture_output=True, text=True)
        if check.returncode != 0:
            # Later patches are tried on the tree without this one; they may still name more.
            files = sorted(set(re.findall(r"error: patch failed: (\S+?):\d+", check.stderr)
                               + re.findall(r"error: (\S+): (?:patch does not apply|No such file)", check.stderr)))
            failed.append((name, files or [check.stderr.strip().splitlines()[0]]))
            continue
        subprocess.run(["git", "apply", path], cwd=tree, check=True, capture_output=True)
    if not failed:
        return {"action": False,
                "summary": "Omarchy %s is out; all %d live patches apply, so phones take it by themselves." % (
                    version, len(patches))}
    lines = ["Omarchy **%s** is in Omarchy's stable repository, and %s of Omnihome's %d live patches "
             "(`rootfs/overlay/etc/phoshdroid/complete/omarchy-live/patches/`, rebased on %s) no longer "
             "%s to it:" % (version, len(failed), len(patches), base, "applies" if len(failed) == 1 else "apply"), ""]
    for name, files in failed:
        lines.append("- `%s`: %s" % (name, ", ".join("`%s`" % f for f in files)))
    lines += ["", "Until the series is rebased onto %s, `omarchy update` on a phone says the patch does not "
              "apply yet and keeps the Omarchy it has. Nothing breaks; phones just stay behind." % version]
    return {"action": True, "key": "omarchy:%s:%s" % (version, ",".join(n for n, _ in failed)),
            "summary": "Omarchy %s: %d live patch%s not apply." % (
                version, len(failed), " does" if len(failed) == 1 else "es do"),
            "body": "\n".join(lines)}


def check_packages(work, image, conf):
    """The guard on the image's package database. image: a tree with var/lib/pacman/local and
    opt/omarchy-android from the guest image."""
    db = os.path.join(work, "db")
    shutil.rmtree(os.path.join(db, "local"), ignore_errors=True)
    shutil.copytree(os.path.join(image, "var/lib/pacman/local"), os.path.join(db, "local"), symlinks=True)
    open(os.path.join(db, "omnihome-refreshed"), "w").close()  # the guard's refresh stamp: just synced
    fake = os.path.join(work, "pacman-preview")
    with open(fake, "w") as fh:
        fh.write('#!/bin/bash\ncase " $* " in\n'
                 '  *" --print "*|" -Qu "*|*" -Q "*) exec pacman --config %s --dbpath %s --cachedir %s "$@" ;;\n'
                 '  *) echo "WOULD RUN: pacman $*" ;;\nesac\n' % (conf, db, os.path.join(work, "cache")))
    os.chmod(fake, 0o755)
    env = dict(os.environ,
               OMNIHOME_REAL_PACMAN=fake,
               OMNIHOME_PACMAN_SYNC_DIR=os.path.join(db, "sync"),
               OMNIHOME_PACMAN_LOCAL_DIR=os.path.join(db, "local"),
               OMNIHOME_PACMAN_CONF=conf,
               OMNIHOME_APP_ELF_DIRS=APP_ELF_DIR,
               OMNIHOME_APP_LIB_DIRS=APP_ELF_DIR + ":" + os.path.join(image, "opt/omarchy-android"))
    env.pop("OMDROID_ALLOW_UPGRADE", None)
    run = subprocess.run([sys.executable, GUARD, "-Su", "--noconfirm"], capture_output=True, text=True, env=env)
    out = run.stdout + run.stderr
    held = re.findall(r"^   (\S+) \((.*)\)$", out, re.M)
    if run.returncode == 0 and not held:
        return {"action": False, "summary": "pacman -Syu on the guest image holds nothing back."}
    lines = []
    if run.returncode != 0:
        lines += ["`pacman -Syu` on the guest image finds no set of packages it can upgrade without breaking "
                  "Omnihome's graphics, so it upgrades nothing:", "", "```", out.strip()[-3000:], "```"]
        key = "packages:error:" + ",".join(sorted(re.findall(r"required by (\S+)", out)))
    else:
        lines += ["`pacman -Syu` on the guest image holds these back for Omnihome's graphics (Hyprland, "
                  "aquamarine and Mesa in `/opt`, and the app's own binaries):", ""]
        lines += ["- `%s`: %s" % (name, why) for name, why in held]
        key = "packages:" + ",".join(name for name, _ in held)
    lines += ["", "They stay at their old versions on every phone until Omnihome ships graphics built against "
              "the new ones (docs/omarchy/live-updates.md, stage 3). Everything else upgrades as usual."]
    return {"action": True, "key": key,
            "summary": ("%d package%s held back." % (len(held), "" if len(held) == 1 else "s")) if held
            else "pacman -Syu cannot settle.",
            "body": "\n".join(lines)}


def gh(*args, input=None):
    return subprocess.run(["gh"] + list(args), capture_output=True, text=True, check=True, input=input).stdout


def sync_issues(report, run_url):
    """One open issue per check at most: opened when action is needed, its body edited (which
    notifies no one) when the finding changes, closed when the finding is gone."""
    gh("label", "create", LABEL, "--color", "C5DEF5", "--force",
       "--description", "Opened by the daily upstream watch when an upstream change needs action")
    open_issues = json.loads(gh("issue", "list", "--label", LABEL, "--state", "open",
                                "--json", "number,body", "--limit", "50"))
    for check, finding in report.items():
        marker = "<!-- upstream-watch:%s -->" % check
        issue = next((i for i in open_issues if marker in i["body"]), None)
        if finding is None:
            continue  # upstream unreachable: no finding either way
        if not finding["action"]:
            if issue:
                gh("issue", "close", str(issue["number"]), "--reason", "completed")
                log("%s: closed #%d (%s)" % (check, issue["number"], finding["summary"]))
            continue
        body = "%s\n%s\n\n<sub>Kept up to date by the [upstream watch](%s); closed by it once this is "\
               "resolved.</sub>\n<!-- key: %s -->" % (marker, finding["body"], run_url, finding["key"])
        if issue is None:
            url = gh("issue", "create", "--title", TITLES[check], "--label", LABEL, "--body-file", "-", input=body)
            log("%s: opened %s" % (check, url.strip()))
        elif "<!-- key: %s -->" % finding["key"] not in issue["body"]:
            gh("issue", "edit", str(issue["number"]), "--body-file", "-", input=body)
            log("%s: updated #%d" % (check, issue["number"]))
        else:
            log("%s: #%d unchanged" % (check, issue["number"]))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--image", help="a tree with the guest image's var/lib/pacman/local and opt/omarchy-android")
    ap.add_argument("--report", help="write the findings here as JSON")
    ap.add_argument("--issues", action="store_true", help="open, update and close GitHub issues (gh)")
    ap.add_argument("--run-url", default="", help="link to this run, for the issues")
    args = ap.parse_args()
    report = {}
    with tempfile.TemporaryDirectory(prefix="upstream-watch-") as work:
        try:
            conf = sync_dbs(work)
        except Unreachable as e:
            log("upstream unreachable, nothing to report: %s" % e)
            return 0
        for check in ("omarchy", "packages"):
            try:
                if check == "omarchy":
                    report[check] = check_omarchy(work)
                elif args.image:
                    report[check] = check_packages(work, args.image, conf)
                else:
                    continue
            except Unreachable as e:
                log("%s: upstream unreachable, no finding: %s" % (check, e))
                report[check] = None
                continue
            f = report[check]
            log("%s: %s%s" % (check, "ACTION NEEDED: " if f["action"] else "", f["summary"]))
    if args.report:
        with open(args.report, "w") as fh:
            json.dump(report, fh, indent=2)
    if args.issues:
        sync_issues(report, args.run_url)
    return 0


if __name__ == "__main__":
    sys.exit(main())
