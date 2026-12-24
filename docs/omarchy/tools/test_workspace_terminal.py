#!/usr/bin/env python3
"""Exercise the shipped terminal relay with two real PTYs and one long command."""
import os
from pathlib import Path
import pty
import re
import select
import signal
import sys
import tempfile
import time

SOURCE = Path(__file__).resolve().parents[3] / "rootfs/overlay/etc/phoshdroid/complete/workspace-pty.py"


def launch(script, *args):
    pid, master = pty.fork()
    if pid == 0:
        os.chdir(script.parent)
        os.environ.update(PS1="phone$ ", HISTFILE="/dev/null", TERM="xterm")
        os.execv(sys.executable, [sys.executable, str(script), *args])
    return pid, master


def receive(master, pattern, timeout=8):
    data = b""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if select.select([master], [], [], 0.1)[0]:
            data += os.read(master, 4096)
            match = re.search(pattern, data)
            if match:
                return match
    raise AssertionError((pattern, data[-500:]))


def main():
    with tempfile.TemporaryDirectory(prefix="omdroid-terminal-") as tmp:
        work = Path(tmp)
        relay = work / "terminal.py"
        relay.write_text(SOURCE.read_text().replace("/tmp/omdroid-terminal/shell.sock", str(work / "shell.sock")))
        (work / "project").mkdir()
        pid, phone = launch(relay)
        try:
            receive(phone, rb"phone\$ ")
            os.write(phone, b"cd project; echo ID=$$; sleep 1; echo ran >> once; echo DONE=$$\n")
            shell = receive(phone, rb"ID=(\d+)").group(1)
            child, desk = launch(relay, "--attach")
            assert receive(desk, rb"ID=(\d+)").group(1) == shell
            os.write(desk, b"echo DESK=$$:$PWD\n")
            assert receive(desk, rb"DESK=(\d+):[^\r\n]*/project").group(1) == shell
            os.write(desk, b"\x1d")
            assert os.waitpid(child, 0)[1] == 0
            os.close(desk)
            assert receive(phone, rb"DONE=(\d+)").group(1) == shell
            os.write(phone, b"echo BACK=$$:$PWD\n")
            assert receive(phone, rb"BACK=(\d+):[^\r\n]*/project").group(1) == shell
            assert (work / "project/once").read_text() == "ran\n"
            # Closing Foot instead of explicitly detaching must also return input.
            child, desk = launch(relay, "--attach")
            receive(desk, rb"BACK=(\d+)")
            os.close(desk)
            os.waitpid(child, 0)
            os.write(phone, b"echo AGAIN=$$\n")
            assert receive(phone, rb"AGAIN=(\d+)").group(1) == shell
            os.write(phone, b"exit\n")
            assert os.waitpid(pid, 0)[1] == 0
            pid = None
        finally:
            if pid:
                os.kill(pid, signal.SIGKILL)
                os.waitpid(pid, 0)
            os.close(phone)
    print("VERDICT: PASS (one PID, working directory, scrollback and exactly one result across two attaches)")


if __name__ == "__main__":
    main()
