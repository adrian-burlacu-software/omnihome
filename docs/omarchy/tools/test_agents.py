#!/usr/bin/env python3
"""Exercise consent, real launcher argv and reversible native integration."""
import importlib.util
import json
import os
from pathlib import Path
import pty
import select
import subprocess
import sys
import tempfile
import time
import unittest

sys.dont_write_bytecode = True
OVERLAY = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete"
LAUNCHER = OVERLAY / "bin/omdroid-codex"
spec = importlib.util.spec_from_file_location("agents_override", OVERLAY / "agents-override.py")
integration = importlib.util.module_from_spec(spec)
spec.loader.exec_module(integration)


class LauncherTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.config = self.root / "config with spaces"
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.record = self.root / "argv.json"
        fake = self.bin / "codex"
        fake.write_text(f'''#!{sys.executable}
import json, os, sys
from pathlib import Path
Path(os.environ["CODEX_TEST_RECORD"]).write_text(json.dumps(sys.argv[1:]))
''')
        fake.chmod(0o755)
        self.env = dict(os.environ, PATH=str(self.bin) + ":/usr/bin:/bin",
                        XDG_CONFIG_HOME=str(self.config), CODEX_TEST_RECORD=str(self.record))

    def run_launcher(self, *args):
        return subprocess.run(["bash", str(LAUNCHER), *args], env=self.env,
                              cwd=self.root, input="", capture_output=True, text=True)

    def test_headless_launch_does_not_grant_consent_or_execute(self):
        result = self.run_launcher("exec", "hello")
        self.assertEqual(1, result.returncode)
        self.assertIn("--enable-full-access", result.stderr)
        self.assertFalse(self.record.exists())
        self.assertFalse(self.config.exists())

    def test_explicit_consent_launches_with_human_approvals_and_literal_args(self):
        self.assertEqual(0, self.run_launcher("--enable-full-access").returncode)
        marker = self.config / "omdroid/codex-full-access"
        self.assertEqual("enabled\n", marker.read_text())
        self.assertEqual(0o600, marker.stat().st_mode & 0o777)
        prompt = "spaces; $(touch should-not-exist) `false`"
        result = self.run_launcher("exec", "--", prompt)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([
            "--no-daemon", "--sandbox", "danger-full-access",
            "--ask-for-approval", "on-request", "-c", 'approvals_reviewer="user"',
            "exec", "--", prompt,
        ], json.loads(self.record.read_text()))
        self.assertFalse((self.root / "should-not-exist").exists())

    def test_revocation_blocks_the_next_launch_and_preserves_other_config(self):
        self.run_launcher("--enable-full-access")
        other = self.config / "omdroid/other-setting"
        other.write_text("keep\n")
        self.assertEqual(0, self.run_launcher("--disable-full-access").returncode)
        self.assertIn("disabled", self.run_launcher("--status").stdout)
        self.assertEqual(1, self.run_launcher().returncode)
        self.assertFalse(self.record.exists())
        self.assertEqual("keep\n", other.read_text())

    def test_interactive_prompt_cancel_and_accept(self):
        for answer, expected in [("\n", 1), ("yes\n", 1), ("enable\n", 0)]:
            with self.subTest(answer=answer):
                master, slave = pty.openpty()
                process = subprocess.Popen(["bash", str(LAUNCHER), "--", "hello"],
                                           env=self.env, cwd=self.root, stdin=slave,
                                           stdout=slave, stderr=slave)
                os.close(slave)
                output = b""
                try:
                    deadline = time.monotonic() + 5
                    while b"press Enter to cancel:" not in output and time.monotonic() < deadline:
                        if select.select([master], [], [], 0.1)[0]:
                            output += os.read(master, 4096)
                    self.assertIn(b"press Enter to cancel:", output)
                    os.write(master, answer.encode())
                    self.assertEqual(expected, process.wait(timeout=5))
                finally:
                    if process.poll() is None:
                        process.kill()
                        process.wait()
                    os.close(master)
                self.assertEqual(expected == 0, self.record.exists())


class NativeIntegrationTest(unittest.TestCase):
    def make_tree(self, root):
        originals = {}
        for name, replacements in integration.REPLACEMENTS.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            originals[name] = "\n".join(a for a, _ in replacements) + "\n"
            path.write_text(originals[name])
        return originals

    def run_adapter(self, root, operation="apply"):
        return subprocess.run([sys.executable, str(OVERLAY / "agents-override.py"),
                               operation, "--omarchy", str(root)],
                              capture_output=True, text=True)

    def test_launcher_failure_keeps_panel_suppressed_and_undoes_earlier_override(self):
        for already_enabled in (False, True):
            with self.subTest(already_enabled=already_enabled), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                original = self.make_tree(root)
                if already_enabled:
                    self.assertEqual(0, self.run_adapter(root).returncode)
                launcher = root / "bin/omarchy-agent"
                # An upstream change replaces the launcher after a prior apply,
                # or precedes the first apply. Neither may enable discovery.
                launcher.write_text("#!/bin/bash\nchanged upstream launcher\n")
                result = self.run_adapter(root)
                self.assertEqual(1, result.returncode)
                self.assertIn("panel not enabled: consent launcher unavailable", result.stderr)
                self.assertIn(integration.EXPECTED_SHA256["bin/omarchy-agent"], result.stderr)
                self.assertEqual("#!/bin/bash\nchanged upstream launcher\n", launcher.read_text())
                panel = "shell/plugins/agents/Main.qml"
                self.assertEqual(original[panel], (root / panel).read_text())

    def test_full_cli_apply_repeat_and_remove_restore_all_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            original = self.make_tree(root)
            self.assertEqual(0, self.run_adapter(root).returncode)
            self.assertIn(integration.OMDROID_COMMAND, (root / "bin/omarchy-agent").read_text())
            self.assertNotIn(integration.PROOT_GUARD, (root / "shell/plugins/agents/Main.qml").read_text())
            second = self.run_adapter(root)
            self.assertEqual(0, second.returncode)
            self.assertEqual("", second.stdout)
            self.assertEqual(0, self.run_adapter(root, "remove").returncode)
            for name, text in original.items():
                self.assertEqual(text, (root / name).read_text())

    def test_apply_is_idempotent_and_remove_restores_each_file(self):
        for name, replacements in integration.REPLACEMENTS.items():
            with self.subTest(name=name):
                original = "\n// unrelated upstream text\n".join(a for a, _ in replacements)
                patched = integration.adapt(original, replacements)
                self.assertEqual(patched, integration.adapt(patched, replacements))
                self.assertEqual(original, integration.adapt(patched, replacements, remove=True))
                self.assertEqual(original, integration.adapt(original, replacements, remove=True))

    def test_changed_upstream_is_not_partly_written(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "omarchy-agent"
            path.write_text(integration.MISSING_COMMAND + "\nchanged command\n")
            original = path.read_bytes()
            with self.assertRaises(ValueError):
                integration.update(path, integration.REPLACEMENTS["bin/omarchy-agent"])
            self.assertEqual(original, path.read_bytes())

    def test_atomic_update_preserves_executable_bits(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "command"
            path.write_text("old\n")
            path.chmod(0o755)
            integration.update(path, (("old", "new"),))
            self.assertEqual("new\n", path.read_text())
            self.assertEqual(0o755, path.stat().st_mode & 0o777)
            self.assertEqual([path], list(Path(tmp).iterdir()))

    def test_standalone_codex_selection_bypasses_mise_but_other_agents_keep_it(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            tools = root / "bin"
            tools.mkdir()
            for name, body in [("codex", "exit 0"), ("mise", 'echo mise >> "$TEST_MISE_LOG"; exit 0')]:
                path = tools / name
                path.write_text("#!/bin/bash\n" + body + "\n")
                path.chmod(0o755)
            # Retain the bundled selection control flow around the changed block.
            original = '''#!/bin/bash
set -e
agent=$1
agent_package=$agent
installing=false
agent_file=$TEST_AGENT_FILE
if [[ $installing == "false" ]] && ! mise where "$agent_package" &>/dev/null; then
  exit 12
fi
if ! mise use -g "$agent_package"; then exit 13; fi
mkdir -p "$(dirname "$agent_file")"
printf '%s\\n' "$agent" > "$agent_file"
'''
            script = root / "select"
            script.write_text(integration.adapt(original, integration.REPLACEMENTS["bin/omarchy-default-agent"]))
            env = dict(os.environ, OMARCHY_PROOT="1", PATH=str(tools) + ":/usr/bin:/bin",
                       TEST_AGENT_FILE=str(root / "default"), TEST_MISE_LOG=str(root / "mise.log"))
            subprocess.run(["bash", str(script), "codex"], env=env, check=True)
            self.assertEqual("codex\n", (root / "default").read_text())
            self.assertFalse((root / "mise.log").exists())
            subprocess.run(["bash", str(script), "claude"], env=env, check=True)
            self.assertEqual("claude\n", (root / "default").read_text())
            self.assertEqual(2, len((root / "mise.log").read_text().splitlines()))


if __name__ == "__main__":
    unittest.main()
