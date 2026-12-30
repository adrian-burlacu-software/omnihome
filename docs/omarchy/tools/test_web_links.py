#!/usr/bin/env python3
"""Isolated link handlers, real XDG/GIO resolution and a local Android socket double."""
import importlib.util
import os
from pathlib import Path
import socket
import struct
import subprocess
import tempfile
import threading
import unittest
from unittest.mock import patch
import uuid

OVERLAY = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid"
COMPLETE = OVERLAY / "complete"
URL = "https://example.org/path?q=%20&a=$(id)&b='quote'#part"


def load(name, file):
    spec = importlib.util.spec_from_file_location(name, file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


links = load("web_links", COMPLETE / "web-links.py")
watch = load("omarchy_watch", OVERLAY / "omarchy-watch.py")


class LinkTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.runtime = self.root / "runtime"
        self.runtime.mkdir(mode=0o700)
        self.config = self.root / ".config"
        self.config.mkdir()
        self.mime = self.config / "mimeapps.list"
        self.original = "[Default Applications]\nx-scheme-handler/https=chromium.desktop\n"
        self.mime.write_text(self.original)
        self.handlers = self.config / "hyprland-mimeapps.list"
        self.browser = self.root / ".local/share/applications/omarchy-browser.desktop"
        self.env = dict(HOME=str(self.root), XDG_RUNTIME_DIR=str(self.runtime),
                        XDG_CURRENT_DESKTOP="Hyprland", PATH="/usr/bin:/bin", GIO_USE_VFS="local",
                        XDG_DATA_DIRS=str(self.root / "share"), XDG_CONFIG_DIRS=str(self.root / "etc"))
        self.listener = socket.socket(socket.AF_UNIX)
        self.addCleanup(self.listener.close)
        self.listener.settimeout(5)
        name = "omdroid.web." + str(uuid.uuid4())
        self.listener.bind("\0" + name)
        self.listener.listen()
        (self.runtime / "omdroid-web").write_text(name)

    def shell(self, script, *args):
        return subprocess.run(["/bin/bash", "-euc", 'source "$0"; ' + script,
                               COMPLETE / "web-links.sh", *args], env=self.env,
                              text=True, capture_output=True, check=True, timeout=8)

    def enable(self):
        (self.runtime / "omdroid-web-out").touch()

    def test_off_by_default_and_disable_only_unlinks_managed_files(self):
        self.assertEqual(self.shell("command -v xdg-open").stdout.strip(), "/usr/bin/xdg-open")
        self.assertFalse(self.handlers.exists())
        self.enable()
        self.shell(":")
        self.assertTrue(self.handlers.is_symlink())
        self.assertTrue(self.browser.is_symlink())
        (self.runtime / "omdroid-web-out").unlink()
        self.shell(":")
        self.assertFalse(self.handlers.is_symlink())
        self.assertFalse(self.browser.is_symlink())
        self.assertEqual(self.mime.read_text(), self.original)

    def test_preserves_custom_defaults_and_application_overrides(self):
        self.handlers.write_text("user")
        self.browser.parent.mkdir(parents=True)
        self.browser.symlink_to(self.mime)
        self.enable()
        self.shell(":")
        (self.runtime / "omdroid-web-out").unlink()
        self.shell(":")
        self.assertEqual(self.handlers.read_text(), "user")
        self.assertEqual(self.browser.readlink(), self.mime)
        self.assertEqual(self.mime.read_text(), self.original)

    def test_xdg_and_omarchy_and_gio_deliver_one_literal_url_each(self):
        self.enable()
        seen = []

        def receive():
            for _ in range(3):
                with self.listener.accept()[0] as stream:
                    stream.settimeout(3)
                    length, = struct.unpack(">I", links.read_exact(stream, 4))
                    seen.append(links.read_exact(stream, length).decode())
                    stream.sendall(b"\1")
        worker = threading.Thread(target=receive, daemon=True)
        worker.start()
        response = self.shell('xdg-open "$1"; omarchy-launch-browser "$1"; '
                              'xdg-mime query default x-scheme-handler/https; gio open "$1"', URL)
        worker.join(6)
        self.assertFalse(worker.is_alive())
        self.assertIn("omarchy-browser.desktop", response.stdout)
        self.assertEqual(seen, [URL] * 3)
        self.assertEqual(self.mime.read_text(), self.original)

    def test_inbound_uses_original_launcher_and_never_echoes_back(self):
        def give():
            with self.listener.accept()[0] as stream:
                self.assertEqual(links.read_exact(stream, 4), bytes(4))
                stream.sendall(struct.pack(">I", len(URL.encode())) + URL.encode())
        worker = threading.Thread(target=give, daemon=True)
        worker.start()
        with patch.dict(os.environ, self.env), patch.object(os, "execv", side_effect=SystemExit) as launch:
            with self.assertRaises(SystemExit):
                links.main("web-links.py", ["--receive"])
            launch.assert_called_once_with(links.BROWSER, [links.BROWSER, URL])
        worker.join(3)
        self.assertFalse(worker.is_alive())

    def test_local_fallback_and_non_web_arguments_bypass_the_bridge(self):
        for command, args, original in [
            ("xdg-open", ["file:///tmp/foo"], links.XDG),
            ("xdg-open", ["mailto:mail@example.org"], links.XDG),
            ("omarchy-launch-browser", [], links.BROWSER),
            ("omarchy-launch-browser", ["--private", URL], links.BROWSER),
            ("xdg-open", [URL], links.BROWSER),
        ]:
            with patch.object(links, "exchange", return_value=False) as wire, \
                    patch.object(os, "execv", side_effect=SystemExit) as launch:
                with self.assertRaises(SystemExit):
                    links.main(command, args)
                launch.assert_called_once_with(original, [original, *args])
                self.assertEqual(wire.call_count, int(args == [URL]))

    def test_no_automatic_retry_on_ambiguous_timeout(self):
        with patch.object(links, "exchange", side_effect=TimeoutError), patch.object(os, "execv") as launch:
            with self.assertRaises(TimeoutError):
                links.main("xdg-open", [URL])
            launch.assert_not_called()

    def test_invalid_or_oversize_reply_never_reaches_exec(self):
        for bad in ("file:///a", "intent://a", "https:///missing", "https://foo:99999", "ftp://foo",
                    "https://user:pw@example.org", "http://ho\\st", URL + "\n", URL + "ü" * 4096):
            with patch.object(links, "exchange", return_value=bad), patch.object(os, "execv") as launch:
                self.assertEqual(links.main("web-links.py", ["--receive"]), 1)
                launch.assert_not_called()

    def test_watcher_consumes_once_without_embedding_file_data_in_lua(self):
        trigger = self.runtime / "open-web-link"
        trigger.write_text(URL)
        with patch.object(watch, "RUNTIME", str(self.runtime)), patch.object(watch, "socket_eval") as dispatch:
            watch.home_tick("test", 100, ready=False)
            watch.home_tick("test", 101, ready=False)
            dispatch.assert_called_once_with(
                'hl.exec_cmd("python3 /etc/phoshdroid/complete/web-links.py --receive")', "test")
        self.assertFalse(trigger.exists())


if __name__ == "__main__":
    unittest.main()
