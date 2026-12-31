#!/usr/bin/env python3
"""The Steam installer tests use a local fake download and never run a client."""
from contextlib import ExitStack
import hashlib
import importlib.util
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

GUEST = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(GUEST))
import steam_arm64 as client
import steam_library
import steam_pad as pad


class Installer(unittest.TestCase):
    def setUp(self):
        stack = self.stack = ExitStack()
        self.addCleanup(stack.close)
        self.home = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        stack.enter_context(patch.dict(os.environ, {"HOME": str(self.home), "DISPLAY": ":1"}, clear=True))
        self.root = client.destination()
        self.root.parent.mkdir(parents=True)
        self.source = self.home / "package.zip"
        data = b"fake test updater"
        with zipfile.ZipFile(self.source, "w") as package:
            package.writestr(client.UPDATER, data)
            package.writestr("../../escape", b"ignored")
        for attr, value in (("ARCHIVE_SIZE", self.source.stat().st_size),
                            ("ARCHIVE_SHA", hashlib.sha256(self.source.read_bytes()).hexdigest()),
                            ("UPDATER_SIZE", len(data)), ("UPDATER_SHA", hashlib.sha256(data).hexdigest())):
            stack.enter_context(patch.object(client, attr, value))
        self.fetch = stack.enter_context(patch.object(client, "download", side_effect=lambda path:
                                                     path.write_bytes(self.source.read_bytes())))
        stack.enter_context(patch.object(client.shutil, "disk_usage")).return_value.free = 4_000_000_001

    def test_installs_only_updater_and_preserves_steam_updates(self):
        client.bootstrap(self.root)
        self.assertTrue(client.managed(self.root))
        self.assertFalse((self.root.parent / "escape").exists())
        self.assertEqual([client.UPDATER, client.MARKER],
                         sorted((str(f.relative_to(self.root)) for f in self.root.rglob("*") if f.is_file()), reverse=True))
        exe = self.root / client.UPDATER
        exe.write_bytes(b"updated by Steam")
        client.bootstrap(self.root)
        self.assertEqual(exe.read_bytes(), b"updated by Steam")
        self.fetch.assert_called_once()

    def test_damaged_archive_or_executable_is_never_published(self):
        for key in ("ARCHIVE_SHA", "UPDATER_SHA", "ARCHIVE_SIZE", "UPDATER_SIZE"):
            with patch.object(client, key, 0), self.assertRaises(ValueError):
                client.bootstrap(self.root)
            self.assertEqual([], list(self.root.parent.iterdir()))

    def test_no_install_over_a_different_client_or_library(self):
        config = self.home / ".steam"
        config.mkdir()
        (config / "steam").symlink_to(self.home / "elsewhere")
        with self.assertRaises(ValueError):
            client.run(self.root)
        self.root.mkdir()
        save = self.root / "save"
        save.write_bytes(b"progress")
        with self.assertRaises(ValueError):
            client.bootstrap(self.root)
        self.assertEqual(b"progress", save.read_bytes())
        self.fetch.assert_not_called()

    def test_proton_linux_arm64_sdk_link_and_conflicts(self):
        config = self.home / ".steam"
        config.mkdir()
        sdk = config / "sdkarm64"
        previous = config / "sdk64"
        previous.symlink_to(self.home / "linux64")
        sdk.symlink_to(self.home / "other")
        with self.assertRaises(ValueError):
            client.run(self.root)
        self.fetch.assert_not_called()
        self.assertEqual(self.home / "other", sdk.readlink())
        sdk.unlink()
        with patch.object(client.subprocess, "run") as launch:
            launch.return_value.returncode = 0
            client.run(self.root)
            client.run(self.root)
        self.assertEqual(self.root / "linuxarm64", sdk.readlink())
        self.assertEqual(self.home / "linux64", previous.readlink())
        self.fetch.assert_called_once()

    def test_no_install_through_links(self):
        self.root.symlink_to(self.home / "unrelated")
        with self.assertRaises(ValueError):
            client.bootstrap(self.root)
        self.root.unlink()
        client.bootstrap(self.root)
        binary = self.root / client.UPDATER
        binary.unlink()
        binary.symlink_to("/bin/true")
        self.assertFalse(client.managed(self.root))
        with self.assertRaises(ValueError):
            client.bootstrap(self.root)

    def test_android_ipc_is_private_per_launch_and_keeps_host_environment(self):
        orig = dict(os.environ)
        with tempfile.TemporaryDirectory() as d, patch.object(client, "needs_ipc", return_value=True):
            base = Path(d)
            env = client.environment(self.root, base)
            self.assertEqual(0o700, (base / "ipc").stat().st_mode & 0o777)
            self.assertEqual(str(base / "ipc"), env["OMDROID_STEAM_IPC"])
            self.assertEqual(str(client.IPC_LIB), env["LD_PRELOAD"].split(":")[0])
            self.assertNotIn("steamrtarm64/libs", env["LD_LIBRARY_PATH"])
        self.assertEqual(orig, dict(os.environ))
        self.assertFalse(base.exists())

    def test_client_tools_only_add_valve_lsof_to_the_client(self):
        runtime = self.root / 'steamrtarm64'
        files = runtime / 'pv-runtime/steam-runtime-steamrt/steamrt3c_platform_1/files'
        tool = files / 'libexec/lsof'
        library = files / 'lib/aarch64-linux-gnu/libselinux.so.1'
        for file in (tool, library):
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(b'test')
        tool.chmod(0o755)
        extra = self.home / 'session'
        extra.mkdir()
        with patch.object(Path, "exists", autospec=True, side_effect=lambda p: False if p == Path("/usr/lib/libselinux.so.1") else os.path.exists(p)):
            env = {"PATH": "/missing"}
            client.client_tools(env, runtime, extra)
        self.assertEqual("/missing:" + str(extra), env["PATH"])
        self.assertEqual(tool, (extra / 'lsof').resolve())
        self.assertEqual(library, (extra / library.name).resolve())
        self.assertNotIn('PATH', os.environ)

    def test_keep_existing_lsof_and_decline_unusable_runtime(self):
        extra = self.home / 'session'
        extra.mkdir()
        runtime = self.root / 'steamrtarm64'
        tool = runtime / 'pv-runtime/steam-runtime-steamrt/steamrt3c_platform_1/files/libexec/lsof'
        tool.parent.mkdir(parents=True)
        tool.write_text("test")
        tool.chmod(0o755)
        env = {"PATH": str(self.home / "bin")}
        with patch.object(client.shutil, 'which', return_value='/usr/bin/lsof'):
            client.client_tools(env, runtime, extra)
        self.assertFalse(list(extra.iterdir()))
        tool.unlink()
        tool.symlink_to('/bin/true')
        client.client_tools(env, runtime, extra)
        self.assertFalse(list(extra.iterdir()))
        self.assertEqual(str(self.home / "bin"), env["PATH"])

    def test_android_without_network_tables_uses_app_only_tool(self):
        orig = dict(os.environ)
        with (tempfile.TemporaryDirectory() as d, patch.object(client, "needs_ipc", return_value=True),
              patch.object(client, "tcp_table_available", return_value=False)):
            base = Path(d)
            env = client.environment(self.root, base)
            self.assertEqual(str(base / "ipc"), env["OMDROID_STEAM_OWNERS"])
            self.assertEqual(GUEST / "steam_sockets.py", (Path(env["PATH"].split(":")[0]) / "lsof").resolve())
            self.assertEqual(0o700, (base / "tools").stat().st_mode & 0o777)
        self.assertEqual(orig, dict(os.environ))
        self.assertFalse(base.exists())

    def test_visible_socket_table_does_not_start_local_service(self):
        with (tempfile.TemporaryDirectory() as d, patch.object(client, "needs_ipc", return_value=True),
              patch.object(client, "tcp_table_available", return_value=True)):
            env = client.environment(self.root, Path(d))
            self.assertNotIn("OMDROID_STEAM_OWNERS", env)
            self.assertFalse((Path(d) / "tools").exists())

    def test_native_ipc_does_not_require_a_preload(self):
        with patch.object(client, "needs_ipc", return_value=False):
            self.assertNotIn("LD_PRELOAD", client.environment(self.root, self.home))

    def test_corrupt_ipc_helper_is_rejected_before_steam_starts(self):
        with patch.object(client, "needs_ipc", return_value=True), patch.object(client, "IPC_SHA", "0"*64):
            with self.assertRaises(ValueError):
                client.environment(self.root, self.home)
        self.assertFalse((self.home / "ipc").exists())

    def test_restart_refreshes_runtime_and_rejects_repeated_retry(self):
        with patch.object(client.subprocess, "run") as run:
            def start(args, **kw):
                import subprocess
                self.assertEqual(str(self.root / client.UPDATER), args[0])
                self.assertEqual("x11", kw["env"]["GDK_BACKEND"])
                self.assertEqual(client.subprocess.DEVNULL, kw["stdin"])
                libs = Path(kw["env"]["LD_LIBRARY_PATH"].split(":")[0])
                if run.call_count == 1:
                    files = self.root / "steamrtarm64/pv-runtime/steam-runtime-steamrt/steamrt3c_platform_1/files/lib/aarch64-linux-gnu"
                    files.mkdir(parents=True)
                    (files / "libnm.so.0.1").touch()
                    return subprocess.CompletedProcess(args, 42)
                self.assertTrue((libs / "libnm.so.0").is_symlink())
                return subprocess.CompletedProcess(args, 0)
            run.side_effect = start
            with patch.object(client, "LIBRARIES", ("libnm.so.0",)), patch.object(Path, "exists", autospec=True, side_effect=lambda p: False if p == Path("/usr/lib/libnm.so.0") else os.path.exists(p)):
                client.run(self.root)
            self.assertEqual(2, run.call_count)
            run.reset_mock()
            run.side_effect = None
            run.return_value.returncode = 42
            with self.assertRaises(RuntimeError):
                client.run(self.root)
            self.assertEqual(4, run.call_count)

    def test_home_desktop_client_owns_pad_across_updates_and_cleans_up_after_exit(self):
        marker = self.home / "steam-pad-ready"
        output = self.home / "steam-pad-out"
        (self.home / "steam-pad").write_bytes(pad.NEUTRAL)
        with (patch.dict(os.environ, OMDROID_HOME="1", XDG_RUNTIME_DIR=str(self.home)),
              patch.object(pad, "RUNTIME", self.home), patch.object(client.subprocess, "run") as run):
            def start(args, *, env, **kw):
                self.assertEqual(env["OMDROID_STEAM_PAD"], "steam")
                self.assertNotIn("OMDROID_STEAM_PAD_APP", env)
                self.assertEqual(env["LD_PRELOAD"].split(":")[0], str(pad.CLIENT))
                self.assertFalse(marker.exists())
                self.assertEqual(output.read_bytes(), pad.NEUTRAL)
                marker.touch()
                output.write_bytes(b"stale")
                if run.call_count == 3:
                    raise OSError("client failed")
                return client.subprocess.CompletedProcess(args, 42 if run.call_count == 1 else 0)

            run.side_effect = start
            marker.touch()
            client.run(self.root, action="steam-library")
            self.assertEqual(run.call_count, 2)
            self.assertFalse(marker.exists())
            with self.assertRaisesRegex(OSError, "client failed"):
                client.run(self.root)
            self.assertFalse(marker.exists())
            self.assertNotIn("OMDROID_STEAM_PAD", os.environ)

    def test_private_update_retains_its_selected_pad_and_releases_marker_on_crash(self):
        client.bootstrap(self.root)
        marker = self.home / "steam-pad-ready"
        marker.touch()
        (self.home / "steam-pad").write_bytes(pad.NEUTRAL)
        with (patch.dict(os.environ, OMDROID_GAME_WINDOW="1", XDG_RUNTIME_DIR=str(self.home)),
              patch.object(pad, "RUNTIME", self.home), patch.object(client.subprocess, "run") as run):
            def start(args, *, env, **kw):
                self.assertFalse(marker.exists())
                self.assertEqual(env["OMDROID_STEAM_PAD_APP"], "123")
                marker.touch()
                return client.subprocess.CompletedProcess(args, 42 if run.call_count == 1 else -11)

            run.side_effect = start
            with self.assertRaisesRegex(RuntimeError, "SIGSEGV"):
                client.launch(self.root, "123", direct=True)
            self.assertEqual(run.call_count, 2)
            self.assertFalse(marker.exists())

    def test_desktop_forwarding_and_reopening_leave_the_live_client_pad_untouched(self):
        client.bootstrap(self.root)
        apps = self.root / "steamapps"
        (apps / "common/Sample").mkdir(parents=True)
        (apps / "appmanifest_123.acf").write_text(
            '"AppState" {"appid" "123" "name" "Sample" "StateFlags" "4" "installdir" "Sample"}')
        (self.home / ".steam").mkdir()
        os.mkfifo(self.home / ".steam/steam.pipe")
        (self.home / "steam-pad").write_bytes(pad.NEUTRAL)
        marker = self.home / "steam-pad-ready"
        marker.touch()
        output = self.home / "steam-pad-out"
        output.write_bytes(b"live")
        with (patch.dict(os.environ, OMDROID_HOME="1", XDG_RUNTIME_DIR=str(self.home)),
              patch.object(pad, "RUNTIME", self.home), patch.object(client.subprocess, "run") as run,
              (self.root.parent / ".omdroid-client.lock").open("w") as lock):
            client.fcntl.flock(lock, client.fcntl.LOCK_EX | client.fcntl.LOCK_NB)
            run.return_value.returncode = 0
            client.run(self.root)
            client.run(self.root, action="steam-library")
            client.run(self.root, "123", direct=True)
            client.run(self.root, "123")
            self.assertEqual(run.call_count, 4)
            for call in run.call_args_list:
                self.assertNotIn("OMDROID_STEAM_PAD", call.kwargs["env"])
            self.assertTrue(marker.exists())
            self.assertEqual(output.read_bytes(), b"live")

    def test_reserved_route_only_from_desktop(self):
        spec = importlib.util.spec_from_file_location("home", GUEST / "home-app.py")
        home = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(home)
        with patch.object(os, "execv", side_effect=SystemExit) as execute:
            with self.assertRaises(SystemExit):
                home.launch("steam-arm64", False)
            execute.assert_called_once_with("/usr/bin/foot", client.desktop_command())
            with self.assertRaises(ValueError):
                home.launch("steam-arm64", True)
            for bad in ("steam-arm64 2", "steam-arm64;id", "steam-arm64\n", "steam://install/1"):
                with self.assertRaises(ValueError):
                    home.launch(bad, False)
            self.assertEqual(1, execute.call_count)

    def test_repeated_tap_does_not_start_a_second_updater(self):
        client.bootstrap(self.root)
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock, patch.object(client, "launch") as launch:
            client.fcntl.flock(lock, client.fcntl.LOCK_EX | client.fcntl.LOCK_NB)
            with self.assertRaisesRegex(RuntimeError, "open or starting"):
                client.run(self.root)
            launch.assert_not_called()
        with patch.object(client, "launch") as launch:
            client.run(self.root)
            launch.assert_called_once_with(self.root, None)

    def test_running_steam_game_forwarding_requires_a_pipe_and_installed_manifest(self):
        client.bootstrap(self.root)
        apps = self.root / "steamapps"
        (apps / "common/Sample").mkdir(parents=True)
        manifest = apps / "appmanifest_123.acf"
        manifest.write_text('"AppState" {"appid" "123" "name" "Sample" "StateFlags" "4" "installdir" "Sample"}')
        with (self.root.parent / ".omdroid-client.lock").open("w") as lock, patch.object(client, "launch") as launch:
            client.fcntl.flock(lock, client.fcntl.LOCK_EX | client.fcntl.LOCK_NB)
            with self.assertRaisesRegex(RuntimeError, "still starting"):
                client.run(self.root, "123")
            pipe = self.home / ".steam/steam.pipe"
            pipe.touch()
            with self.assertRaisesRegex(RuntimeError, "still starting"):
                client.run(self.root, "123")
            pipe.unlink()
            os.mkfifo(pipe)
            client.run(self.root, "123")
            manifest.unlink()
            with self.assertRaises(ValueError):
                client.run(self.root, "123")
            launch.assert_called_once_with(self.root, "123")

    def test_display_ownership_blocks_cross_session_steam_forwarding(self):
        client.bootstrap(self.root)
        apps = self.root / "steamapps"
        (apps / "common/Sample").mkdir(parents=True)
        (apps / "appmanifest_123.acf").write_text(
            '"AppState" {"appid" "123" "name" "Sample" "StateFlags" "4" "installdir" "Sample"}')
        with patch.object(client, "launch") as launch:
            with client.display_lock(self.root):
                with self.assertRaises(BlockingIOError):
                    client.run(self.root, "123", direct=True, exclusive=True)
                with client.display_lock(self.root):
                    pass  # another Desktop request is still allowed
            with client.display_lock(self.root, exclusive=True):
                with self.assertRaises(BlockingIOError):
                    client.run(self.root, action="steam-library")
                with self.assertRaises(BlockingIOError):
                    client.run(self.root, "123", direct=True, exclusive=True)
            launch.assert_not_called()
            client.run(self.root, "123", direct=True, exclusive=True)
            launch.assert_called_once_with(self.root, "123", direct=True)
            with client.display_lock(self.root):
                pass  # released on exit

    def test_only_revalidated_installed_games_launch(self):
        client.bootstrap(self.root)
        apps = self.root / "steamapps"
        (apps / "common/Sample").mkdir(parents=True)
        manifest = apps / "appmanifest_1148350.acf"
        manifest.write_text('"AppState" {"appid" "1148350" "name" "Sample" "StateFlags" "4" "installdir" "Sample"}')
        self.assertEqual(steam_library.command("1148350"), client.desktop_command("1148350"))
        with patch.object(client.subprocess, "run") as launch:
            launch.return_value.returncode = 0
            client.run(self.root, "1148350")
            self.assertEqual(launch.call_args.args[0][-1], "steam://rungameid/1148350")
            manifest.unlink()
            for arg in ("1148350", "1\n", "--help", "steam://install/1"):
                with self.assertRaises(ValueError):
                    client.run(self.root, arg)
            launch.assert_called_once()


if __name__ == "__main__":
    unittest.main(verbosity=2)
