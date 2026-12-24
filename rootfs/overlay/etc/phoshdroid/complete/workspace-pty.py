#!/usr/bin/env python3
"""One interactive PTY. Phone retains the transcript while Foot borrows input."""
import contextlib
import fcntl
import os
import pty
import select
import signal
import socket
import sys
import termios
import tty

PATH = "/tmp/omdroid-terminal/shell.sock"
DETACH = b"\x1d"  # Ctrl+]


def write(fd, data):
    while data:
        data = data[os.write(fd, data):]


def size():
    return fcntl.ioctl(0, termios.TIOCGWINSZ, bytes(8))


def attach():
    with socket.socket(socket.AF_UNIX) as client:
        client.connect(PATH)
        client.sendall(size())
        print("Attached to phone shell. Ctrl+] returns input to the phone.", flush=True)
        tty.setraw(0)
        while True:
            ready = select.select([client, 0], [], [])[0]
            if client in ready:
                data = client.recv(16384)
                if not data:
                    return
                write(1, data)
            if 0 in ready:
                data = os.read(0, 4096)
                if not data or DETACH in data:
                    return
                client.sendall(data)


def serve():
    listener = socket.socket(socket.AF_UNIX)
    listener.bind(PATH)
    os.chmod(PATH, 0o600)
    listener.listen(1)
    print("Omarchy · Open Phone Terminal in Desktop to share this shell.", flush=True)
    pid, master = pty.fork()
    if pid == 0:
        os.execl("/bin/bash", "bash", "--norc", "-i")
    tty.setraw(0)
    peer = None
    history = bytearray()

    def resize(*_):
        if peer is None:
            fcntl.ioctl(master, termios.TIOCSWINSZ, size())

    def release():
        nonlocal peer
        peer.close()
        peer = None
        resize()

    signal.signal(signal.SIGWINCH, resize)
    resize()
    try:
        while True:
            ready = select.select([master, 0, peer or listener], [], [])[0]
            if listener in ready:
                peer, _ = listener.accept()
                peer.settimeout(0.5)
                try:
                    geometry = peer.recv(8, socket.MSG_WAITALL)
                    if len(geometry) != 8:
                        release()
                    else:
                        fcntl.ioctl(master, termios.TIOCSWINSZ, geometry)
                        peer.sendall(history)
                except OSError:
                    release()
            if master in ready:
                try:
                    data = os.read(master, 16384)
                except OSError:
                    return
                if not data:
                    return
                history.extend(data)
                del history[:-65536]
                write(1, data)
                if peer:
                    try:
                        peer.sendall(data)
                    except OSError:
                        release()
            if 0 in ready:
                data = os.read(0, 4096)
                if not data:
                    return
                if peer is None:
                    write(master, data)
                elif DETACH in data:
                    release()
            if peer and peer in ready:
                try:
                    data = peer.recv(4096)
                except OSError:
                    data = None
                if data:
                    write(master, data)
                else:
                    release()
    finally:
        os.close(master)
        listener.close()
        with contextlib.suppress(OSError):
            os.unlink(PATH)


if __name__ == "__main__":
    original = termios.tcgetattr(0)
    try:
        if "--attach" in sys.argv:
            attach()
        else:
            serve()
    except (ConnectionRefusedError, FileNotFoundError):
        input("Start Terminal on the phone first. Press Enter to close.")
    finally:
        termios.tcsetattr(0, termios.TCSADRAIN, original)
