#!/usr/bin/env python3
"""Offline checks for the per-title installer, selection policy and launch monitor."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

SCRIPT = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete/steam_play.py"
spec = importlib.util.spec_from_file_location("steam_play", SCRIPT)
game = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = game
spec.loader.exec_module(game)


class SteamPlay(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.state = self.root / "last-good.json"
        self.report = self.root / "steam-play.json"
        self.enterContext(patch.dict(os.environ, {"HYPRLAND_INSTANCE_SIGNATURE": "test"}, clear=True))
        self.enterContext(patch.object(game, "ROOT", self.root))
        self.enterContext(patch.object(game, "RUNTIME", self.root))
        self.enterContext(patch.object(game, "notify"))
        self.spawn = self.enterContext(patch.object(subprocess, "Popen"))
        self.run = self.enterContext(patch.object(subprocess, "run"))
        self.stub = game.Download("box64", "Box64", "https://example.invalid/bin", 3,
                                  hashlib.sha256(b"abc").hexdigest())

    def test_pinned_https_downloads_with_extracted_hashes(self):
        self.assertEqual([file.name for file in game.FILES], [game.GAME, "box64", "libmvec.so.1"])
        for file in game.FILES:
            self.assertTrue(file.url.startswith("https://"))
            self.assertRegex(file.sha, "^[0-9a-f]{64}$")
            if file.members:
                self.assertRegex(file.extracted_sha, "^[0-9a-f]{64}$")

    def test_installs_once_then_checks_integrity_and_repairs_mode(self):
        def download(args, **kwargs):
            self.assertEqual(args[:2], ["/usr/bin/curl", "-q"])
            self.assertEqual(args[args.index("--proto") + 1], "=https")
            self.assertEqual(args[args.index("--max-filesize") + 1], "3")
            self.assertEqual(args[-1], self.stub.url)
            Path(args[args.index("--output") + 1]).write_bytes(b"abc")

        self.run.side_effect = download
        game.install(self.stub)
        binary = self.root / "box64"
        binary.chmod(0o600)
        game.install(self.stub)
        self.assertTrue(os.access(binary, os.X_OK))
        self.run.assert_called_once()
        binary.write_bytes(b"bad")
        game.install(self.stub)
        self.assertEqual(binary.read_bytes(), b"abc")
        self.assertEqual(self.run.call_count, 2)

    def test_damaged_download_rejected_before_unpack(self):
        def download(args, **kwargs):
            Path(args[args.index("--output") + 1]).write_bytes(b"bad")

        self.run.side_effect = download
        item = game.Download(**(vars(self.stub) | {"members": ("data",), "extracted_sha": self.stub.sha}))
        with self.assertRaisesRegex(RuntimeError, "failed verification"):
            game.install(item)
        self.run.assert_called_once()
        self.assertEqual(list(self.root.iterdir()), [self.report])

    def test_wrong_extracted_member_never_published(self):
        def extract(args, **kwargs):
            if "stdout" in kwargs:
                kwargs["stdout"].write(b"bad")
            else:
                Path(args[args.index("--output") + 1]).write_bytes(b"abc")

        self.run.side_effect = extract
        item = game.Download(**(vars(self.stub) | {"members": ("data",), "extracted_sha": self.stub.sha}))
        with self.assertRaisesRegex(RuntimeError, "verify the extracted"):
            game.install(item)
        self.assertEqual(list(self.root.iterdir()), [self.report])

    def test_network_timeout_preserves_existing_saves_and_clears_temp(self):
        saves = self.root / "saves"
        saves.mkdir()
        (saves / "old").write_bytes(b"keep")
        self.run.side_effect = subprocess.TimeoutExpired("curl", 30)
        with self.assertRaisesRegex(RuntimeError, "network"):
            game.install(self.stub)
        self.assertCountEqual(self.root.iterdir(), [self.report, saves])
        self.assertEqual((saves / "old").read_bytes(), b"keep")

    def test_does_not_accept_symlinked_executables(self):
        source = self.root / "source"
        source.write_bytes(b"abc")
        binary = self.root / "box64"
        binary.symlink_to(source)
        self.assertFalse(game.matches(binary, self.stub.sha))

    def test_auto_uses_software_when_gpu_unavailable(self):
        self.assertEqual(game.choose("auto", "", "key"), (
            [("software", "software"), ("software", "opengles2")], "auto"))
        self.assertEqual(game.gpu_available(), "")
        self.run.assert_not_called()

    def test_gpu_requires_positive_egl_renderer_probe(self):
        os.environ.update(OMDROID_GPU="kgsl", OMDROID_GPU_SOURCE="auto")
        with patch.object(os, "access", return_value=True):
            for value, expected in [("llvmpipe", ""), ("Adreno 810", "adreno 810"),
                                    ("freedreno llvmpipe", ""), ("FD740", "fd740")]:
                self.run.return_value.stdout = "OpenGL ES profile renderer: " + value
                self.assertEqual(game.gpu_available(), expected)
            self.run.side_effect = subprocess.TimeoutExpired("eglinfo", 12)
            self.assertEqual(game.gpu_available(), "")
        choices, source = game.choose("auto", "fd740", "key")
        self.assertEqual(choices[:2], [("kgsl", "opengles2"), ("software", "software")])
        self.assertEqual(source, "auto")

    def test_explicit_desktop_gpu_mode_is_never_overridden(self):
        os.environ.update(OMDROID_GPU="kgsl", OMDROID_GPU_SOURCE="setting")
        with self.assertRaises(RuntimeError):
            game.choose("auto", "", "key")
        with self.assertRaises(RuntimeError):
            game.choose("software", "fd740", "key")
        self.assertEqual(game.choose("auto", "fd740", "key"), ([("kgsl", "opengles2")], "auto"))

    def test_software_fallback_changes_only_the_game_environment(self):
        os.environ.update(VK_ICD_FILENAMES="guest", MESA_LOADER_DRIVER_OVERRIDE="kgsl")
        env = game.game_env("software", "opengles2")
        self.assertEqual(env["SDL_RENDER_DRIVER"], "opengles2")
        self.assertEqual(env["SDL_VIDEODRIVER"], "wayland")
        self.assertEqual(env["BOX64_EMULATED_LIBS"], "libmvec.so.1")
        self.assertEqual(env["BOX64_LD_LIBRARY_PATH"], str(self.root))
        self.assertEqual(env["MESA_LOADER_DRIVER_OVERRIDE"], "swrast")
        self.assertNotIn("VK_ICD_FILENAMES", env)
        self.assertEqual(os.environ["VK_ICD_FILENAMES"], "guest")
        self.assertEqual(os.environ["MESA_LOADER_DRIVER_OVERRIDE"], "kgsl")

    def test_last_good_checked_against_current_game_driver_and_hardware(self):
        key = game.fingerprint("")
        self.assertNotEqual(key, game.fingerprint("adreno"))
        os.environ["OMARCHY_OUTPUT_WIDTH"] = "2048"
        self.assertNotEqual(key, game.fingerprint(""))
        record = dict(fingerprint=key, test="visible-sdl", driver="software", profile="opengles2")
        game.save(self.state, record)
        self.assertEqual(game.choose("auto", "", key),
                         ([("software", "opengles2"), ("software", "software")], "last-good"))
        self.assertEqual(game.choose("auto", "", "different")[1], "auto")
        self.assertEqual(game.choose("software", "", key), ([("software", "software")], "manual"))
        for other in [dict(record, test="exited"), dict(record, driver="kgsl"), None, []]:
            game.save(self.state, other)
            self.assertEqual(game.choose("auto", "", key)[1], "auto")
        self.state.write_text("not json")
        self.assertEqual(game.choose("auto", "", key)[1], "auto")

    def test_duplicate_requests_do_not_install_or_overwrite_status(self):
        self.report.write_text("previous")
        with (self.root / ".play.lock").open("a") as lock:
            game.fcntl.flock(lock, game.fcntl.LOCK_EX)
            game.main("auto")
        self.assertEqual(self.report.read_text(), "previous")
        self.spawn.assert_not_called()
        self.run.assert_not_called()

    def test_auto_retries_on_no_window_but_manual_does_not(self):
        with patch.object(game, "install"), patch.object(game, "play", side_effect=[False, True]) as play:
            game.main("auto")
            self.assertEqual([call.args[:3] for call in play.call_args_list], [
                ("software", "software", "auto"), ("software", "opengles2", "retry")])
        with patch.object(game, "install"), patch.object(game, "play", return_value=False) as play:
            with self.assertRaisesRegex(RuntimeError, "No game window"):
                game.main("opengles2")
            play.assert_called_once()

    def test_zero_exit_without_window_keeps_previous_profile(self):
        self.spawn.return_value.poll.return_value = 0
        self.state.write_text("keep")
        self.assertFalse(game.play("software", "software", "auto", "key"))
        self.assertEqual(self.state.read_text(), "keep")

    def test_only_confirmed_visible_sdl_launch_replaces_previous_profile(self):
        self.spawn.return_value = Mock(pid=75)
        self.spawn.return_value.poll.return_value = None
        self.spawn.return_value.wait.return_value = 0
        self.state.write_text("keep")
        for actual in ("opengles2", "software"):
            with (patch.object(game, "game_window", return_value={"visible": True, "acceptsInput": True}),
                  patch.object(game.time, "monotonic", side_effect=range(1, 99)),
                  patch.object(game.time, "sleep"), patch.object(game, "created_renderer", return_value=actual)):
                self.assertTrue(game.play("software", "software", "manual", "key"))
            if actual != "software":
                self.assertEqual(self.state.read_text(), "keep")
            else:
                self.assertEqual(json.loads(self.state.read_text())["profile"], "software")
            status = json.loads(self.report.read_text())
            self.assertEqual(status["phase"], "closed")
            self.assertEqual(status["profile"], actual if actual == "software" else "")

    def test_timeout_retries_only_on_a_confirmed_absent_window(self):
        for window in [{}, None, {"visible": False}]:
            game_process = self.spawn.return_value = Mock(pid=15)
            game_process.poll.return_value = None
            game_process.wait.return_value = 0
            with (patch.object(game, "game_window", return_value=window),
                  patch.object(game.time, "monotonic", side_effect=[0, 1, 92]),
                  patch.object(game.time, "sleep")):
                played = game.play("software", "software", "auto", "key")
            if window == {}:
                game_process.terminate.assert_called_once()
                self.assertFalse(played)
            else:
                game_process.terminate.assert_not_called()
                self.assertTrue(played)
            self.assertFalse(self.state.exists())

    def test_hyprland_query_requires_the_exact_pid_mapped_and_title(self):
        with patch.object(game.socket, "socket") as connect:
            sock = connect.return_value.__enter__.return_value
            stream = sock.makefile.return_value.__enter__.return_value
            target = dict(pid=10, title=game.TITLE, mapped=True)
            other = [dict(target, pid=11), dict(target, title="Other"), dict(target, mapped=False)]
            stream.read.return_value = json.dumps(other).encode()
            self.assertEqual(game.game_window(10), {})
            sock.sendall.assert_called_once_with(b"j/clients")
            stream.read.return_value = json.dumps([*other, target]).encode()
            self.assertEqual(game.game_window(10), target)
            stream.read.return_value = b"corrupt"
            self.assertIsNone(game.game_window(10))
            stream.read.side_effect = TimeoutError()
            self.assertIsNone(game.game_window(10))

    def test_sdl_renderer_is_the_last_created_renderer(self):
        path = self.root / "game.log"
        path.write_text("INFO: Created renderer: opengl\nINFO: Created renderer: software\n")
        self.assertEqual(game.created_renderer(), "software")
        path.write_text("INFO: renderer: software")
        self.assertEqual(game.created_renderer(), "")

    def test_network_dns_error_is_actionable(self):
        self.run.side_effect = subprocess.CalledProcessError(6, "curl")
        with self.assertRaisesRegex(RuntimeError, "DNS"):
            game.install(self.stub)

    def test_cli_renderer_is_allowlisted(self):
        with self.assertRaises(RuntimeError):
            game.choose("../../bad", "", "key")
        self.spawn.assert_not_called()


def check_downloads():
    """Optional 22 MB live check. No display, credentials or game execution."""
    with (tempfile.TemporaryDirectory() as work, patch.object(game, "ROOT", Path(work)),
          patch.object(game, "RUNTIME", Path(work)), patch.object(game, "notify")):
        print("Guest architecture", os.uname().machine)
        print("Guest script SHA-256", hashlib.sha256(SCRIPT.read_bytes()).hexdigest())
        print("Fresh HTTPS acquisition using the guest installer")
        for item in game.FILES:
            game.install(item)
            target = Path(work) / item.name
            if not game.matches(target, item.extracted_sha or item.sha):
                raise RuntimeError("Installed bytes differ")
            print("Verified", target.name, target.stat().st_size, item.extracted_sha or item.sha)
        with patch.object(subprocess, "run", side_effect=AssertionError("Unexpected download")):
            for item in game.FILES:
                game.install(item)
        print("PASS cached files revalidated without network or unpack commands")


if __name__ == "__main__":
    if sys.argv[1:] == ["--check-downloads"]:
        check_downloads()
    else:
        unittest.main(verbosity=2)
