"""Standalone Home Play on a fake guest. Never contacts Steam or GitHub."""
from contextlib import ExitStack
import hashlib
import os
from pathlib import Path
import shutil
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"))
import steam_arm64 as steam
import steam_compat as compat
import steam_game_setup as setup
import steam_library
import steam_proton as ge


class GameSetup(unittest.TestCase):
    def setUp(self):
        stack = self.stack = ExitStack()
        self.addCleanup(stack.close)
        self.home = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        self.runtime = self.home / "runtime"
        self.runtime.mkdir()
        stack.enter_context(patch.dict(os.environ, dict(HOME=str(self.home), OMDROID_GPU="kgsl",
                                                       OMDROID_GAME_WINDOW="1"), clear=True))
        self.root = steam.destination()
        updater = self.root / steam.UPDATER
        updater.parent.mkdir(parents=True)
        updater.touch(mode=0o700)
        (self.root / steam.MARKER).touch()
        self.game = self.root / "steamapps/common/The Witcher 3"
        self.exe = self.game / "bin/x64_dx12/witcher3.exe"
        self.exe.parent.mkdir(parents=True)
        self.exe.write_bytes(b"test binary")
        (self.game / "REDprelauncher.exe").touch()
        self.manifest = self.root / "steamapps/appmanifest_292030.acf"
        self.manifest.write_text('"AppState" {"appid" "292030" "buildid" "26940956" "StateFlags" "4" '
                                 '"name" "Witcher" "installdir" "The Witcher 3"}')
        stack.enter_context(patch.object(compat, "WITCHER_SHA", hashlib.sha256(self.exe.read_bytes()).hexdigest()))
        self.tool = self.root / "compatibilitytools.d" / ge.TOOL
        self.config = self.root / "config/config.vdf"
        self.config.parent.mkdir()
        self.base = ('\ufeff"InstallConfigStore"\r\n{ "Software" { "Valve" { "Steam" {\r\n'
                     '"Test" "é } \\"292030\\""  "CompatToolMapping" {\r\n'
                     '"23" { "name" "another" } "0" { "name" "proton_experimental" }\r\n'
                     '}\r\n} } } "Other" {"292030" "preserve"} }\r\n').encode()
        self.config.write_bytes(self.base)
        self.config.chmod(0o640)
        self.phase = self.runtime / "steam-contained"
        self.next = "ge-select"
        self.busy = Mock(return_value=False)
        self.sleep = stack.enter_context(patch.object(setup, "time")).sleep
        self.sleep.side_effect = self.reply
        self.fetch = stack.enter_context(patch.object(ge, "download", side_effect=AssertionError("no download")))
        self.add_stock()

    def add_stock(self):
        for name in ge.REQUIRED:
            path = self.tool / "runtime" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.touch(mode=0o700)
        (self.tool / ".omdroid-ge").write_text(ge.SHA256)
        (self.tool / "compatibilitytool.vdf").write_text(ge.COMPATIBILITY)
        (self.tool / "toolmanifest.vdf").write_text(ge.MANIFEST)
        shutil.copyfile(ge.LAUNCHER, self.tool / "omdroid-proton").chmod(0o700)

    def reply(self, _):
        self.assertEqual(self.sleep.call_count, 1)
        self.assertIn(self.phase.read_text(), ("ge-select", "ge-install"))
        (self.runtime / ("steam-" + self.next)).touch()

    def prepare(self, appid="292030", mode="auto"):
        return setup.prepare(self.root, self.runtime, appid, mode, self.busy)

    def mapping(self):
        return steam_library._fields(self.config, "installconfigstore")["software"]["valve"]["steam"]["compattoolmapping"]

    def test_default_fold_updates_only_witcher_and_second_start_has_no_prompt(self):
        initial = self.mapping()
        launcher = self.tool / "omdroid-proton"
        launcher.write_bytes(b"prior version")
        with patch.object(ge, "PRIOR_LAUNCHERS", {hashlib.sha256(launcher.read_bytes()).hexdigest()}):
            self.assertIsNone(self.prepare())
            ge.refresh_launcher(self.root)
        self.assertEqual(launcher.read_bytes(), ge.LAUNCHER.read_bytes())
        after = self.config.read_bytes()
        self.assertEqual(self.config.stat().st_mode & 0o777, 0o640)
        prefix = self.base.index(b'{\r\n"23"') + 1
        self.assertEqual(after[:prefix] + after[prefix + len(after) - len(self.base):], self.base)
        self.assertNotIn(b"\n", after.replace(b"\r\n", b""))
        self.assertEqual(self.mapping(), dict(initial, **{"292030": dict(name=ge.TOOL, config="", priority="250")}))
        self.phase.unlink()
        self.assertIsNone(self.prepare())
        self.assertFalse(self.phase.exists())
        self.assertEqual(after, self.config.read_bytes())
        self.fetch.assert_not_called()

    def test_install_after_explicit_confirmation_in_new_guest_without_mapping_table(self):
        archive = self.home / "fixture.tar.gz"
        with tarfile.open(archive, "w:gz") as tar:
            tar.add(self.tool / "runtime", ge.PACKAGE)
        shutil.rmtree(self.tool.parent)
        self.config.write_text('"InstallConfigStore"{"Software"{"Valve"{"Steam"{"Language" "english"}}}}')
        self.next = "ge-install"
        def download(path, cancelled):
            self.assertEqual(self.phase.read_text(), "ge-download")
            self.assertFalse(cancelled())
            shutil.copyfile(archive, path)
        self.fetch.side_effect = download
        with patch.object(ge, "SIZE", archive.stat().st_size), \
                patch.object(ge, "SHA256", hashlib.sha256(archive.read_bytes()).hexdigest()), \
                patch.object(ge.shutil, "disk_usage", return_value=Mock(free=4_000_000_000)):
            self.assertIsNone(self.prepare())
            self.assertTrue(ge.ready(self.tool))
            self.assertEqual(self.mapping()["292030"]["name"], ge.TOOL)
            self.assertIsNone(self.prepare())
            self.fetch.assert_called_once()

    def test_no_download_if_only_selection_was_offered_and_tool_disappeared(self):
        def gone(delay):
            self.reply(delay)
            shutil.rmtree(self.tool)
        self.sleep.side_effect = gone
        self.assertEqual(self.prepare(), setup.CUSTOM_TOOL)
        self.fetch.assert_not_called()
        self.assertEqual(self.config.read_bytes(), self.base)

    def test_skip_and_cancel_are_never_implicit_approval(self):
        shutil.rmtree(self.tool)
        self.next = "ge-skip"
        self.assertIsNone(self.prepare())
        self.assertEqual(self.phase.read_text(), "ge-install")
        self.sleep.reset_mock()
        self.next = "close"
        self.assertEqual(self.prepare(), 0)
        self.assertEqual(self.base, self.config.read_bytes())
        self.fetch.assert_not_called()

    def test_bad_download_or_cancelled_extraction_preserves_config_and_cleans_staging(self):
        shutil.rmtree(self.tool)
        self.next = "ge-install"
        with patch.object(ge.shutil, "disk_usage", return_value=Mock(free=4_000_000_000)):
            self.fetch.side_effect = lambda path, cancelled: path.write_bytes(b"invalid package")
            self.assertEqual(self.prepare(), setup.INSTALL_FAILED)
            self.sleep.reset_mock()
            self.fetch.side_effect = ge.SetupCancelled
            self.assertEqual(self.prepare(), 0)
        self.assertFalse(self.tool.exists())
        self.assertEqual(self.base, self.config.read_bytes())
        self.assertEqual([], list(self.root.glob(".omdroid-ge-*")))

    def test_inflight_cancellation_stops_only_the_setup_child(self):
        with patch.object(setup.time, "sleep", return_value=None, side_effect=None):
            with self.assertRaises(ge.SetupCancelled):
                ge._run(["/usr/bin/sleep", "5"], 10, lambda: True)

    def test_explicit_tool_or_other_game_or_build_does_not_prompt(self):
        for args in (("42", "auto"), ("292030", "standard"), ("292030", "portable"), ("292030", "wayland")):
            self.assertIsNone(self.prepare(*args))
        for key, value in (("OMDROID_GPU", "software"), ("OMDROID_GAME_WINDOW", "0"), ("PROTON_USE_WINED3D", "1")):
            with patch.dict(os.environ, {key: value}):
                self.assertIsNone(self.prepare())
        for table in (b'CompatToolMapping', b'ToolMapping'):
            data = self.base.replace(b'"23"', b'"292030"').replace(b'CompatToolMapping', table)
            self.config.write_bytes(data)
            self.assertIsNone(self.prepare())
            self.assertEqual(data, self.config.read_bytes())
        self.config.write_bytes(self.base)
        original = self.manifest.read_text()
        self.manifest.write_text(original.replace("26940956", "1"))
        self.assertIsNone(self.prepare())
        self.manifest.write_text(original)
        self.exe.write_bytes(b"unknown version")
        self.assertIsNone(self.prepare())
        self.assertFalse(self.phase.exists())
        self.assertEqual(self.base, self.config.read_bytes())

    def test_another_steam_or_concurrent_setting_change_aborts_before_replacement(self):
        self.busy.side_effect = [False, True]
        self.assertEqual(self.prepare(), setup.BUSY)
        self.assertEqual(self.base, self.config.read_bytes())
        self.busy.side_effect = None
        self.sleep.reset_mock()
        def change(delay):
            self.reply(delay)
            self.config.write_bytes(self.base + b"\r\n")
        self.sleep.side_effect = change
        self.assertEqual(self.prepare(), setup.SELECTION_FAILED)
        self.assertEqual(self.config.read_bytes(), self.base + b"\r\n")

    def test_ambiguous_config_or_indirect_files_are_never_replaced(self):
        for data in (b"broken", self.base[:-11], self.base + b"\x00", b"x" * (setup.CONFIG_LIMIT + 1),
                     self.base.replace(b'"23"', b'"0"'), self.base.replace(b'"Valve"', b'"Wrong"')):
            self.config.write_bytes(data)
            self.assertEqual(self.prepare(), setup.SELECTION_FAILED)
            self.assertEqual(data, self.config.read_bytes())
        original = self.home / "personal"
        original.write_bytes(self.base)
        self.config.unlink()
        self.config.symlink_to(original)
        self.assertEqual(self.prepare(), setup.SELECTION_FAILED)
        self.config.unlink()
        os.mkfifo(self.config)
        self.assertEqual(self.prepare(), setup.SELECTION_FAILED)
        self.assertEqual(original.read_bytes(), self.base)
        self.sleep.assert_not_called()

    def test_interrupted_or_custom_tool_never_gets_replaced(self):
        for name in ("omdroid-proton", "compatibilitytool.vdf", "toolmanifest.vdf", ".omdroid-ge"):
            path = self.tool / name
            original = path.read_bytes()
            path.write_bytes(b"personal")
            self.assertEqual(self.prepare(), setup.CUSTOM_TOOL)
            self.assertEqual(path.read_bytes(), b"personal")
            path.write_bytes(original)
        (self.tool / "runtime" / ge.REQUIRED[-1]).unlink()
        self.assertEqual(self.prepare(), setup.CUSTOM_TOOL)
        self.sleep.assert_not_called()
        self.assertEqual(self.base, self.config.read_bytes())

    def test_any_windows_game_prompts_while_native_linux_and_global_ge_skip(self):
        # Windows Steam game installed on Linux via Steam Play (MountedConfig override).
        win_dir = self.root / "steamapps/common/WarInTheNorth"
        win_dir.mkdir(parents=True)
        (self.root / "steamapps/appmanifest_2523770.acf").write_text(
            '"AppState" {"appid" "2523770" "StateFlags" "4" "name" "War in the North" '
            '"installdir" "WarInTheNorth" '
            '"MountedConfig" {"platform_override_dest" "linux" "platform_override_source" "windows"}}'
        )
        # Native Linux game has no Windows platform override.
        linux_dir = self.root / "steamapps/common/Transistor"
        linux_dir.mkdir(parents=True)
        (self.root / "steamapps/appmanifest_237930.acf").write_text(
            '"AppState" {"appid" "237930" "StateFlags" "4" "name" "Transistor" "installdir" "Transistor"}'
        )
        self.assertIsNone(self.prepare("237930"))
        self.assertFalse(self.phase.exists())
        self.assertEqual(self.base, self.config.read_bytes())

        self.assertIsNone(self.prepare("2523770"))
        self.assertEqual(self.mapping()["2523770"], dict(name=ge.TOOL, config="", priority="250"))
        self.phase.unlink()
        self.sleep.reset_mock()
        # Second start for 2523770 skips prompt.
        self.assertIsNone(self.prepare("2523770"))
        self.assertFalse(self.phase.exists())

        # If Omdroid GE-Proton is already Steam's global default ("0"), another Windows game skips prompting.
        win2_dir = self.root / "steamapps/common/OtherWin"
        win2_dir.mkdir(parents=True)
        (self.root / "steamapps/appmanifest_9999.acf").write_text(
            '"AppState" {"appid" "9999" "StateFlags" "4" "name" "OtherWin" "installdir" "OtherWin" '
            '"UserConfig" {"platform_override_dest" "linux" "platform_override_source" "windows"}}'
        )
        self.config.write_bytes(self.base.replace(b'"proton_experimental"', f'"{ge.TOOL}"'.encode()))
        self.assertIsNone(self.prepare("9999"))
        self.assertFalse(self.phase.exists())

    def test_invalid_or_preexisting_answers_do_not_authorize_setup(self):
        self.next = "ge-install"
        self.assertEqual(self.prepare(), setup.SELECTION_FAILED)
        (self.runtime / "steam-ge-install").unlink()
        (self.runtime / "steam-ge-select").touch()
        self.assertEqual(self.prepare(), setup.SELECTION_FAILED)
        self.assertEqual(self.base, self.config.read_bytes())


if __name__ == "__main__":
    unittest.main(verbosity=2)
