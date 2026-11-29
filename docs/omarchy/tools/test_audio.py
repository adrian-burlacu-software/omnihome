#!/usr/bin/env python3
import importlib.util
from pathlib import Path
import tempfile
import sys
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
SOURCE = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/audio/omarchy-proot-audio.py"
spec = importlib.util.spec_from_file_location("audio", SOURCE)
audio = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audio)
panel_spec = importlib.util.spec_from_file_location("panel", SOURCE.with_name("panel-override.py"))
panel = importlib.util.module_from_spec(panel_spec)
panel_spec.loader.exec_module(panel)


class AudioTest(unittest.TestCase):
    def snapshot(self):
        return {"schema": 2, "mediaVolume": 40, "mediaMuted": False, "mediaVolumeFixed": False,
                "observed": {k: 10000 for k in ["mediaVolume", "mediaMuted", "mediaVolumeFixed"]}}

    def test_stale_or_unknown_host_volume_is_never_reported_as_current(self):
        snapshot = self.snapshot()
        self.assertEqual((40, False, False), audio.reading(snapshot, 12000))
        for now in (9999, 20000):
            with self.assertRaises(ValueError): audio.reading(snapshot, now)
        for field in ("mediaVolume", "mediaMuted", "mediaVolumeFixed"):
            invalid = self.snapshot()
            invalid[field] = None
            with self.assertRaises(ValueError): audio.reading(invalid, 12000)

    def test_a_slider_burst_leaves_only_the_latest_request(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(audio, "BRIDGE", Path(directory)):
            requests = Path(directory) / "requests"
            requests.mkdir()
            audio.request("media-volume:30")
            audio.request("media-volume:70")
            self.assertEqual(["media-volume.request"], [p.name for p in requests.iterdir()])
            self.assertEqual("media-volume:70\n", (requests / "media-volume.request").read_text())

    def test_invalid_commands_cannot_write_requests(self):
        for args in (["volume", "101"], ["volume", "-1"], ["volume", "1;reboot"],
                     ["volume", "9" * 5000], ["run", "settings"]):
            self.assertEqual(2, audio.main(args))

    def test_panel_override_enables_android_audio_without_changing_packaged_files(self):
        with tempfile.TemporaryDirectory() as directory:
            source, target = Path(directory) / "source", Path(directory) / "runtime"
            source.mkdir()
            original = "property bool prootAudioAvailable: false\nenabled: !!root.sink\n"
            (source / "Panel.qml").write_text(original)
            (source / "manifest.json").write_text('{"id":"omarchy.audio"}')
            (source / "Model.js").write_text("// sibling import")
            self.assertEqual(target / "manifest.json", panel.prepare(source, target))
            self.assertIn("root.prootAudio ? root.prootAudioAvailable : !!root.sink", (target / "Panel.qml").read_text())
            self.assertEqual(original, (source / "Panel.qml").read_text())
            self.assertEqual("// sibling import", (target / "Model.js").read_text())

    def test_updated_or_unknown_panels_are_used_without_overrides(self):
        with tempfile.TemporaryDirectory() as directory:
            source, target = Path(directory) / "source", Path(directory) / "runtime"
            source.mkdir()
            for text in ("enabled: !!root.sink", "property bool prootAudioAvailable: false\nenabled: root.prootAudioAvailable"):
                (source / "Panel.qml").write_text(text)
                self.assertEqual(source / "manifest.json", panel.prepare(source, target))
                self.assertFalse(target.exists())


if __name__ == "__main__": unittest.main()
