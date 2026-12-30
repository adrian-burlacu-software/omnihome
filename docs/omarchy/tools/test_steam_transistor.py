"""Offline checks with synthetic metadata and no accounts, network or game content."""
import hashlib
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

KIT = Path(__file__).resolve().parents[3] / "rootfs/steam-runtime/transistor"
install = runpy.run_path(str(KIT / "install.py"))["install"]
launch = install.__globals__["bridge"]["launch"]
bridge = launch.__globals__


class Transistor(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.enterContext(patch("os.umask"))
        self.addCleanup(self.work.cleanup)
        self.home = Path(self.work.name)
        self.steam = self.home / ".local/share/Steam"
        self.apps = self.steam / "steamapps"
        self.common = self.apps / "common"
        self.game = self.common / "Transistor"
        self.base = self.home / ".local/share/omdroid/games/237930"
        self.plugins = self.steam / ("steamrtarm64/pv-runtime/steam-runtime-steamrt/"
                                     "steamrt3_platform_1/files/lib/aarch64-linux-gnu/alsa-lib")
        self.libs = self.common / "SteamLinuxRuntime_soldier/soldier_platform_1/files/lib/x86_64-linux-gnu"
        for path in (self.game, self.plugins, self.libs, self.steam / "linux64"):
            path.mkdir(parents=True)
        for kind in ("pcm", "ctl"):
            (self.plugins / f"libasound_module_{kind}_pulse.so").touch()
        for name in ("libstdc++.so.6.0.25", "libgcc_s.so.1"):
            (self.libs / name).touch()
        (self.steam / "linux64/steamclient.so").touch()
        self.manifest = self.apps / "appmanifest_237930.acf"
        self.manifest.write_text('"appid" "237930"\n"buildid" "19223368"\n')
        fake = {}
        for file, key in ((self.home / "box64", "BOX64"), (self.home / "libmvec.so.1", "MVEC"),
                          (self.game / "Transistor", "SCRIPT"), (self.game / "Transistor.bin.x86_64", "ELF")):
            file.write_bytes(key.encode())
            fake[key] = hashlib.sha256(key.encode()).hexdigest()
        self.enterContext(patch.dict(bridge, fake))
        self.enterContext(patch.dict(install.__globals__["bridge"], fake))
        self.argv = [str(self.steam / "linuxarm64/steam-launch-wrapper"), "--",
                     str(self.steam / "steamrtarm64/reaper"), "SteamLaunch", "AppId=237930", "--",
                     str(self.common / "FEX-Emu/fex-compat-tool"), "waitforexitandrun", "--",
                     str(self.common / "SteamLinuxRuntime_soldier/_v2-entry-point"),
                     "--verb=waitforexitandrun", "--",
                     str(self.common / "SteamLinuxRuntime/scout-on-soldier-entry-point-v2"),
                     "--", str(self.game / "Transistor")]
        self.env = {"SteamAppId": "237930", "SteamGameId": "237930", "LD_PRELOAD": "steam-ipc-arm64.so",
                    "STEAM_COMPAT_CLIENT_INSTALL_PATH": str(self.steam), "HOME": str(self.home)}

    def execute(self):
        with patch.dict(os.environ, self.env, clear=True), patch.object(Path, "cwd", return_value=self.game), \
                patch("sys.argv", [str(self.base / "play"), *self.argv]), \
                patch.dict(bridge, {"__file__": str(self.base / "play")}), patch("os.execve") as run:
            launch()
            run.assert_called_once()
            return run.call_args.args

    def test_real_steam_wrappers_surround_the_pinned_translator(self):
        self.assertEqual(install(self.home, self.home), f"{self.base}/play %command%")
        for _ in range(2):
            program, args, env = self.execute()
            self.assertEqual(program, self.argv[0])
            self.assertEqual(args, self.argv[:6] + [str(self.base / "box64"), str(self.game / "Transistor.bin.x86_64")])
            self.assertEqual(env["LD_PRELOAD"], str(self.base / "box64-pthread.so") + ":steam-ipc-arm64.so")
            self.assertEqual(env["ALSA_PLUGIN_DIR"], str(self.plugins))
            self.assertEqual(env["PULSE_SERVER"], "tcp:127.0.0.1:4715")
            self.assertTrue(os.access(self.base / "play", os.X_OK))
            self.assertTrue(os.access(self.base / "box64", os.X_OK))

    def test_private_sdk_preserves_existing_links_and_real_config(self):
        sdk = self.home / ".steam/sdk64"
        sdk.parent.mkdir()
        sdk.symlink_to("custom")
        install(self.home, self.home)
        _, _, env = self.execute()
        self.assertEqual(sdk.readlink(), Path("custom"))
        self.assertEqual((Path(env["HOME"]) / ".steam/sdk64").readlink(), self.steam / "linux64")
        self.assertEqual((Path(env["HOME"]) / ".config").readlink(), self.home / ".config")
        self.assertEqual(env["XDG_DATA_HOME"], str(self.home / ".local/share"))

    def test_refuses_an_existing_profile_or_dangling_destination(self):
        self.base.parent.mkdir(parents=True)
        self.base.symlink_to("missing")
        with self.assertRaises(ValueError):
            install(self.home, self.home)
        self.assertEqual(self.base.readlink(), Path("missing"))

    def test_rejects_wrong_build_and_changed_executable(self):
        self.manifest.write_text('"appid" "237930"\n"buildid" "123"')
        with self.assertRaises(ValueError):
            install(self.home, self.home)
        self.manifest.write_text('"appid" "237930"\n"buildid" "19223368"')
        (self.game / "Transistor.bin.x86_64").write_bytes(b"other")
        with self.assertRaises(ValueError):
            install(self.home, self.home)
        self.assertFalse(self.base.exists())

    def test_bad_payload_cannot_publish_an_install(self):
        (self.home / "libmvec.so.1").write_bytes(b"other")
        with self.assertRaises(ValueError):
            install(self.home, self.home)
        self.assertFalse(self.base.exists())

    def test_rejects_modified_helper_and_other_apps(self):
        install(self.home, self.home)
        self.env["SteamAppId"] = "123"
        with self.assertRaises(ValueError):
            self.execute()
        self.env["SteamAppId"] = "237930"
        (self.base / "box64-pthread.so").write_bytes(b"changed")
        with self.assertRaises(ValueError):
            self.execute()

    def test_rejects_extra_arguments_and_different_compatibility_tools(self):
        install(self.home, self.home)
        self.argv.append("--extra")
        with self.assertRaises(ValueError):
            self.execute()
        self.argv.pop()
        self.argv[6] = "unrelated"
        with self.assertRaises(ValueError):
            self.execute()

    def test_missing_audio_or_soldier_files_never_silently_use_other_runtimes(self):
        install(self.home, self.home)
        (self.plugins / "libasound_module_ctl_pulse.so").unlink()
        with self.assertRaises(ValueError):
            self.execute()
        (self.plugins / "libasound_module_ctl_pulse.so").touch()
        (self.libs / "libgcc_s.so.1").unlink()
        with self.assertRaises(ValueError):
            self.execute()

    def test_restores_gpu_only_for_the_game_and_respects_software_mode(self):
        install(self.home, self.home)
        self.env.update(MESA_LOADER_DRIVER_OVERRIDE="swrast", LIBGL_ALWAYS_SOFTWARE="1")
        self.assertEqual(self.execute()[2]["MESA_LOADER_DRIVER_OVERRIDE"], "swrast")
        self.env.update(OMDROID_STEAM_SOFTWARE_UI="1", OMDROID_GAME_MESA_LOADER_DRIVER_OVERRIDE="kgsl")
        env = self.execute()[2]
        self.assertEqual(env["MESA_LOADER_DRIVER_OVERRIDE"], "kgsl")
        self.assertNotIn("LIBGL_ALWAYS_SOFTWARE", env)
        self.assertEqual(self.env["MESA_LOADER_DRIVER_OVERRIDE"], "swrast")


if __name__ == "__main__":
    unittest.main()
