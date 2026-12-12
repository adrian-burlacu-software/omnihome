#!/usr/bin/env python3
"""Host tests for low-spec Snapdragon (4-6 GB) and non-Adreno guest scripts.

Covers:
  1. omdroid-chromium-flags.py: --software-gpu parks Vulkan/ANGLE flags and adds
     --disable-gpu/--disable-gpu-compositing, then restores them cleanly on KGSL;
     --low-mem bounds renderer processes and caches; remove restores original bytes.
  2. omdroid-brave-flags.py: --software-gpu and --low-mem apply and remove cleanly.
  3. omdroid-rootd.py + omdroid_root.py:
     - lazy wake via watcher + wake file starts broker on demand and completes sudo
     - absent watcher fails fast (< 1.5s)
     - reclaim file exits an idle broker cleanly and removes its socket
     - reclaim file never interrupts an in-flight sudo command
     - --idle-timeout exits cleanly once idle
"""
import os
import pwd
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
OVERLAY = ROOT / "rootfs/overlay/etc/phoshdroid"
CHROMIUM_FLAGS = OVERLAY / "complete/omdroid-chromium-flags.py"
BRAVE_FLAGS = OVERLAY / "complete/omdroid-brave-flags.py"
BROKER = OVERLAY / "omdroid-rootd.py"
SUDO = OVERLAY / "sudo"
ME = pwd.getpwuid(os.getuid()).pw_name


def run_py(script, args, env):
    return subprocess.run(
        [sys.executable, str(script), *args],
        env=env,
        capture_output=True,
        text=True,
        timeout=15,
    )


class BrowserLowSpecFlagsTest(unittest.TestCase):
    def test_chromium_software_gpu_parks_and_restores_angle_vulkan(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-lowspec-chr-") as tmp:
            cfg = Path(tmp) / ".config"
            cfg.mkdir()
            flags_file = cfg / "chromium-flags.conf"
            original = (
                "--ozone-platform=x11\n"
                "--use-gl=angle\n"
                "--use-angle=vulkan\n"
                "--enable-features=UseOzonePlatform\n"
            )
            flags_file.write_text(original)
            env = os.environ | {"HOME": tmp, "XDG_CONFIG_HOME": str(cfg), "PYTHONDONTWRITEBYTECODE": "1"}

            res = run_py(CHROMIUM_FLAGS, ["apply", "--software-gpu", "--low-mem"], env)
            self.assertEqual(res.returncode, 0, res.stderr)
            text = flags_file.read_text()
            self.assertIn("# omdroid parked: --use-gl=angle", text)
            self.assertIn("# omdroid parked: --use-angle=vulkan", text)
            self.assertIn("--disable-gpu", text)
            self.assertIn("--disable-gpu-compositing", text)
            self.assertIn("--renderer-process-limit=2", text)
            self.assertIn("--disk-cache-size=67108864", text)
            # X11 line stays active because --wayland was not passed
            self.assertIn("\n--ozone-platform=x11\n", "\n" + text)

            # Switching back to KGSL (no --software-gpu) unparks ANGLE/Vulkan
            res = run_py(CHROMIUM_FLAGS, ["apply"], env)
            self.assertEqual(res.returncode, 0, res.stderr)
            text = flags_file.read_text()
            self.assertNotIn("# omdroid parked: --use-gl=angle", text)
            self.assertIn("--use-gl=angle", text)
            self.assertIn("--use-angle=vulkan", text)
            self.assertNotIn("--disable-gpu", text)
            self.assertNotIn("--renderer-process-limit=2", text)

            # Remove restores the exact original file
            res = run_py(CHROMIUM_FLAGS, ["remove"], env)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertEqual(flags_file.read_text(), original)

    def test_brave_software_gpu_and_low_mem(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-lowspec-brave-") as tmp:
            cfg = Path(tmp) / ".config"
            cfg.mkdir()
            flags_file = cfg / "brave-flags.conf"
            env = os.environ | {"HOME": tmp, "XDG_CONFIG_HOME": str(cfg), "PYTHONDONTWRITEBYTECODE": "1"}

            res = run_py(BRAVE_FLAGS, ["apply", "--software-gpu", "--low-mem"], env)
            self.assertEqual(res.returncode, 0, res.stderr)
            text = flags_file.read_text()
            self.assertIn("--no-sandbox", text)
            self.assertIn("--disable-gpu", text)
            self.assertIn("--renderer-process-limit=2", text)

            res = run_py(BRAVE_FLAGS, ["remove"], env)
            self.assertEqual(res.returncode, 0, res.stderr)
            self.assertFalse(flags_file.exists())


class RootBrokerLowSpecTest(unittest.TestCase):
    def _start_broker(self, sock_path, extra_args=()):
        env = os.environ | {"PYTHONDONTWRITEBYTECODE": "1"}
        proc = subprocess.Popen(
            [sys.executable, str(BROKER), "--socket", str(sock_path), *extra_args],
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )
        deadline = time.monotonic() + 5.0
        while time.monotonic() < deadline:
            if Path(sock_path).exists():
                return proc
            if proc.poll() is not None:
                raise RuntimeError(f"broker exited early: {proc.stdout.read()}")
            time.sleep(0.02)
        proc.kill()
        raise TimeoutError("broker socket never appeared")

    def test_lazy_wake_starts_broker_when_watcher_present(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-wake-") as tmp:
            broker_dir = Path(tmp) / "omdroid-root"
            broker_dir.mkdir(mode=0o700)
            sock_path = broker_dir / "sock"
            (broker_dir / "watcher").write_text("1\n")
            wake_path = broker_dir / "wake"

            broker_holder = []

            def fake_host_watcher():
                deadline = time.monotonic() + 4.0
                while time.monotonic() < deadline:
                    if wake_path.exists():
                        wake_path.unlink(missing_ok=True)
                        broker_holder.append(self._start_broker(sock_path))
                        return
                    time.sleep(0.02)

            watcher = threading.Thread(target=fake_host_watcher, daemon=True)
            watcher.start()
            try:
                env = os.environ | {
                    "OMDROID_SUDO_SOCK": str(sock_path),
                    "OMDROID_ROOTD_DEFAULT_USER": ME,
                    "PYTHONDONTWRITEBYTECODE": "1",
                }
                res = subprocess.run(
                    [sys.executable, str(SUDO), "echo", "woke-ok"],
                    input="",
                    env=env,
                    capture_output=True,
                    text=True,
                    timeout=10,
                )
                self.assertEqual(res.returncode, 0, res.stderr)
                self.assertEqual(res.stdout.strip(), "woke-ok")
            finally:
                watcher.join(timeout=2)
                for p in broker_holder:
                    p.terminate()
                    p.wait(timeout=3)

    def test_absent_watcher_fails_fast(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-nowatch-") as tmp:
            sock_path = Path(tmp) / "sock"
            env = os.environ | {
                "OMDROID_SUDO_SOCK": str(sock_path),
                "OMDROID_ROOTD_DEFAULT_USER": ME,
                "PYTHONDONTWRITEBYTECODE": "1",
            }
            t0 = time.monotonic()
            res = subprocess.run(
                [sys.executable, str(SUDO), "true"],
                env=env,
                capture_output=True,
                text=True,
                timeout=5,
            )
            elapsed = time.monotonic() - t0
            self.assertEqual(res.returncode, 1)
            self.assertIn("not running", res.stderr)
            self.assertLess(elapsed, 1.5)

    def test_reclaim_waits_for_active_command_then_exits_cleanly(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-reclaim-") as tmp:
            broker_dir = Path(tmp) / "omdroid-root"
            broker_dir.mkdir(mode=0o700)
            sock_path = broker_dir / "sock"
            reclaim_path = broker_dir / "reclaim"
            proc = self._start_broker(sock_path)
            try:
                env = os.environ | {
                    "OMDROID_SUDO_SOCK": str(sock_path),
                    "OMDROID_ROOTD_DEFAULT_USER": ME,
                    "PYTHONDONTWRITEBYTECODE": "1",
                }
                # Start a 1.5s command, write reclaim while it is running; command must finish.
                cmd = subprocess.Popen(
                    [sys.executable, str(SUDO), "sh", "-c", "sleep 1.5; echo finished-ok"],
                    stdin=subprocess.DEVNULL,
                    env=env,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    text=True,
                )
                time.sleep(0.3)
                reclaim_path.write_text("reclaim\n")
                stdout, stderr = cmd.communicate(timeout=10)
                self.assertEqual(cmd.returncode, 0, stderr)
                self.assertEqual(stdout.strip(), "finished-ok")

                # Once idle, broker exits cleanly and unlinks its socket and reclaim marker.
                rc = proc.wait(timeout=5)
                self.assertEqual(rc, 0)
                self.assertFalse(sock_path.exists())
                self.assertFalse(reclaim_path.exists())
            finally:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=3)

    def test_idle_timeout_exits_cleanly(self):
        with tempfile.TemporaryDirectory(prefix="omdroid-idle-") as tmp:
            broker_dir = Path(tmp) / "omdroid-root"
            broker_dir.mkdir(mode=0o700)
            sock_path = broker_dir / "sock"
            proc = self._start_broker(sock_path, extra_args=("--idle-timeout", "0.5"))
            try:
                rc = proc.wait(timeout=5)
                self.assertEqual(rc, 0)
                self.assertFalse(sock_path.exists())
            finally:
                if proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=3)


if __name__ == "__main__":
    suite = unittest.defaultTestLoader.loadTestsFromModule(sys.modules[__name__])
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if result.wasSuccessful():
        print("VERDICT: PASS")
        sys.exit(0)
    print("VERDICT: FAIL")
    sys.exit(1)
