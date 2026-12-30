#!/usr/bin/env python3
"""Direct play tests. No real desktop, account, Steam installation or game required."""
from contextlib import ExitStack
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"))
import steam_windows as windows


def window(cls="steam_app_311560", **changes):
    base = dict(address="0xabc", pid=42, stableId="a101", title="My game", mapped=True,
                visible=True, acceptsInput=True, hidden=False, focusHistoryID=0,
                size=[960, 540], tags=[])
    base["class"] = cls
    return {**base, **changes}


class SteamWindows(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.rows = []
        self.sent = []
        self.now = 0
        stack.enter_context(patch.object(windows, "_request", side_effect=self.request))
        stack.enter_context(patch.object(windows.time, "monotonic", side_effect=lambda: self.now))
        self.open = stack.enter_context(patch("builtins.open", side_effect=PermissionError))

    def request(self, command):
        if command == "j/clients":
            return json.dumps(self.rows).encode()
        self.sent.append(command)
        return b"ok"

    def test_existing_client_or_wrong_game_cannot_be_used_as_game(self):
        self.rows = [window("steam", title="Steam Big Picture Mode")]
        watch = windows.Watch("311560")
        self.assertEqual(watch.poll(), "waiting")
        self.rows = [window("steam_app_31156"), window("steam_app_3115600", address="0x1001")]
        self.assertEqual(watch.poll(), "waiting")
        self.assertEqual(self.sent, [])
        self.open.assert_not_called()

    def test_existing_exact_game_is_targeted_once_with_no_text_in_lua(self):
        self.rows = [window(title='a"; hl.exec_cmd("bad") --')]
        watch = windows.Watch("311560")
        self.assertEqual(watch.poll(), "running")
        self.rows[0]["title"] = "different"
        self.assertEqual(watch.poll(), "running")
        self.assertEqual(len(self.sent), 1)
        command = self.sent[0]
        for part in ('hl.get_window("address:0xabc")', 'w.pid == 42', 'a.address == "0xabc"',
                     'hl.dsp.focus({window = w})', 'hl.dsp.window.fullscreen', 'action = "set"'):
            self.assertIn(part, command)
        self.assertNotIn("bad", command)

    def test_cold_steam_update_does_not_immediately_expose_desktop(self):
        watch = windows.Watch("311560")
        self.rows = [window("steam", title="Steam")]
        self.assertEqual(watch.poll(), "waiting")
        self.now += windows.STEAM_GRACE
        self.assertEqual(watch.poll(), "prompt")
        self.assertEqual(self.sent, [])

    def test_dialogs_in_front_of_a_game_are_never_overridden(self):
        watch = windows.Watch("311560")
        for name, title in [("steam", "Sign in to Steam"), ("steamwebhelper", "Steam Guard"),
                            ("steam", "Unexpected Transport Error"), ("steam", "确认"),
                            ("steam_app_311560", "Ubisoft Connect"), ("upc.exe", "Login"),
                            ("unknown", "Choose a profile")]:
            self.rows = [window(name, title=title, address="0xb"), window(focusHistoryID=1)]
            self.assertEqual(watch.poll(), "prompt", title)
        self.assertEqual(self.sent, [])
        self.rows = [window()]
        self.assertEqual(watch.poll(), "running")

    def test_same_game_transitions_to_sign_in_without_hiding_the_dialog(self):
        watch = windows.Watch("311560")
        self.rows = [window(title="Terror")]
        self.assertEqual(watch.poll(), "running")
        self.rows = [window(title="Ubisoft Connect")]
        self.assertEqual(watch.poll(), "prompt")
        self.now += windows.CLOSE_GRACE + 10
        self.assertEqual(watch.poll(), "prompt")
        self.assertEqual(len(self.sent), 1)

    def test_new_window_with_no_exact_id_never_counts_as_play(self):
        watch = windows.Watch("311560")
        self.rows = [window("rogue.exe", title="steam_app_311560")]
        self.assertEqual(watch.poll(), "prompt")
        self.rows[0]["focusHistoryID"] = 1
        self.assertEqual(watch.poll(), "waiting")
        self.assertEqual(self.sent, [])

    def test_native_process_requires_an_exact_bounded_environment_record(self):
        self.open.side_effect = None
        for data, match in [(b"SteamGameId=311560\0", True),
                            (b"V=0\0SteamAppId=311560\0V=1\0", True),
                            (b"SteamGameId=3115600\0", False), (b"XSteamAppId=311560\0", False),
                            (b"\0SteamAppId=311560", False), (b"x" * 131072 + b"\0SteamGameId=311560\0", False)]:
            self.open.return_value = io.BytesIO(data)
            self.assertEqual(windows._steam_id(42, "311560"), match)
            self.open.assert_called_with("/proc/42/environ", "rb")
        self.assertFalse(windows._steam_id(-1, "311560"))

    def test_one_native_lookup_per_mapped_game_and_no_inherited_terminal(self):
        watch = windows.Watch("311560")
        self.open.side_effect = [io.BytesIO(b"SteamGameId=311560\0")]
        self.rows = [window("foot", tags=["terminal"])]
        self.assertEqual(watch.poll(), "prompt")
        self.open.assert_not_called()
        self.rows = [window("native-game")]
        self.assertEqual(watch.poll(), "running")
        self.assertEqual(watch.poll(), "running")
        self.open.assert_called_once_with("/proc/42/environ", "rb")

    def test_hidden_or_no_input_windows_do_not_start_play(self):
        watch = windows.Watch("311560")
        for args in (dict(hidden=True), dict(acceptsInput=False), dict(size=[32, 32]), dict(mapped=False)):
            self.rows = [window(**args)]
            self.assertNotEqual(watch.poll(), "running")
        self.assertEqual(self.sent, [])

    def test_splash_replacement_and_minimization_do_not_imply_exit(self):
        watch = windows.Watch("311560")
        self.rows = [window()]
        self.assertEqual(watch.poll(), "running")
        self.rows = []
        self.assertEqual(watch.poll(), "transition")
        self.now += windows.CLOSE_GRACE - .2
        self.assertEqual(watch.poll(), "transition")
        self.rows = [window(stableId="ab02")]
        self.assertEqual(watch.poll(), "running")
        self.assertEqual(len(self.sent), 2)
        self.rows = [window(hidden=True, visible=False, stableId="ab02")]
        self.now += 20
        self.assertEqual(watch.poll(), "running")
        self.rows = [window("foot", tags=["terminal"])]
        self.assertEqual(watch.poll(), "transition")
        self.now += windows.CLOSE_GRACE + .1
        self.assertEqual(watch.poll(), "closed")

    def test_ipc_failure_or_bad_snapshot_resets_the_close_timer(self):
        watch = windows.Watch("311560")
        self.rows = [window()]
        self.assertEqual(watch.poll(), "running")
        self.rows = []
        self.assertEqual(watch.poll(), "transition")
        self.now += 6
        with patch.object(windows, "_request", side_effect=TimeoutError):
            self.assertEqual(watch.poll(), "unavailable")
        self.now += 60
        self.assertEqual(watch.poll(), "transition")
        for self.rows in (None, {}, [{}], [window(address='0xA"lua')], [window(pid="42")],
                          [window(tags=[[]])], [window(size=[1])]):
            self.assertEqual(watch.poll(), "unavailable")
        self.rows = []
        self.now += 60
        self.assertEqual(watch.poll(), "transition")
        self.assertEqual(len(self.sent), 1)

    def test_rejects_invalid_ids_before_ipc(self):
        for appid in ("", "0", "001", "99\n", "1;cmd", "１２", "4294967296", "12345678901"):
            with self.assertRaises(ValueError):
                windows.Watch(appid)


if __name__ == "__main__":
    unittest.main()
