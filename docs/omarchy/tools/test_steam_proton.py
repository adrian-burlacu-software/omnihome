#!/usr/bin/env python3
"""Offline tests. Install a tiny compatibility tool inside a disposable Steam tree."""
from contextlib import ExitStack
import fcntl
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import Mock, patch

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_arm64
import steam_library
import steam_proton as ge


class Proton(unittest.TestCase):
    def setUp(self):
        stack = self.stack = ExitStack()
        self.addCleanup(stack.close)
        self.home = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        stack.enter_context(patch.dict(os.environ, {"HOME": str(self.home), "PATH": "/usr/bin"}, clear=True))
        self.root = steam_arm64.destination()
        self.tools = self.root / "compatibilitytools.d"
        self.target = self.tools / ge.TOOL
        updater = self.root / steam_arm64.UPDATER
        updater.parent.mkdir(parents=True)
        updater.touch(mode=0o700)
        (self.root / steam_arm64.MARKER).touch()
        self.package = self.home / ge.PACKAGE
        for name in ge.REQUIRED:
            path = self.package / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch(mode=0o700)
        (self.package / "proton").write_text(
            '#!/usr/bin/python3\nimport json, os, sys\n'
            'print(json.dumps([sys.argv[1:], dict(os.environ), os.getcwd()]))\n'
            'sys.exit(17)\n')
        self.archive = self.home / "fake.tar.gz"
        self.repack()
        self.fetch = stack.enter_context(patch.object(ge, "download", side_effect=lambda path:
                                                      shutil.copyfile(self.archive, path)))
        self.disk = stack.enter_context(patch.object(ge.shutil, "disk_usage"))
        self.disk.return_value.free = 4_000_000_000

    def repack(self):
        with tarfile.open(self.archive, "w:gz") as tar:
            tar.add(self.package, arcname=ge.PACKAGE)
        self.stack.enter_context(patch.object(ge, "SIZE", self.archive.stat().st_size))
        self.stack.enter_context(patch.object(ge, "SHA256", hashlib.sha256(self.archive.read_bytes()).hexdigest()))

    def test_registration_is_separate_atomic_and_repeatable(self):
        original = self.tools / ge.PACKAGE
        original.mkdir(parents=True)
        (original / "personal").write_bytes(b"custom")
        ge.install(self.root)
        self.assertTrue(ge.ready(self.target))
        ge.install(self.root)
        self.fetch.assert_called_once()
        self.assertEqual((original / "personal").read_bytes(), b"custom")
        manifest = steam_library._fields(self.target / "toolmanifest.vdf", "manifest")
        self.assertEqual(manifest["commandline"], "/omdroid-proton %verb%")
        self.assertNotIn("require_tool_appid", manifest)
        index = steam_library._fields(self.target / "compatibilitytool.vdf", "compatibilitytools")
        self.assertEqual(index["compat_tools"][ge.TOOL], {
            "install_path": ".", "display_name": ge.NAME, "from_oslist": "windows", "to_oslist": "linux"})
        self.assertFalse(list(self.root.glob(".omdroid-ge-*")))

    def test_setup_status_tracks_a_live_installer_and_forbids_duplicate_downloads(self):
        self.assertEqual(ge.setup_status(self.root, self.home), "missing")

        def fetch(path):
            self.assertEqual(ge.setup_status(self.root, self.home), "installing")
            with self.assertRaises(BlockingIOError):
                ge.setup(self.root, self.home)
            shutil.copyfile(self.archive, path)

        self.fetch.side_effect = fetch
        ge.setup(self.root, self.home)
        self.assertEqual(ge.setup_status(self.root, self.home), "ready")
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            ge.setup(self.root, self.home)
            self.assertEqual(ge.setup_status(self.root, self.home), "ready")
        self.fetch.assert_called_once()

    def test_live_steam_needs_restart_only_after_success_and_while_open(self):
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            with patch.object(ge, "SHA256", "0" * 64):
                with self.assertRaises(ValueError):
                    ge.setup(self.root, self.home)
            self.assertEqual(ge.setup_status(self.root, self.home), "failed")
            self.assertFalse((self.home / steam_arm64.GE_RESTART).exists())
            ge.setup(self.root, self.home)
            self.assertEqual(ge.setup_status(self.root, self.home), "restart")
        self.assertEqual(ge.setup_status(self.root, self.home), "ready")
        self.assertFalse((self.root / "config").exists())

    def test_lost_installer_is_failed_and_bad_runtime_files_cannot_stall_status(self):
        marker = self.home / ge.SETUP_LOCK
        marker.touch()
        self.assertEqual(ge.setup_status(self.root, self.home), "failed")
        marker.unlink()
        os.mkfifo(marker)
        self.assertEqual(ge.setup_status(self.root, self.home), "failed")
        with self.assertRaises((OSError, ValueError)):
            ge.setup(self.root, self.home)
        marker.unlink()
        marker.symlink_to(self.archive)
        self.assertEqual(ge.setup_status(self.root, self.home), "failed")
        with self.assertRaises(OSError):
            ge.setup(self.root, self.home)
        self.fetch.assert_not_called()

    def test_android_uses_a_fixed_error_message_and_allows_retry(self):
        self.addCleanup(os.umask, os.umask(0o077))
        with patch.dict(os.environ, XDG_RUNTIME_DIR=str(self.home)), patch.object(ge, "_notify") as notify:
            self.disk.return_value.free = 1
            self.assertEqual(ge.main(home=True), 1)
            self.assertEqual(ge.setup_status(self.root, self.home), "failed")
            self.assertIn("4 GB", notify.call_args.args[0])
            self.assertNotIn(str(self.home), notify.call_args.args[0])
            self.disk.return_value.free = 4_000_000_000
            self.assertEqual(ge.main(home=True), 0)
            self.assertIn("installed", notify.call_args.args[0])
            self.assertEqual(ge.setup_status(self.root, self.home), "ready")

    def test_bad_hash_or_missing_fex_leaves_nothing_published(self):
        with patch.object(ge, "SHA256", "0" * 64), patch.object(subprocess, "run") as extract:
            with self.assertRaises(ValueError):
                ge.install(self.root)
            extract.assert_not_called()
        (self.package / ge.REQUIRED[-1]).unlink()
        self.repack()
        with self.assertRaises(ValueError):
            ge.install(self.root)
        self.assertFalse(self.target.exists())
        self.assertFalse(list(self.root.glob(".omdroid-ge-*")))
        (self.package / ge.REQUIRED[-1]).touch()
        self.repack()
        ge.install(self.root)
        self.assertTrue(ge.ready(self.target))

    def test_no_download_for_unmanaged_client_low_space_or_busy_setup(self):
        marker = self.root / steam_arm64.MARKER
        marker.unlink()
        with self.assertRaises(ValueError):
            ge.install(self.root)
        marker.touch()
        self.disk.return_value.free = ge.SIZE
        with self.assertRaises(ValueError):
            ge.install(self.root)
        with (self.root.parent / ".omdroid-steam.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            with self.assertRaises(BlockingIOError):
                ge.install(self.root)
        self.fetch.assert_not_called()

    def test_reject_symlink_and_existing_installation_conflicts(self):
        self.tools.symlink_to(self.home)
        with self.assertRaises(ValueError):
            ge.install(self.root)
        self.tools.unlink()
        self.tools.mkdir()
        self.target.symlink_to(self.home / "unrelated")
        with self.assertRaises(ValueError):
            ge.install(self.root)
        self.target.unlink()
        self.target.mkdir()
        save = self.target / "custom"
        save.write_bytes(b"personal")
        with self.assertRaises(ValueError):
            ge.install(self.root)
        self.assertEqual(save.read_bytes(), b"personal")
        self.fetch.assert_not_called()

    def test_steam_arguments_environment_working_directory_and_exit_status(self):
        ge.install(self.root)
        launcher = self.target / "omdroid-proton"
        game = self.home / "Game Folder"
        game.mkdir()
        cmd = [str(launcher), "waitforexitandrun", "Game Title.exe", "--option", "x;touch BAD", ""]
        self.assertNotEqual(subprocess.run(cmd, cwd=game, capture_output=True).returncode, 17)
        env = dict(os.environ, STEAM_COMPAT_DATA_PATH=str(self.root / "steamapps/compatdata/234"),
                   STEAM_COMPAT_CLIENT_INSTALL_PATH=str(self.root), SteamGameId="234", OMDROID_GPU="software")
        result = subprocess.run(cmd, env=env, cwd=game, capture_output=True)
        self.assertEqual(result.returncode, 17)
        argv, forwarded, cwd = json.loads(result.stdout)
        self.assertEqual(argv, cmd[1:])
        self.assertFalse((game / "BAD").exists())
        self.assertEqual(cwd, str(game))
        for key, value in env.items():
            self.assertEqual(forwarded[key], value)
        for key in ("PROTON_USE_WINED3D", "PROTON_NO_ESYNC", "PROTON_NO_FSYNC",
                    "PROTON_NO_NTSYNC", "PROTONFIXES_DISABLE"):
            self.assertEqual(forwarded[key], "1")
        self.assertEqual(forwarded["FEX_PROFILESTATS"], "0")
        self.assertIn("winebus.sys", forwarded["WINEDLLOVERRIDES"])
        env.update(OMDROID_GPU="kgsl", PROTON_NO_FSYNC="0", FEX_PROFILESTATS="1", WINEDLLOVERRIDES="user")
        gpu_result = subprocess.run([str(launcher), "run", "file.exe"], env=env, cwd=game, capture_output=True)
        self.assertEqual(gpu_result.returncode, 17)
        _, gpu, _ = json.loads(gpu_result.stdout)
        self.assertNotIn("PROTON_USE_WINED3D", gpu)
        self.assertEqual(gpu["PROTON_NO_FSYNC"], "0")
        self.assertEqual(gpu["FEX_PROFILESTATS"], "1")
        self.assertEqual(gpu["WINEDLLOVERRIDES"], "user")

    def test_native_runtime_enables_esync_and_disables_fex_profile_stats(self):
        ge.install(self.root)
        launcher = self.target / "omdroid-proton"
        env = dict(os.environ, STEAM_COMPAT_DATA_PATH=str(self.root / "steamapps/compatdata/234"),
                   STEAM_COMPAT_CLIENT_INSTALL_PATH=str(self.root), SteamGameId="234",
                   OMDROID_GPU="kgsl", OMDROID_RUNTIME="native")
        result = subprocess.run([str(launcher), "run", "file.exe"], env=env, capture_output=True)
        self.assertEqual(result.returncode, 17)
        _, forwarded, _ = json.loads(result.stdout)
        self.assertNotIn("PROTON_NO_ESYNC", forwarded)
        self.assertEqual(forwarded["PROTON_NO_FSYNC"], "1")
        self.assertEqual(forwarded["PROTON_NO_NTSYNC"], "1")
        self.assertEqual(forwarded["FEX_PROFILESTATS"], "0")
        # Explicit opt-out stays respected even under Native.
        manual = subprocess.run([str(launcher), "run", "file.exe"],
                                env=dict(env, PROTON_NO_ESYNC="1"), capture_output=True)
        self.assertEqual(manual.returncode, 17)
        _, manual_env, _ = json.loads(manual.stdout)
        self.assertEqual(manual_env["PROTON_NO_ESYNC"], "1")
        # Low fd limits fall back to wineserver sync safely even under Native.
        mod_spec = importlib.util.spec_from_file_location("omdroid_proton_mod", ge.LAUNCHER)
        proton_mod = importlib.util.module_from_spec(mod_spec)
        mod_spec.loader.exec_module(proton_mod)
        with patch.object(proton_mod, "_esync_nofile_limit", return_value=1024):
            low = proton_mod.game_environment(env)
        self.assertEqual(low["PROTON_NO_ESYNC"], "1")
        self.assertEqual(low["FEX_PROFILESTATS"], "0")
        # If raising RLIMIT_NOFILE fails at launch with a low soft limit, fall back cleanly.
        captured = {}
        def fake_execve(path, argv, exec_env):
            captured["env"] = exec_env
        with (patch.object(proton_mod.resource, "getrlimit", return_value=(1024, 32768)),
              patch.object(proton_mod.resource, "setrlimit", side_effect=OSError("EPERM")),
              patch.object(proton_mod.os, "execve", side_effect=fake_execve)):
            proton_mod.launch(self.target, ["run", "file.exe"], env)
        self.assertEqual(captured["env"]["PROTON_NO_ESYNC"], "1")

    def test_refresh_launcher_updates_home_1127_wrapper(self):
        ge.install(self.root)
        launcher = self.target / "omdroid-proton"
        prior = b"# simulated prior Home 11.27 launcher\n"
        prior_sha = hashlib.sha256(prior).hexdigest()
        launcher.write_bytes(prior)
        with patch.object(ge, "PRIOR_LAUNCHERS", ge.PRIOR_LAUNCHERS | {prior_sha}):
            ge.refresh_launcher(self.root)
        self.assertEqual(launcher.read_bytes(), ge.LAUNCHER.read_bytes())
        self.assertIn("bca82f279df12ce60267769db7248384137bedc76b8348d6ff1db817d880d4f3", ge.PRIOR_LAUNCHERS)
        self.assertIn("5f0b5f66cb1e02ec94303e65affc43ae68433741341daf2f550721f8d9c6189b", ge.PRIOR_LAUNCHERS)

    def test_adreno_profile_is_restored_for_a_game_after_software_steam_ui(self):
        ge.install(self.root)
        env = dict(os.environ, STEAM_COMPAT_DATA_PATH="/game/data",
                   STEAM_COMPAT_CLIENT_INSTALL_PATH=str(self.root), OMDROID_GPU="kgsl",
                   MESA_LOADER_DRIVER_OVERRIDE="kgsl", VK_ICD_FILENAMES="/tmp/test icd.json",
                   HYPRLAND_ANDROID_DMABUF="1", FD_KGSL_ENABLE_DMABUF="1",
                   OMDROID_STEAM_IPC="/tmp/ipc", LP_NUM_THREADS="4")
        original = dict(env)
        steam_arm64.client_graphics(env)
        self.assertEqual("llvmpipe", env["GALLIUM_DRIVER"])
        self.assertEqual("1", env["LIBGL_ALWAYS_SOFTWARE"])
        self.assertNotIn("VK_ICD_FILENAMES", env)
        result = subprocess.run([self.target / "omdroid-proton", "run", "game.exe"],
                                env=env, capture_output=True)
        self.assertEqual(17, result.returncode)
        _, game, _ = json.loads(result.stdout)
        for key, value in original.items():
            self.assertEqual(value, game[key])
        for key in ("GALLIUM_DRIVER", "LIBGL_ALWAYS_SOFTWARE", "PROTON_USE_WINED3D",
                    "OMDROID_STEAM_SOFTWARE_UI"):
            self.assertNotIn(key, game)
        self.assertFalse(any(k.startswith("OMDROID_GAME_") for k in game))

    def test_normal_linux_and_software_profiles_keep_existing_graphics_settings(self):
        for profile in ({"OMDROID_GPU": "kgsl"}, {"OMDROID_GPU": "software", "OMDROID_STEAM_IPC": "ipc"}):
            original = dict(profile)
            steam_arm64.client_graphics(profile)
            self.assertEqual(original, profile)

    def test_shortcut_uses_managed_client_and_rechecks_current_manifest(self):
        spec = importlib.util.spec_from_file_location("home", GUEST / "home-app.py")
        home = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(home)
        apps = self.root / "steamapps"
        (apps / "common/Game").mkdir(parents=True)
        manifest = apps / "appmanifest_234.acf"
        manifest.write_text('"AppState" {"appid" "234" "name" "Game" "StateFlags" "4" "installdir" "Game"}')
        app = Mock()
        app.get_commandline.return_value = "steam steam://rungameid/234"
        key = home.public_id("Sample Game.desktop")
        with patch.object(home, "installed", return_value=[(key, app)]), \
                patch.object(os, "execv", side_effect=SystemExit) as execute:
            with self.assertRaises(SystemExit):
                home.launch(key, False)
            with self.assertRaises(ValueError):
                home.launch(key, True)
            manifest.unlink()
            with self.assertRaises(ValueError):
                home.launch(key, False)
            execute.assert_called_once_with("/usr/bin/foot", steam_arm64.desktop_command("234"))
        app.launch.assert_not_called()


if __name__ == "__main__":
    unittest.main(verbosity=2)
