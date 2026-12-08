#!/usr/bin/env python3
"""Time one cold start of the Agent engine, from the session script to the first token of a reply.

Runs inside the guest (or on a desktop against a staged tree): starts the real session script,
polls the engine and the proxy on their unix sockets, sends one message through the proxy the way the
chat page does, stops the session, and prints one JSON object.

What it records, all on one monotonic clock that starts when the script is spawned:
  engine_up_s      llama-server answers /v1/models (the model is loaded)
  warm_s           the proxy answers /api/status 200 "warm" (the app would now show the chat)
  first_token_s    the first token of the reply to a message sent the moment the proxy turned warm
  io.*             /proc/<engine pid>/io at engine-up, warm and after the reply
  page_cache.*     how much of the model files the page cache held before the start (mincore)

--drop-cache asks the kernel to drop the model files' clean pages first (POSIX_FADV_DONTNEED), so a
run starts from what a start after a reboot sees. It needs no root: the files belong to the caller.

The bench never touches a running session: it refuses to start while another llama-server is alive,
and stops its own session at once if one appears.
"""

import argparse
import ctypes
import http.client
import json
import mmap
import os
import re
import signal
import socket
import subprocess
import sys
import time


class UnixHTTPConnection(http.client.HTTPConnection):
    def __init__(self, path, timeout):
        super().__init__("localhost", timeout=timeout)
        self._path = path

    def connect(self):
        sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        sock.settimeout(self.timeout)
        try:
            sock.connect(self._path)
        except OSError:
            sock.close()
            raise
        self.sock = sock


def get_json(path, url, timeout=1.0):
    """(status, body) of a GET on a unix socket, or (None, None) while nothing answers."""
    conn = UnixHTTPConnection(path, timeout)
    try:
        conn.request("GET", url)
        resp = conn.getresponse()
        raw = resp.read()
        try:
            body = json.loads(raw or b"{}")
        except ValueError:
            body = {}
        return resp.status, body
    except (OSError, http.client.HTTPException):
        return None, None
    finally:
        conn.close()


def post_json(path, url, payload, timeout):
    """(status, body) of a JSON POST on a unix socket."""
    conn = UnixHTTPConnection(path, timeout)
    try:
        conn.request("POST", url, body=json.dumps(payload), headers={"content-type": "application/json"})
        resp = conn.getresponse()
        raw = resp.read()
        try:
            return resp.status, json.loads(raw or b"{}")
        except ValueError:
            return resp.status, {"raw": raw[:300].decode("utf-8", "replace")}
    except (OSError, http.client.HTTPException) as failure:
        return None, {"error": str(failure)}
    finally:
        conn.close()


def system_prefix(script):
    """The agent system prompt, read from the proxy that sits beside the session script."""
    import importlib.util

    sys.dont_write_bytecode = True
    spec = importlib.util.spec_from_file_location(
        "bench_proxy", os.path.join(os.path.dirname(script), "qwen-demo-server.py")
    )
    module = importlib.util.module_from_spec(spec)
    saved_argv, sys.argv = sys.argv, ["bench"]
    try:
        spec.loader.exec_module(module)
    finally:
        sys.argv = saved_argv
    return module.warmup_system_prompt()


def equivalence_probe(engine_socket, script, timeout):
    """One greedy question straight at the engine, with the log-probability of every token it picks.

    Two starts whose slots hold the same prefix state answer it the same way. It runs after the
    measured reply, so it costs the run nothing that is reported.
    """
    try:
        prefix = system_prefix(script)
    except Exception as failure:
        return {"error": "no prefix: %s" % failure}
    payload = {
        "messages": [{"role": "system", "content": prefix},
                     {"role": "user", "content": "List the files in my home directory."}],
        "max_tokens": 12, "temperature": 0, "stream": False, "cache_prompt": True,
        "logprobs": True, "top_logprobs": 1,
    }
    code, body = post_json(engine_socket, "/v1/chat/completions", payload, timeout)
    if code != 200:
        return {"error": "http %s: %s" % (code, str(body)[:200])}
    try:
        items = body["choices"][0]["logprobs"]["content"]
        timings = body.get("timings") or {}
        return {
            "tokens": [item.get("token") for item in items],
            "logprobs": [item.get("logprob") for item in items],
            "prompt_n": timings.get("prompt_n"), "cache_n": timings.get("cache_n"),
            "prompt_ms": timings.get("prompt_ms"), "predicted_ms": timings.get("predicted_ms"),
            "predicted_n": timings.get("predicted_n"),
        }
    except (KeyError, IndexError, TypeError) as failure:
        return {"error": "unexpected reply: %s" % failure}


def launch_file(home):
    """The model path and the engine socket named by ~/.config/omdroid/ai-engine."""
    args = []
    with open(os.path.join(home, ".config/omdroid/ai-engine")) as fh:
        for line in fh:
            if line.startswith("arg="):
                args.append(line[4:].rstrip("\n"))
    model = args[args.index("-m") + 1]
    engine_socket = args[args.index("--host") + 1]
    return model, engine_socket


def model_files(model):
    folder = os.path.dirname(model)
    return sorted(os.path.join(folder, name) for name in os.listdir(folder) if name.endswith(".gguf"))


_LIBC = ctypes.CDLL(None, use_errno=True)
_LIBC.mmap.restype = ctypes.c_void_p
_LIBC.mmap.argtypes = [ctypes.c_void_p, ctypes.c_size_t, ctypes.c_int, ctypes.c_int, ctypes.c_int, ctypes.c_long]
_LIBC.munmap.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
_LIBC.mincore.argtypes = [ctypes.c_void_p, ctypes.c_size_t, ctypes.c_void_p]


def cached_bytes(path):
    """Bytes of `path` the page cache holds right now, or None where mincore is not allowed."""
    size = os.path.getsize(path)
    if size == 0:
        return 0
    page = mmap.PAGESIZE
    fd = os.open(path, os.O_RDONLY)
    try:
        addr = _LIBC.mmap(None, size, mmap.PROT_READ, mmap.MAP_SHARED, fd, 0)
        if addr in (None, ctypes.c_void_p(-1).value):
            return None
        try:
            pages = (size + page - 1) // page
            vec = (ctypes.c_ubyte * pages)()
            if _LIBC.mincore(addr, size, vec) != 0:
                return None
            resident = sum(1 for flag in bytes(vec) if flag & 1)
            return min(size, resident * page)
        finally:
            _LIBC.munmap(addr, size)
    finally:
        os.close(fd)


def drop_cache(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.posix_fadvise(fd, 0, 0, os.POSIX_FADV_DONTNEED)
    finally:
        os.close(fd)


def proc_io(pid):
    out = {}
    try:
        with open("/proc/%d/io" % pid) as fh:
            for line in fh:
                key, _, value = line.partition(":")
                if key in ("rchar", "read_bytes", "write_bytes"):
                    out[key] = int(value)
        with open("/proc/%d/status" % pid) as fh:
            for line in fh:
                if line.startswith(("VmHWM:", "VmRSS:")):
                    out[line.split(":")[0]] = int(line.split()[1]) * 1024
    except (OSError, ValueError):
        pass
    return out


def other_engines(own_pid):
    """Pids of llama-server processes that are not this bench's engine."""
    found = []
    for name in os.listdir("/proc"):
        if not name.isdigit() or int(name) == own_pid:
            continue
        try:
            with open("/proc/%s/comm" % name) as fh:
                if fh.read().strip() == "llama-server":
                    found.append(int(name))
        except OSError:
            continue
    return found


def read_pid(state_dir):
    try:
        with open(os.path.join(state_dir, "engine/engine.pid")) as fh:
            return int(fh.read().strip() or "0") or None
    except (OSError, ValueError):
        return None


def first_reply(proxy_socket, prompt, max_tokens, agent, timeout, chat_id=None, to_the_end=False):
    """Send one message through the proxy; (seconds to the first token, text, events seen, ...).

    `to_the_end` reads until the proxy says the turn is done, so the turn is a finished one for it.
    """
    conn = UnixHTTPConnection(proxy_socket, timeout)
    message = {"prompt": prompt, "agent": agent, "max_tokens": max_tokens}
    if chat_id:
        message["chat_id"] = chat_id
    body = json.dumps(message)
    asked = time.monotonic()
    first = None
    pieces, kinds, stats, chat = [], [], None, chat_id
    try:
        conn.request("POST", "/api/chat/stream", body=body, headers={"content-type": "application/json"})
        resp = conn.getresponse()
        if resp.status != 200:
            return None, "", ["http %s: %s" % (resp.status, resp.read()[:300])], None, asked, chat
        chat = resp.getheader("x-chat-id") or chat
        buf = b""
        while True:
            chunk = resp.read1(4096)
            if not chunk:
                break
            buf += chunk
            while b"\n" in buf:
                raw, buf = buf.split(b"\n", 1)
                line = raw.decode("utf-8", "replace").strip()
                if not line.startswith("data:"):
                    continue
                payload = line[5:].strip()
                if payload == "[DONE]":
                    kinds.append("done")
                    continue
                try:
                    event = json.loads(payload)
                except ValueError:
                    continue
                piece = None
                if isinstance(event.get("choices"), list) and event["choices"]:
                    piece = (event["choices"][0].get("delta") or {}).get("content")
                elif event.get("type") == "delta":
                    piece = event.get("content")
                else:
                    kinds.append(str(event.get("type")))
                    if isinstance(event.get("stats"), dict):
                        stats = event["stats"]
                if piece:
                    if first is None:
                        first = time.monotonic()
                    pieces.append(piece)
            if "done" in kinds or (not to_the_end and len(pieces) >= max_tokens):
                break
    except (OSError, http.client.HTTPException) as failure:
        kinds.append("error: %s" % failure)
    finally:
        conn.close()
    return (first - asked if first is not None else None), "".join(pieces), kinds, stats, asked, chat


def saved_conversation(kv_dir, since_unix):
    """The conversation state written since `since_unix`, digest included, or None."""
    try:
        names = os.listdir(kv_dir)
    except OSError:
        return None
    for name in names:
        path = os.path.join(kv_dir, name)
        if not (name.startswith("conversation-") and name.endswith(".bin")):
            continue
        try:
            if os.path.getmtime(path) >= since_unix and os.path.getmtime(path + ".sha256") >= since_unix:
                return name
        except OSError:
            continue
    return None


def engine_log_facts(text):
    """What llama-server's own log says: its clock at `listening`, and every prompt evaluation."""
    def clock(stamp):
        # llama-server stamps its lines minutes.seconds.milliseconds.microseconds since its own start.
        minutes, seconds, millis, micros = (int(part) for part in stamp.split("."))
        return minutes * 60 + seconds + millis / 1000.0 + micros / 1e6

    facts: dict = {"prompt_evals": []}
    for line in text.splitlines():
        match = re.match(r"(\d+\.\d\d\.\d\d\d\.\d\d\d) ", line)
        if match and "loading model" in line:
            facts["load_start_s"] = clock(match.group(1))
        if match and "listening on" in line:
            facts["listening_s"] = clock(match.group(1))
        found = re.search(r"prompt eval time =\s*([0-9.]+) ms /\s*(\d+) tokens", line)
        if found:
            facts["prompt_evals"].append({"ms": float(found.group(1)), "tokens": int(found.group(2))})
    return facts


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--label", required=True)
    ap.add_argument("--script", default="/etc/phoshdroid/ai/omdroid-ai.sh")
    ap.add_argument("--prompt", default="What is the kernel version of this system?")
    ap.add_argument("--max-tokens", type=int, default=16)
    ap.add_argument("--no-agent", action="store_true", help="send the message as a plain chat turn")
    ap.add_argument("--drop-cache", action="store_true")
    ap.add_argument("--no-probe", action="store_true", help="skip the greedy equivalence question after the reply")
    ap.add_argument(
        "--conversation", choices=("save", "continue"), default="",
        help="save: a long first message in a new chat, then wait for the idle slot to be written; "
             "continue: the next message of that chat, in the session after",
    )
    ap.add_argument("--timeout", type=float, default=600.0)
    ap.add_argument("--out", default="")
    args = ap.parse_args()

    home = os.environ["HOME"]
    runtime = os.environ.get("XDG_RUNTIME_DIR", "/run/user/1000")
    proxy_socket = os.path.join(runtime, "omdroid-proxy.sock")
    state_dir = os.path.join(home, ".local/state/omdroid")
    model, engine_socket = launch_file(home)
    files = model_files(model)
    kv_dir = os.path.join(home, ".cache/omdroid/engine-kv")
    result = {"label": args.label, "drop_cache": args.drop_cache, "model_bytes": sum(os.path.getsize(f) for f in files)}

    foreign = other_engines(0)
    if foreign:
        result["refused"] = "another llama-server is running (pid %s)" % foreign
        print(json.dumps(result))
        return 3

    kv_files = [os.path.join(kv_dir, name) for name in os.listdir(kv_dir)] if os.path.isdir(kv_dir) else []
    result["state_files"] = {os.path.basename(f): os.path.getsize(f) for f in kv_files}
    if args.drop_cache:
        for path in files + kv_files:
            drop_cache(path)
    cached = [cached_bytes(f) for f in files]
    result["page_cache"] = {"model_cached_bytes": None if None in cached else sum(c or 0 for c in cached)}

    # engine.pid outlives a stopped session; an old pid here would be read as this run's engine.
    for stale in (proxy_socket, engine_socket, os.path.join(state_dir, "engine/engine.pid")):
        try:
            os.unlink(stale)
        except OSError:
            pass
    session_log = open(os.path.join(home, "bench-session-%s.log" % args.label), "ab")
    started = time.monotonic()
    result["started_unix"] = time.time()
    session_env = dict(os.environ)
    if args.conversation == "save":
        # The wait before the write is not what is measured; two seconds instead of sixty.
        session_env["OMDROID_AI_CONVERSATION_IDLE_S"] = "2"
    chat_file = os.path.join(home, "bench-chat-id")
    proc = subprocess.Popen(["bash", args.script], env=session_env, stdout=session_log, stderr=subprocess.STDOUT,
                            start_new_session=True)
    marks, io = {}, {}
    status = None
    aborted = None
    try:
        deadline = started + args.timeout
        next_foreign_check = started + 1.0
        engine_pid = None
        while time.monotonic() < deadline and proc.poll() is None:
            now = time.monotonic()
            if engine_pid is None:
                engine_pid = read_pid(state_dir)
                if engine_pid:
                    marks["engine_spawned_s"] = now - started
            if "proxy_up_s" not in marks or "engine_up_s" in marks:
                code, body = get_json(proxy_socket, "/api/status")
                if code is not None and "proxy_up_s" not in marks:
                    marks["proxy_up_s"] = time.monotonic() - started
                if code == 200 and (body or {}).get("engine_state") == "warm":
                    marks["warm_s"] = time.monotonic() - started
                    status = body
                    break
            if "engine_up_s" not in marks:
                code, _ = get_json(engine_socket, "/v1/models", timeout=0.5)
                if code == 200:
                    marks["engine_up_s"] = time.monotonic() - started
                    if engine_pid:
                        io["engine_up"] = proc_io(engine_pid)
            if now >= next_foreign_check:
                next_foreign_check = now + 1.0
                foreign = other_engines(engine_pid or 0)
                if foreign:
                    aborted = "another llama-server appeared (pid %s); this bench stopped its own" % foreign
                    break
            time.sleep(0.02 if "engine_up_s" not in marks else 0.05)
        if status is None and aborted is None:
            aborted = "never warm (session exit %s)" % proc.poll()
        if status is not None:
            if engine_pid:
                io["warm"] = proc_io(engine_pid)
            prompt, chat_id = args.prompt, None
            if args.conversation == "save":
                # Long enough that a state holding only the prefix could not account for it.
                # It starts with the run's own number: a conversation restored from an earlier run
                # must share the prefix with it and nothing after.
                prompt = "Run %d. List the files in my home directory. " % int(result["started_unix"]) + " ".join(
                    "Then tell me which of them changed in week %d." % week for week in range(1, 15))
            elif args.conversation == "continue":
                prompt = "And the hidden ones?"
                try:
                    with open(chat_file) as fh:
                        chat_id = fh.read().strip() or None
                except OSError:
                    chat_id = None
                if not chat_id:
                    raise SystemExit("no chat to continue: run --conversation save in this home first")
            ttft, text, kinds, stats, asked, chat = first_reply(
                proxy_socket, prompt, args.max_tokens, not args.no_agent, args.timeout,
                chat_id=chat_id, to_the_end=bool(args.conversation),
            )
            marks["message_sent_s"] = asked - started
            result["first_reply"] = {
                "ttft_s": ttft, "text": text, "events": kinds[:12], "stats": stats, "prompt": prompt,
            }
            if args.conversation:
                conversation = {"mode": args.conversation, "chat_id": chat}
                if chat:
                    _, stored = get_json(proxy_socket, "/api/chats/" + chat, timeout=5.0)
                    replies = [m for m in (stored or {}).get("messages") or [] if m.get("role") == "assistant"]
                    conversation["turn_stats"] = (replies[-1].get("stats") if replies else None) or stats
                if args.conversation == "save":
                    waited_from = time.monotonic()
                    name = None
                    while name is None and time.monotonic() - waited_from < 120 and proc.poll() is None:
                        name = saved_conversation(kv_dir, result["started_unix"])
                        if name is None:
                            time.sleep(0.25)
                    conversation["file"] = name
                    conversation["bytes"] = os.path.getsize(os.path.join(kv_dir, name)) if name else None
                    conversation["written_after_s"] = round(time.monotonic() - waited_from, 2)
                    if chat and name:
                        with open(chat_file, "w") as fh:
                            fh.write(chat + "\n")
                result["conversation"] = conversation
            if ttft is not None:
                marks["first_token_s"] = asked - started + ttft
            if engine_pid:
                io["after_reply"] = proc_io(engine_pid)
            _, final = get_json(proxy_socket, "/api/status", timeout=5.0)
            result["status"] = final or status
            # The probe goes straight to the engine and replaces what the slot holds: not in a
            # run whose slot is the thing being kept.
            if not args.no_probe and not args.conversation:
                result["probe"] = equivalence_probe(engine_socket, args.script, args.timeout)
                if engine_pid:
                    io["after_probe"] = proc_io(engine_pid)
    finally:
        proc.send_signal(signal.SIGTERM)
        try:
            proc.wait(timeout=60)
        except subprocess.TimeoutExpired:
            os.killpg(proc.pid, signal.SIGKILL)
            proc.wait()
        session_log.close()
    if aborted:
        result["aborted"] = aborted
    # A phone with its screen off may suspend under a bench that holds no wake lock. The monotonic
    # clock the marks use stops while it is suspended and the wall clock does not, so a gap between
    # the two says the marks are short by that much.
    result["clock_check"] = {
        "monotonic_s": round(time.monotonic() - started, 3),
        "wall_s": round(time.time() - result["started_unix"], 3),
    }
    result["marks"] = {key: round(value, 3) for key, value in marks.items()}
    result["io"] = io
    for name in ("ai.log", "ai-ui.log"):
        try:
            with open(os.path.join(state_dir, name), errors="replace") as fh:
                text = fh.read()
        except OSError:
            continue
        if name == "ai.log":
            result["engine_log"] = engine_log_facts(text)
        else:
            result["proxy_log"] = [
                line for line in text.splitlines()
                if line.startswith("demo: ") and '"' not in line and "serving on" not in line
            ][:20]
    result["state_files_after"] = (
        {name: os.path.getsize(os.path.join(kv_dir, name)) for name in os.listdir(kv_dir)} if os.path.isdir(kv_dir) else {}
    )
    result["leftover_engines"] = other_engines(0)
    line = json.dumps(result, sort_keys=True)
    print(line)
    if args.out:
        with open(args.out, "a") as fh:
            fh.write(line + "\n")
    return 0 if not aborted else 2


if __name__ == "__main__":
    sys.exit(main())
