#!/usr/bin/env python3
"""End-to-end host tests for omdroid.store/store-backend.py against fakes."""
import fcntl
import gzip
from http.server import BaseHTTPRequestHandler, HTTPServer
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tarfile
import tempfile
import threading
import unittest

REPO = Path(__file__).resolve().parents[3]
BACKEND = REPO / "rootfs/overlay/etc/phoshdroid/omamobile/plugins/omdroid.store/store-backend.py"


def make_desc(fields):
    parts = []
    for key, val in fields.items():
        parts.append(f"%{key}%")
        if isinstance(val, (list, tuple)):
            parts.extend(str(v) for v in val)
        else:
            parts.append(str(val))
        parts.append("")
    return "\n".join(parts).encode("utf-8")


def write_sync_db(path, entries):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tarfile.open(path, "w:gz") as tf:
        for pkg, fields in entries.items():
            ver = fields["VERSION"]
            raw = make_desc(fields)
            info = tarfile.TarInfo(name=f"{pkg}-{ver}/desc")
            info.size = len(raw)
            tf.addfile(info, io.BytesIO(raw))


def write_local_pkg(db_root, pkg, fields):
    ver = fields["VERSION"]
    d = db_root / "local" / f"{pkg}-{ver}"
    d.mkdir(parents=True, exist_ok=True)
    (d / "desc").write_bytes(make_desc(fields))


def write_exec(path, body):
    path.write_text(body, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class StoreBackendTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.home = self.root / "home"
        self.home.mkdir()
        self.db_root = self.root / "pacman"
        self.cache_dir = self.root / "cache"
        self.lock_file = self.root / "store.lock"
        self.apps_dir = self.home / ".local/share/applications"
        self.apps_dir.mkdir(parents=True)
        self.appstream_dir = self.root / "appstream"
        self.appstream_dir.mkdir()
        self.bin_dir = self.root / "bin"
        self.bin_dir.mkdir()

        write_sync_db(
            self.db_root / "sync/omarchy.db",
            {
                "omarchy-custom": {
                    "NAME": "omarchy-custom",
                    "VERSION": "2.0-1",
                    "DESC": "Omarchy curated utility",
                    "URL": "https://omarchy.org",
                    "CSIZE": 4096,
                    "ISIZE": 16384,
                    "DEPENDS": ["bash"],
                },
                "firefox": {
                    "NAME": "firefox",
                    "VERSION": "138.0-1",
                    "DESC": "Omarchy tuned Firefox browser",
                    "URL": "https://mozilla.org",
                    "CSIZE": 70000000,
                    "ISIZE": 220000000,
                    "DEPENDS": ["gtk3"],
                },
            },
        )
        write_sync_db(
            self.db_root / "sync/extra.db",
            {
                "firefox": {
                    "NAME": "firefox",
                    "VERSION": "137.0-1",
                    "DESC": "Standard Firefox browser",
                    "URL": "https://mozilla.org",
                    "CSIZE": 68000000,
                    "ISIZE": 215000000,
                },
                "btop": {
                    "NAME": "btop",
                    "VERSION": "1.4.0-1",
                    "DESC": "Resource monitor TUI",
                    "URL": "https://github.com/aristocratos/btop",
                    "CSIZE": 500000,
                    "ISIZE": 1500000,
                },
                "mpv": {
                    "NAME": "mpv",
                    "VERSION": "0.39.0-1",
                    "DESC": "Free open source media player",
                    "URL": "https://mpv.io",
                    "CSIZE": 2000000,
                    "ISIZE": 8000000,
                },
            },
        )
        write_local_pkg(
            self.db_root,
            "omdroid-graphics-runtime",
            {
                "NAME": "omdroid-graphics-runtime",
                "VERSION": "0.57.2-1",
                "DESC": "Pinned Android graphics cohort",
                "SIZE": 1000000,
                "REASON": 0,
            },
        )
        write_local_pkg(
            self.db_root,
            "btop",
            {
                "NAME": "btop",
                "VERSION": "1.3.0-1",
                "DESC": "Resource monitor TUI",
                "SIZE": 1400000,
                "REASON": 0,
            },
        )
        # Installed desktop entry + installed web app
        (self.apps_dir / "btop.desktop").write_text(
            "[Desktop Entry]\nType=Application\nName=btop\nExec=btop\nIcon=btop\n",
            encoding="utf-8",
        )
        (self.apps_dir / "X.desktop").write_text(
            "[Desktop Entry]\nType=Application\nName=X\nExec=omarchy-launch-webapp https://x.com\nIcon=x\n",
            encoding="utf-8",
        )
        # Optional AppStream XML (both plain and gzipped)
        xml_bytes = (
            b'<?xml version="1.0" encoding="UTF-8"?>'
            b"<components><component>"
            b"<pkgname>mpv</pkgname>"
            b"<name>mpv Media Player</name>"
            b"<summary>Play movies and songs</summary>"
            b"</component></components>"
        )
        (self.appstream_dir / "extra.xml.gz").write_bytes(gzip.compress(xml_bytes))

    def tearDown(self):
        self.tmp.cleanup()

    def base_env(self):
        env = os.environ.copy()
        env.update(
            {
                "HOME": str(self.home),
                "XDG_DATA_HOME": str(self.home / ".local/share"),
                "OMDROID_STORE_PACMAN_DB": str(self.db_root),
                "OMDROID_STORE_CACHE": str(self.cache_dir),
                "OMDROID_STORE_LOCK": str(self.lock_file),
                "OMDROID_STORE_APP_DIRS": str(self.apps_dir),
                "OMDROID_STORE_APPSTREAM_DIR": str(self.appstream_dir),
            }
        )
        return env

    def run_backend(self, argv, extra_env=None):
        env = self.base_env()
        if extra_env:
            env.update(extra_env)
        return subprocess.run(
            [sys.executable, str(BACKEND), *argv],
            capture_output=True,
            text=True,
            env=env,
            timeout=20,
        )

    def test_catalog_merges_repos_appstream_installed_and_cache(self):
        res = self.run_backend(["catalog"])
        self.assertEqual(res.returncode, 0, res.stderr)
        data = json.loads(res.stdout)
        self.assertEqual(data["repoCount"], 4)
        self.assertEqual(data["installedCount"], 2)
        self.assertTrue(data["graphicsGuard"])

        featured = {i["id"]: i for i in data["featured"]}
        # omarchy.db overrides extra.db for firefox
        self.assertEqual(featured["firefox"]["repo"], "omarchy")
        self.assertEqual(featured["firefox"]["availableVersion"], "138.0-1")
        # btop is installed and has desktopId
        self.assertTrue(featured["btop"]["installed"])
        self.assertEqual(featured["btop"]["desktopId"], "btop")
        # X web app detected as installed
        webapps = {w["name"]: w for w in data["webapps"]}
        self.assertTrue(webapps["X"]["installed"])
        self.assertEqual(webapps["X"]["desktopId"], "X")

        # Cache file created and invalidated when sync DB changes
        cache_file = self.cache_dir / "repo-index-v1.json"
        self.assertTrue(cache_file.is_file())
        write_sync_db(
            self.db_root / "sync/core.db",
            {
                "ripgrep-core": {
                    "NAME": "ripgrep-core",
                    "VERSION": "1.0-1",
                    "DESC": "Fast grep",
                    "CSIZE": 100,
                    "ISIZE": 200,
                }
            },
        )
        res2 = self.run_backend(["catalog"])
        self.assertEqual(res2.returncode, 0, res2.stderr)
        self.assertEqual(json.loads(res2.stdout)["repoCount"], 5)

    def test_search_ranking_appstream_and_leading_dash_query(self):
        res = self.run_backend(["search", "--source", "repo", "--limit", "10", "--", "mpv"])
        self.assertEqual(res.returncode, 0, res.stderr)
        data = json.loads(res.stdout)
        self.assertEqual(len(data["results"]), 1)
        self.assertEqual(data["results"][0]["name"], "mpv Media Player")
        self.assertEqual(data["results"][0]["summary"], "Play movies and songs")

        # Leading-dash query must not fail argparse when passed after `--`
        res_dash = self.run_backend(["search", "--source", "repo", "--", "-custom"])
        self.assertEqual(res_dash.returncode, 0, res_dash.stderr)
        self.assertEqual([r["id"] for r in json.loads(res_dash.stdout)["results"]], ["omarchy-custom"])

    def test_aur_search_against_local_mock_rpc(self):
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                body = json.dumps(
                    {
                        "resultcount": 2,
                        "results": [
                            {"Name": "yay-bin", "Version": "12.4-1", "Description": "AUR helper", "NumVotes": 420, "Popularity": 9.5},
                            {"Name": "bad name!", "Version": "1.0", "Description": "Invalid pkg name", "NumVotes": 999},
                        ],
                    }
                ).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_args):
                pass

        srv = HTTPServer(("127.0.0.1", 0), Handler)
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            url = f"http://127.0.0.1:{srv.server_port}/rpc/v5/search/"
            res = self.run_backend(
                ["search", "--source", "aur", "--", "yay"],
                extra_env={"OMDROID_STORE_AUR_URL": url},
            )
            self.assertEqual(res.returncode, 0, res.stderr)
            data = json.loads(res.stdout)
            self.assertEqual([r["id"] for r in data["results"]], ["yay-bin"])
            self.assertTrue(data["results"][0]["aurWarning"])
        finally:
            srv.shutdown()
            srv.server_close()

    def test_install_remove_upgrade_and_guards(self):
        log_file = self.root / "sudo.log"
        fake_sudo = self.bin_dir / "fake-sudo"
        write_exec(
            fake_sudo,
            f"""#!/bin/sh
printf '%s\\n' "$*" >> "{log_file}"
echo ":: Synchronizing package databases..."
echo "resolving dependencies..."
echo ":: Retrieving packages..."
echo "(1/2) downloading mpv"
echo "(2/2) installing mpv"
echo ":: Running post-transaction hooks..."
exit 0
""",
        )
        fake_yay = self.bin_dir / "fake-yay"
        write_exec(
            fake_yay,
            f"""#!/bin/sh
printf 'yay %s\\n' "$*" >> "{log_file}"
echo "installing aur-tool"
exit 0
""",
        )
        extra = {
            "OMDROID_STORE_SUDO": str(fake_sudo),
            "OMDROID_STORE_PACMAN": "pacman",
            "OMDROID_STORE_YAY": str(fake_yay),
        }

        # Repo install streams NDJSON events & ends with done
        res = self.run_backend(["install", "--source", "repo", "--", "mpv"], extra_env=extra)
        self.assertEqual(res.returncode, 0, res.stderr)
        events = [json.loads(line) for line in res.stdout.splitlines() if line.strip()]
        self.assertEqual(events[0]["type"], "phase")
        self.assertTrue(any(e["type"] == "progress" for e in events))
        self.assertEqual(events[-1]["type"], "done")
        self.assertIn("pacman -S --noconfirm --needed -- mpv", log_file.read_text(encoding="utf-8"))

        # AUR install routes through yay
        res_aur = self.run_backend(["install", "--source", "aur", "--", "aur-tool"], extra_env=extra)
        self.assertEqual(res_aur.returncode, 0, res_aur.stderr)
        self.assertIn("yay -S --noconfirm --needed -- aur-tool", log_file.read_text(encoding="utf-8"))

        # Protected package removal is refused
        res_prot = self.run_backend(["remove", "--", "hyprland"], extra_env=extra)
        self.assertEqual(res_prot.returncode, 2)
        self.assertEqual(json.loads(res_prot.stdout)["type"], "error")

        # Invalid package injection is refused
        res_bad = self.run_backend(["install", "--", "mpv;rm -rf /"], extra_env=extra)
        self.assertEqual(res_bad.returncode, 2)

        # Normal package removal succeeds
        res_rm = self.run_backend(["remove", "--", "mpv"], extra_env=extra)
        self.assertEqual(res_rm.returncode, 0, res_rm.stderr)
        self.assertIn("pacman -Rns --noconfirm -- mpv", log_file.read_text(encoding="utf-8"))

        # Full upgrade succeeds when omdroid-graphics-runtime is installed
        res_up = self.run_backend(["upgrade"], extra_env=extra)
        self.assertEqual(res_up.returncode, 0, res_up.stderr)
        self.assertIn("pacman -Syu --noconfirm", log_file.read_text(encoding="utf-8"))

        # Full upgrade refused when graphics guard is absent
        for p in (self.db_root / "local").glob("omdroid-graphics-runtime-*"):
            for f in p.iterdir():
                f.unlink()
            p.rmdir()
        res_unprot = self.run_backend(["upgrade"], extra_env=extra)
        self.assertEqual(res_unprot.returncode, 2)
        self.assertIn("ABI guard", json.loads(res_unprot.stdout)["message"])

    def test_lock_contention_refuses_concurrent_transaction(self):
        with open(self.lock_file, "w", encoding="utf-8") as fh:
            fcntl.flock(fh.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            res = self.run_backend(["install", "--", "mpv"])
            self.assertEqual(res.returncode, 1)
            self.assertIn("already running", json.loads(res.stdout)["message"])

    def test_updates_parses_checkupdates_output(self):
        fake_cu = self.bin_dir / "checkupdates"
        write_exec(fake_cu, "#!/bin/sh\necho 'btop 1.3.0-1 -> 1.4.0-1'\nexit 0\n")
        res = self.run_backend(["updates"], extra_env={"OMDROID_STORE_CHECKUPDATES": str(fake_cu)})
        self.assertEqual(res.returncode, 0, res.stderr)
        data = json.loads(res.stdout)
        self.assertEqual(data["count"], 1)
        self.assertTrue(data["graphicsGuard"])
        self.assertEqual(data["updates"][0]["id"], "btop")
        self.assertTrue(data["updates"][0]["hasUpdate"])

    def test_webapp_install_links_hicolor_icon_and_removes(self):
        fake_wi = self.bin_dir / "omarchy-webapp-install"
        write_exec(
            fake_wi,
            """#!/bin/sh
name="$1"; url="$2"; icon="${3:-$name}"
apps="$XDG_DATA_HOME/applications"
mkdir -p "$apps/icons"
printf 'PNG' > "$apps/icons/$name.png"
cat > "$apps/$name.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=$name
Exec=omarchy-launch-webapp $url
Icon=$icon
EOF
echo "Created $name"
""",
        )
        fake_wr = self.bin_dir / "omarchy-webapp-remove"
        write_exec(
            fake_wr,
            """#!/bin/sh
rm -f "$XDG_DATA_HOME/applications/$1.desktop"
echo "Removed $1"
""",
        )
        extra = {
            "OMDROID_STORE_WEBAPP_INSTALL": str(fake_wi),
            "OMDROID_STORE_WEBAPP_REMOVE": str(fake_wr),
        }
        res = self.run_backend(
            ["webapp-install", "--", "Fastmail", "app.fastmail.com", "fastmail-icon"],
            extra_env=extra,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertTrue((self.apps_dir / "Fastmail.desktop").is_file())
        hicolor = self.home / ".local/share/icons/hicolor/512x512/apps/fastmail-icon.png"
        self.assertTrue(hicolor.is_symlink())
        self.assertEqual(os.readlink(hicolor), str(self.apps_dir / "icons/Fastmail.png"))

        # Bad name / URL rejected
        self.assertEqual(self.run_backend(["webapp-install", "--", "../bad", "https://example.com"], extra_env=extra).returncode, 2)
        self.assertEqual(self.run_backend(["webapp-install", "--", "Good", "https://bad url"], extra_env=extra).returncode, 2)

        # Removal works
        res_rm = self.run_backend(["webapp-remove", "--", "Fastmail"], extra_env=extra)
        self.assertEqual(res_rm.returncode, 0, res_rm.stderr)
        self.assertFalse((self.apps_dir / "Fastmail.desktop").exists())

    def test_launch_invokes_launcher_and_rejects_traversal(self):
        marker = self.root / "launched.txt"
        fake_launch = self.bin_dir / "omamobile-launch"
        write_exec(fake_launch, f'#!/bin/sh\nprintf "%s\\n" "$*" > "{marker}"\n')
        res = self.run_backend(["launch", "--", "btop"], extra_env={"OMDROID_STORE_LAUNCH": str(fake_launch)})
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual(json.loads(res.stdout)["type"], "done")
        # Reject traversal
        self.assertEqual(self.run_backend(["launch", "--", "../evil"], extra_env={"OMDROID_STORE_LAUNCH": str(fake_launch)}).returncode, 2)

    def test_mutations_refresh_home_catalog_when_runtime_dir_exists(self):
        runtime = self.root / "omarchy-runtime"
        runtime.mkdir()
        publish_log = self.root / "publish.log"
        fake_home_app = self.bin_dir / "home-app.py"
        fake_home_app.write_text(
            f"""import os, sys
with open({str(publish_log)!r}, "a", encoding="utf-8") as fh:
    fh.write(os.environ.get("XDG_RUNTIME_DIR", "") + " " + " ".join(sys.argv[1:]) + "\\n")
""",
            encoding="utf-8",
        )
        fake_sudo = self.bin_dir / "fake-sudo-refresh"
        write_exec(fake_sudo, "#!/bin/sh\nexit 0\n")
        extra = {
            "OMDROID_STORE_SUDO": str(fake_sudo),
            "OMDROID_STORE_HOME_RUNTIME": str(runtime),
            "OMDROID_STORE_HOME_APP": str(fake_home_app),
        }
        self.assertEqual(self.run_backend(["install", "--", "mpv"], extra_env=extra).returncode, 0)
        self.assertEqual(self.run_backend(["remove", "--", "mpv"], extra_env=extra).returncode, 0)
        lines = publish_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(lines, [f"{runtime} --publish", f"{runtime} --publish"])

        # Symlink runtime dirs are skipped safely
        link_runtime = self.root / "link-runtime"
        link_runtime.symlink_to(runtime)
        extra["OMDROID_STORE_HOME_RUNTIME"] = str(link_runtime)
        self.assertEqual(self.run_backend(["install", "--", "mpv"], extra_env=extra).returncode, 0)
        self.assertEqual(len(publish_log.read_text(encoding="utf-8").splitlines()), 2)


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromTestCase(StoreBackendTest)
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    print("VERDICT: PASS" if result.wasSuccessful() else "VERDICT: FAIL")
    sys.exit(0 if result.wasSuccessful() else 1)
