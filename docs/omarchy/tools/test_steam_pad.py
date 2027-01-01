"""Check the Android / Steam ABI and the launch boundaries without an account."""
import os
from pathlib import Path
import stat
import sys
import tempfile
import unittest
from unittest.mock import patch

COMPLETE = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
sys.path.insert(0, str(COMPLETE))
import steam_pad as pad


class SteamPad(unittest.TestCase):
    def setUp(self):
        self.runtime = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.object(pad, "RUNTIME", self.runtime))
        self.env = dict(OMDROID_GAME_WINDOW="1", XDG_RUNTIME_DIR=str(self.runtime),
                        LD_PRELOAD="existing.so", SteamAppId="292030",
                        WINEDLLOVERRIDES="winebus.sys,wineusb.sys,winebth.sys=d")
        self.raw = self.runtime / "steam-pad"
        self.output = self.runtime / "steam-pad-out"

    def test_opt_in_is_a_private_launch_with_an_android_packet(self):
        self.raw.write_bytes(pad.NEUTRAL)
        self.assertEqual(pad.NEUTRAL.hex(), "4f50443102000000" + "00" * 20 + "02000000")
        for fields in ({"OMDROID_GAME_WINDOW": "0"}, {"XDG_RUNTIME_DIR": "/tmp"}):
            source = dict(self.env, **fields)
            env = source.copy()
            pad.client(env, "292030")
            self.assertEqual(env, source)
        for appid in ("", None, "0", "steam:123"):
            env = self.env.copy()
            pad.client(env, appid)
            self.assertEqual(env, self.env)
        for raw in (b"", b"x" * 32, pad.NEUTRAL + b"x", pad.NEUTRAL[:16]):
            self.raw.write_bytes(raw)
            env = self.env.copy()
            pad.client(env, "292030")
            self.assertEqual(env, self.env)
        self.raw.unlink()
        self.raw.symlink_to(pad.CLIENT)
        env = self.env.copy()
        pad.client(env, "292030")
        self.assertEqual(env, self.env)
        self.raw.unlink()
        os.mkfifo(self.raw)
        pad.client(env, "292030")
        self.assertEqual(env, self.env)
        self.assertFalse(self.output.exists())

    def test_desktop_requires_home_opt_in_and_never_selects_a_wine_app(self):
        desktop = dict(self.env, OMDROID_HOME="1", OMDROID_STEAM_PAD_APP="292030")
        del desktop["OMDROID_GAME_WINDOW"]
        self.raw.write_bytes(pad.NEUTRAL)
        for appid, extra in ((None, {"OMDROID_HOME": "0"}), (None, {"OMDROID_GAME_WINDOW": "1"}),
                             (None, {"OMDROID_GAME_WINDOW": "0"}), (None, {"XDG_RUNTIME_DIR": "/tmp"}),
                             ("292030", {})):
            source = dict(desktop, **extra)
            env = source.copy()
            self.assertFalse(pad.client(env, appid, desktop=True))
            self.assertEqual(env, source)
        self.assertFalse(pad.client(desktop, None))
        self.assertFalse(self.output.exists())
        self.assertTrue(pad.client(desktop, None, desktop=True))
        self.assertEqual(desktop["OMDROID_STEAM_PAD"], "steam")
        self.assertNotIn("OMDROID_STEAM_PAD_APP", desktop)
        self.assertEqual(desktop["LD_PRELOAD"], f"{pad.CLIENT}:existing.so")
        self.assertEqual(desktop["SDL_JOYSTICK_DISABLE_UDEV"], "1")
        self.assertEqual(desktop["SDL_HIDAPI_JOYSTICK_DISABLE_UDEV"], "1")
        self.assertEqual(desktop["SDL_HIDAPI_LIBUSB"], "0")
        self.assertEqual(desktop["SDL_HIDAPI_UDEV"], "0")
        self.assertEqual(self.output.read_bytes(), pad.NEUTRAL)
        self.assertIs(pad.game(desktop), desktop)

    def test_desktop_rejects_missing_or_invalid_opt_in_and_clears_stale_marker_safely(self):
        env = dict(OMDROID_HOME="1", XDG_RUNTIME_DIR=str(self.runtime))
        original = env.copy()
        marker = self.runtime / "steam-pad-ready"
        other = self.runtime / "other"
        other.write_bytes(b"keep")
        marker.symlink_to(other)
        self.assertFalse(pad.client(env, None, desktop=True))
        self.assertFalse(marker.exists())
        self.assertEqual(other.read_bytes(), b"keep")
        self.raw.write_bytes(b"x" * 32)
        self.assertFalse(pad.client(env, None, desktop=True))
        self.raw.write_bytes(pad.NEUTRAL)
        with patch.object(pad, "CLIENT_SHA", "0" * 64):
            self.assertFalse(pad.client(env, None, desktop=True))
        self.assertEqual(env, original)
        self.assertFalse(self.output.exists())

    def test_steam_update_restarts_start_neutral_and_keep_the_original_input(self):
        self.raw.write_bytes(pad.NEUTRAL)
        other = self.runtime / "keep"
        other.write_bytes(b"keep")
        self.output.symlink_to(other)
        for seq in (2, 4):
            record = bytearray(pad.NEUTRAL)
            record[4] = record[28] = seq
            self.raw.write_bytes(record)
            env = self.env.copy()
            pad.client(env, "292030")
            self.assertEqual(self.output.read_bytes(), pad.NEUTRAL)
            self.assertEqual(stat.S_IMODE(self.output.stat().st_mode), 0o600)
            self.assertEqual(other.read_bytes(), b"keep")
            self.assertEqual(env["LD_PRELOAD"], f"{pad.CLIENT}:existing.so")
            self.assertEqual(env["OMDROID_STEAM_PAD"], "steam")
            self.assertEqual(env["OMDROID_STEAM_PAD_APP"], "292030")
            self.assertEqual(env["SDL_JOYSTICK_DISABLE_UDEV"], "1")
            self.assertEqual(env["SDL_HIDAPI_JOYSTICK_DISABLE_UDEV"], "1")
            self.assertEqual(self.raw.read_bytes(), record)
            self.output.write_bytes(b"stale")

    def test_only_the_selected_game_uses_the_wine_library(self):
        self.raw.write_bytes(pad.NEUTRAL)
        env = self.env.copy()
        pad.client(env, "292030")
        for fields in ({"SteamAppId": "123"}, {"WINEDLLOVERRIDES": "custom"}, {"OMDROID_STEAM_PAD": ""}):
            current = dict(env, **fields)
            self.assertIs(pad.game(current), current)
        game = pad.game(env)
        self.assertEqual(game["OMDROID_STEAM_PAD"], "game")
        self.assertEqual(game["LD_PRELOAD"], f"{pad.WINE}:existing.so")
        self.assertEqual(game["WINEDLLOVERRIDES"], "wineusb.sys,winebth.sys=d")
        self.assertEqual(game["PROTON_PREFER_SDL"], "1")
        self.assertEqual(game["SDL_HIDAPI_LIBUSB"], "0")
        self.assertEqual(game["SDL_HIDAPI_UDEV"], "0")
        self.assertEqual(env["OMDROID_STEAM_PAD"], "steam")
        self.output.unlink()
        self.output.symlink_to(self.raw)
        self.assertIs(pad.game(env), env)

    def test_each_controller_library_requires_its_pinned_digest(self):
        self.raw.write_bytes(pad.NEUTRAL)
        env = self.env.copy()
        with patch.object(pad, "CLIENT_SHA", "0" * 64):
            pad.client(env, "292030")
        self.assertEqual(env, self.env)
        self.assertFalse(self.output.exists())
        pad.client(env, "292030")
        for digest in ("WINE_SHA", "WINE_SDL_SHA"):
            with self.subTest(digest=digest), patch.object(pad, digest, "0" * 64):
                self.assertIs(pad.game(env), env)
        with patch.object(pad, "WINE_SDL", self.runtime / "missing.so"):
            self.assertIs(pad.game(env), env)
