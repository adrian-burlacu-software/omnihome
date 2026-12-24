#!/usr/bin/env python3
"""Exercise the shipped terminal relay with two real PTYs and one long command."""
import fcntl
import os
from pathlib import Path
import pty
import re
import select
import signal
import struct
import sys
import tempfile
import termios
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


def resize(fd, rows, columns):
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, columns, 0, 0))


def expect_size(fd, rows, columns):
    # SIGWINCH and keyboard input travel separately. Wait for the new geometry.
    expected = f"{rows} {columns}".encode()
    label = f"GEOMETRY_{rows}_{columns}=".encode()
    os.write(fd, b'for i in {1..40}; do s=$(stty size); [[ $s == "' + expected +
             b'" ]] && break; sleep .05; done; echo ' + label + b'$s\n')
    assert receive(fd, label + rb"(\d+ \d+)").group(1) == expected


def check_handover(relay, phone, shell, work):
    child, desk = launch(relay, "--attach")
    try:
        assert receive(desk, rb"ID=(\d+)").group(1) == shell
        resize(desk, 35, 98)
        expect_size(desk, 35, 98)
        # A panel swap changes the phone geometry while Foot retains control.
        resize(phone, 50, 44)
        expect_size(desk, 35, 98)
        other, extra = launch(relay, "--attach")
        try:
            receive(extra, rb"already attached")
            assert os.waitpid(other, 0)[1] == 0
        finally:
            os.close(extra)
        os.write(phone, b"\x1d")  # Take must not pass control to a queued client.
        assert os.waitpid(child, 0)[1] == 0
        expect_size(phone, 50, 44)
        os.write(phone, b"echo TAKEN=$$\n")
        assert receive(phone, rb"TAKEN=(\d+)").group(1) == shell
        assert (work / "project/once").read_text() == "ran\n"
    finally:
        os.close(desk)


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
            check_handover(relay, phone, shell, work)
            os.write(phone, b"exit\n")
            assert os.waitpid(pid, 0)[1] == 0
            pid = None
        finally:
            if pid:
                os.kill(pid, signal.SIGKILL)
                os.waitpid(pid, 0)
            os.close(phone)
    print("VERDICT: PASS (one PID, directory, scrollback and one result, exclusive input, resize and Take)")


if __name__ == "__main__":
    main()
