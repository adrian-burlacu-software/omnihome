"""Exercise the guest library's live loopback listing with local test sockets."""
import os
from pathlib import Path
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory

files = Path(sys.argv[1]).resolve()
library = files / "steam-ipc-arm64.so"
helper = files / "steam_sockets.py"
with TemporaryDirectory() as d, socket.socket() as server:
    server.bind(("127.0.0.1", 0))
    dest = server.getsockname()[1]
    server.listen()
    server.settimeout(15)
    base = Path(d)
    command = [sys.executable, "-I", str(helper), "-P", "-F", "upnR", "-i"]
    for name in ("steam", "steamwebhelper", "unrelated"):
        program = base / name
        program.symlink_to(sys.executable)
        ipc = base / (name + ".ipc")
        ipc.mkdir(mode=0o700)
        env = dict(os.environ, OMDROID_STEAM_OWNERS=str(ipc), LD_PRELOAD=str(library))
        def query(endpoint):
            result = subprocess.run([*command, endpoint], env=env, capture_output=True, text=True, timeout=8)
            assert not result.stderr, result.stderr
            assert result.returncode == (0 if result.stdout else 1)
            return result.stdout

        run = """import os, socket, sys
if sys.argv[2] == 'steamwebhelper':
    # A failed registration, then an occupied name on the next connection.
    ipc = os.environ["OMDROID_STEAM_OWNERS"]
    os.chmod(ipc, 0o755)
    with socket.create_connection(('127.0.0.1', int(sys.argv[1]))):
        pass
    os.chmod(ipc, 0o700)
    with open(ipc+"/owner-"+str(os.getpid())+"-0","x"):
        pass
s = socket.create_connection(('127.0.0.1', int(sys.argv[1])))
print('ready', flush=True)
input()
s.close()
print('closed', flush=True)
input()
"""
        with subprocess.Popen([str(program), "-I", "-c", run, str(dest), name], env=env, text=True,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
            try:
                if name == "steamwebhelper":
                    server.accept()[0].close()
                with server.accept()[0] as incoming:
                    assert proc.stdout.readline().strip() == "ready"
                    port = incoming.getpeername()[1]
                    address = f"TCP@127.0.0.1:{port}"
                    seen = query(address)
                    if name == "unrelated":
                        assert not seen and not list(ipc.iterdir()), seen
                    else:
                        assert seen == (f"p{proc.pid}\nR{os.getpid()}\nu{os.geteuid()}\n"
                                        f"n127.0.0.1:{port}->127.0.0.1:{dest}\n"), seen
                    if name == "steamwebhelper":
                        assert (ipc / f"owner-{proc.pid}-0").is_file()
                        assert (ipc / f"owner-{proc.pid}-1").is_socket()
                        print("PASS retry after unavailable directory and stale name")
                    assert not query(f"TCP@127.0.0.1:{dest}")
                    assert not query(f"TCP@192.0.2.1:{port}")
                    proc.stdin.write("\n")
                    proc.stdin.flush()
                    assert proc.stdout.readline().strip() == "closed"
                    assert not query(address)
                    proc.stdin.write("\n")
                    proc.stdin.flush()
                    assert proc.wait(timeout=8) == 0
                    assert not query(address)
                    print("PASS", name, "live identity, unmatched port, other address, close, exit")
            finally:
                if proc.poll() is None:
                    proc.terminate()
