#!/usr/bin/env python3
"""Host tests for omamobile-launch performance and desktop/web-app launch fixes."""
import importlib.machinery
import importlib.util
import json
import os
from pathlib import Path
import socket
import stat
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[3]
LAUNCH_PATH = ROOT / "rootfs/overlay/etc/phoshdroid/omamobile/bin/omamobile-launch"


def load_launch_module():
    loader = importlib.machinery.SourceFileLoader("omamobile_launch", str(LAUNCH_PATH))
    spec = importlib.util.spec_from_loader("omamobile_launch", loader)
    mod = importlib.util.module_from_spec(spec)
    loader.exec_module(mod)
    return mod


launch = load_launch_module()


class OmamobileLaunchTest(unittest.TestCase):
    def test_exec_words_strips_embedded_field_codes_and_unescapes_percent(self):
        self.assertEqual(
            ["chromium", "--url=", "100%", "https://x.com/"],
            launch.exec_words("chromium %U --url=%u 100%% https://x.com/ %f"),
        )

    def test_matchers_unwraps_wrappers_and_isolates_chromium_webapps(self):
        entry = {"Exec": "setsid uwsm-app -p OOMPolicy=continue -- omarchy-launch-webapp https://x.com/"}
        classes, host = launch.matchers("X", entry)
        self.assertEqual("x.com", host)
        self.assertNotIn("chromium", classes)

        pwa = {"Exec": "/usr/bin/chromium --app=https://music.youtube.com/watch"}
        classes, host = launch.matchers("ytmusic", pwa)
        self.assertEqual("music.youtube.com", host)
        self.assertNotIn("chromium", classes)

        browser = {"Exec": "/usr/bin/chromium %U"}
        classes, host = launch.matchers("chromium", browser)
        self.assertIsNone(host)
        self.assertIn("chromium", classes)

    def test_wayland_fallback_covers_webapps_when_display_missing_or_dead(self):
        with patch.dict(os.environ, {"DISPLAY": "", "OMDROID_GPU": "kgsl"}, clear=False):
            out = launch.wayland_fallback(["omarchy-launch-webapp", "https://x.com/"])
            self.assertEqual(
                [
                    "omarchy-launch-webapp",
                    "https://x.com/",
                    "--ozone-platform=wayland",
                    "--no-sandbox",
                    "--disable-dev-shm-usage",
                ],
                out,
            )
            self.assertNotIn("--use-angle=swiftshader", out)

        with patch.dict(os.environ, {"DISPLAY": ":999", "OMDROID_GPU": "software"}, clear=False):
            out = launch.wayland_fallback(["/usr/bin/chromium", "--app=https://x.com/"])
            self.assertIn("--ozone-platform=wayland", out)
            self.assertIn("--use-angle=swiftshader", out)
            self.assertIn("--disable-features=Vulkan", out)

        with patch.object(launch, "x11_display_live", return_value=True):
            argv = ["omarchy-launch-webapp", "https://x.com/"]
            self.assertEqual(argv, launch.wayland_fallback(argv))

    def test_terminal_true_desktop_entry_wraps_in_terminal_and_passes_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            apps = root / "applications"
            apps.mkdir()
            workdir = root / "work"
            workdir.mkdir()
            (apps / "btop-tui.desktop").write_text(
                f"[Desktop Entry]\nName=btop\nExec=btop -p 1\nTerminal=true\nPath={workdir}\n"
            )
            captured = {}

            def fake_launch(argv, cwd=None):
                captured["argv"] = argv
                captured["cwd"] = cwd
                return True

            with patch.dict(os.environ, {"XDG_DATA_HOME": str(root), "XDG_DATA_DIRS": str(root)}, clear=False), \
                 patch.object(launch, "window_for_app", return_value=(None, {})), \
                 patch.object(launch, "scoped", side_effect=lambda a: a), \
                 patch.object(launch, "wayland_fallback", side_effect=lambda a: a), \
                 patch.object(launch, "terminal_wrap", side_effect=lambda a: ["xdg-terminal-exec", "--", *a]), \
                 patch.object(launch, "launch", side_effect=fake_launch):
                rc = launch.cmd_app(["btop-tui"])
            self.assertEqual(0, rc)
            self.assertEqual(["xdg-terminal-exec", "--", "btop", "-p", "1"], captured["argv"])
            self.assertEqual(str(workdir), captured["cwd"])

    def test_hyprland_exec_probe_is_cached_per_instance(self):
        with tempfile.TemporaryDirectory() as tmp:
            calls = []

            def fake_hyprctl(*args):
                calls.append(args)
                return False, "error"

            env = {"XDG_RUNTIME_DIR": tmp, "HYPRLAND_INSTANCE_SIGNATURE": "sig-123"}
            with patch.dict(os.environ, env, clear=False), \
                 patch.object(launch, "hyprctl", side_effect=fake_hyprctl):
                self.assertFalse(launch.hyprland_exec_works())
                self.assertEqual(1, len(calls))
                # Second call uses cache without invoking hyprctl or waiting.
                self.assertFalse(launch.hyprland_exec_works())
                self.assertEqual(1, len(calls))

            cache = Path(tmp) / "omamobile-hypr-exec-sig-123.cache"
            self.assertEqual("0", cache.read_text().strip())

    def test_hypr_ipc_speaks_directly_to_unix_socket_without_hyprctl(self):
        with tempfile.TemporaryDirectory() as tmp:
            sig = "ipc-test"
            hypr_dir = Path(tmp) / "hypr" / sig
            hypr_dir.mkdir(parents=True)
            sock_path = hypr_dir / ".socket.sock"
            received = []

            srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            srv.bind(str(sock_path))
            srv.listen(2)

            def serve():
                conn, _ = srv.accept()
                with conn:
                    req = conn.recv(4096).decode("utf-8")
                    received.append(req)
                    conn.sendall(json.dumps({"id": 2, "windows": 0}).encode("utf-8"))

            t = threading.Thread(target=serve, daemon=True)
            t.start()
            try:
                env = {
                    "XDG_RUNTIME_DIR": tmp,
                    "HYPRLAND_INSTANCE_SIGNATURE": sig,
                    "OMAMOBILE_HYPRCTL": "",
                }
                with patch.dict(os.environ, env, clear=False):
                    data = launch.query("activeworkspace")
                self.assertEqual({"id": 2, "windows": 0}, data)
                self.assertEqual(["j/activeworkspace"], received)
            finally:
                t.join(timeout=2)
                srv.close()


if __name__ == "__main__":
    result = unittest.main(exit=False)
    if result.result.wasSuccessful():
        print("VERDICT: PASS")
        sys.exit(0)
    print("VERDICT: FAIL")
    sys.exit(1)
