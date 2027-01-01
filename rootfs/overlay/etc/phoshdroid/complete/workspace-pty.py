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
# Local SOCK_SEQPACKET keeps window changes separate from arbitrary input bytes.
ACCEPT = b"OK"
BUSY = b"BUSY"
WINDOW = b"W"
INPUT = b"I"
CHUNK = 16384


def write(fd, data):
    while data:
        data = data[os.write(fd, data):]


def size():
    return fcntl.ioctl(0, termios.TIOCGWINSZ, bytes(8))


def attach():
    with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as client:
        client.connect(PATH)
        if client.recv(8) != ACCEPT:
            print("A desktop window is already attached. Use Take on the phone first.", flush=True)
            return
        print("Attached to phone shell. Ctrl+] returns input to the phone.", flush=True)
        tty.setraw(0)
        # Wake select on SIGWINCH. Never write to the peer inside a signal handler.
        with contextlib.ExitStack() as stack:
            reader, writer = socket.socketpair()
            stack.enter_context(reader)
            stack.enter_context(writer)
            writer.setblocking(False)
            previous = signal.signal(signal.SIGWINCH, lambda *_: None)
            stack.callback(signal.signal, signal.SIGWINCH, previous)
            wakeup = signal.set_wakeup_fd(writer.fileno())
            stack.callback(signal.set_wakeup_fd, wakeup)
            client.sendall(WINDOW + size())
            while True:
                ready = select.select([client, 0, reader], [], [])[0]
                if client in ready:
                    data = client.recv(CHUNK)
                    if not data:
                        return
                    write(1, data)
                if reader in ready:
                    reader.recv(4096)
                    client.sendall(WINDOW + size())
                if 0 in ready:
                    data = os.read(0, 4096)
                    if not data or DETACH in data:
                        return
                    client.sendall(INPUT + data)


def serve():
    listener = socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET)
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
            sources = [master, 0, listener]
            if peer is not None:
                sources.append(peer)
            ready = select.select(sources, [], [])[0]
            if listener in ready:
                # A waiting second client must never inherit input after Take.
                incoming, _ = listener.accept()
                if peer is not None:
                    with incoming, contextlib.suppress(OSError):
                        incoming.sendall(BUSY)
                else:
                    peer = incoming
                    peer.settimeout(0.5)
                    try:
                        peer.sendall(ACCEPT)
                        for offset in range(0, len(history), CHUNK):
                            peer.sendall(history[offset:offset + CHUNK])
                    except OSError:
                        release()
            if master in ready:
                try:
                    data = os.read(master, CHUNK)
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
                    if data != DETACH:
                        write(master, data)
                elif DETACH in data:
                    release()
            if peer and peer in ready:
                try:
                    packet = peer.recv(4097)
                    if packet.startswith(WINDOW) and len(packet) == 9:
                        fcntl.ioctl(master, termios.TIOCSWINSZ, packet[1:])
                    elif packet.startswith(INPUT) and len(packet) > 1:
                        write(master, packet[1:])
                    else:
                        release()
                except OSError:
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
            try:
                attach()
            except (BrokenPipeError, ConnectionResetError):
                pass  # The phone took control while this window was sending input.
        else:
            serve()
    except (ConnectionRefusedError, FileNotFoundError):
        input("Start Terminal on the phone first. Press Enter to close.")
    finally:
        termios.tcsetattr(0, termios.TCSADRAIN, original)
