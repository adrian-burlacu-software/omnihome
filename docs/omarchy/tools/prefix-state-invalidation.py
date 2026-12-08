#!/usr/bin/env python3
"""What invalidates a saved prefix state, measured on the shipped llama-server.

A state file is saved once by a baseline engine, then offered to engines that differ from it in one
thing each. For every case the script records what the engine itself does with the file:

  refused         the restore is answered with an error; the supervisor only has to fall back
  not reused      the file loads, but the warm-up that follows reuses few of its tokens
  same answers    the file loads, is reused, and a greedy question is answered exactly as by an
                  engine with the same change that prefilled the prefix itself
  OTHER ANSWERS   the file loads, is reused, and the answers differ: nothing in llama-server
                  notices, so only the supervisor's key or digest can keep the file away

Needs what the qemu tests need: qemu-aarch64 binfmt, an aarch64 glibc sysroot, the fixture GGUFs.

  prefix-state-invalidation.py --sysroot <dir> --model <fixture.gguf> --other-model <fixture2.gguf>
"""

import argparse
import http.client
import importlib.util
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "../../.."))
AI = os.path.join(REPO, "rootfs/overlay/etc/phoshdroid/ai")

BASE_ARGS = [
    "--alias", "fixture", "-lm", "mmap", "-nr", "-c", "4096", "-ub", "8", "-np", "1", "-cram", "0",
    "--no-warmup", "-fit", "off", "-rea", "off", "--no-webui", "-t", "4",
    # The fixture declares a 256-token context; the real prefix needs more (see the qemu test).
    "--override-kv", "qwen4exp.context_length=int:4096",
]
BASE_ENV = {
    "GGML_MOE_PAGER": "1", "GGML_MOE_POOL": "64", "GGML_MOE_BIAS": "0.005",
    "GGML_MOE_READERS": "4", "GGML_MOE_OVERLAP": "1",
}


class UnixHTTPConnection(http.client.HTTPConnection):
    def __init__(self, path, timeout):
        super().__init__("localhost", timeout=timeout)
        self._path = path

    def connect(self):
        sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        sock.settimeout(self.timeout)
        sock.connect(self._path)
        self.sock = sock


def replaced(args, flag, value):
    """`args` with the value after `flag` replaced, or the pair appended when it is not there."""
    out = list(args)
    if flag in out:
        out[out.index(flag) + 1] = value
    else:
        out += [flag, value]
    return out


class Engine:
    def __init__(self, work, binary, sysroot, model, args, env):
        self.sock = os.path.join(work, "engine.sock")
        if os.path.exists(self.sock):
            os.unlink(self.sock)
        self.log = open(os.path.join(work, "engine.log"), "ab")
        full_env = dict(os.environ, QEMU_LD_PREFIX=sysroot)
        for key in list(full_env):
            if key.startswith("GGML_MOE_"):
                del full_env[key]
        full_env.update(env)
        self.proc = subprocess.Popen(
            [binary, "-m", model, "--host", self.sock, "--slot-save-path", os.path.join(work, "kv") + "/"] + args,
            env=full_env, stdout=self.log, stderr=subprocess.STDOUT,
        )
        deadline = time.monotonic() + 90
        while time.monotonic() < deadline and self.proc.poll() is None:
            if self.call("GET", "/v1/models", timeout=2)[0] == 200:
                return
            time.sleep(0.2)
        self.stop()
        raise RuntimeError("the engine did not come up with %s" % args)

    def call(self, method, url, payload=None, timeout=300):
        conn = UnixHTTPConnection(self.sock, timeout)
        try:
            body = json.dumps(payload) if payload is not None else None
            conn.request(method, url, body=body, headers={"content-type": "application/json"})
            resp = conn.getresponse()
            raw = resp.read()
            try:
                return resp.status, json.loads(raw or b"{}")
            except ValueError:
                return resp.status, {"raw": raw[:200].decode("utf-8", "replace")}
        except (OSError, http.client.HTTPException) as failure:
            return None, {"error": str(failure)}
        finally:
            conn.close()

    def stop(self):
        if self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=30)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait()
        self.log.close()


def warm_up(engine, prefix):
    code, body = engine.call("POST", "/v1/chat/completions", {
        "messages": [{"role": "system", "content": prefix}, {"role": "user", "content": "Warm the prompt cache."}],
        "max_tokens": 1, "temperature": 0, "stream": False, "cache_prompt": True,
    })
    timings = body.get("timings") or {} if code == 200 else {}
    return code, timings.get("prompt_n"), timings.get("cache_n"), body


def probe(engine, prefix, sampling=None):
    payload = {
        "messages": [{"role": "system", "content": prefix},
                     {"role": "user", "content": "List the files in my home directory."}],
        "max_tokens": 12, "temperature": 0, "stream": False, "cache_prompt": True,
        "logprobs": True, "top_logprobs": 1,
    }
    payload.update(sampling or {})
    code, body = engine.call("POST", "/v1/chat/completions", payload)
    if code != 200:
        return None
    items = body["choices"][0]["logprobs"]["content"]
    return [(item.get("token"), item.get("logprob")) for item in items]


def compare(mine, reference):
    if mine is None or reference is None:
        return "no answer"
    if mine == reference:
        return "same answers"
    same_tokens = [tok for tok, _ in mine] == [tok for tok, _ in reference]
    drift = max((abs(a[1] - b[1]) for a, b in zip(mine, reference)), default=0.0)
    return "OTHER ANSWERS (%s, largest log-probability difference %.1e)" % (
        "same tokens" if same_tokens else "other tokens", drift)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--sysroot", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--other-model", required=True, help="a second model of the same architecture")
    ap.add_argument("--small-model", default="", help="optional: one more model file to offer the state to")
    ap.add_argument("--engine", default=os.path.join(AI, "bin/llama-server"))
    ap.add_argument("--json", default="")
    args = ap.parse_args()

    sys.dont_write_bytecode = True
    spec = importlib.util.spec_from_file_location("proxy_for_prefix", os.path.join(AI, "qwen-demo-server.py"))
    assert spec is not None and spec.loader is not None
    proxy = importlib.util.module_from_spec(spec)
    saved_argv, sys.argv = sys.argv, ["x"]
    spec.loader.exec_module(proxy)
    sys.argv = saved_argv
    prefix = proxy.warmup_system_prompt()

    work = tempfile.mkdtemp(prefix="prefix-state-invalidation-")
    kv = os.path.join(work, "kv")
    os.makedirs(kv)
    state = os.path.join(kv, "baseline.bin")

    def start(model=None, engine_args=None, env=None):
        return Engine(work, args.engine, args.sysroot, model or args.model,
                      BASE_ARGS if engine_args is None else engine_args, BASE_ENV if env is None else env)

    # The baseline: prefill, save, and note what its file looks like.
    engine = start()
    _, evaluated, _, _ = warm_up(engine, prefix)
    code, saved = engine.call("POST", "/slots/0?action=save", {"filename": "baseline.bin"})
    assert code == 200, saved
    engine.stop()
    raw = open(state, "rb").read()
    header = {"bytes": len(raw), "tokens": saved.get("n_saved"), "first_8_bytes_hex": raw[:8].hex(),
              "prefill_tokens": evaluated}

    def variant(name, data=None):
        path = os.path.join(kv, name)
        with open(path, "wb") as fh:
            fh.write(raw if data is None else data)
        return name

    def flipped(share):
        data = bytearray(raw)
        data[int(len(raw) * share)] ^= 0x40
        return bytes(data)

    wrong_version = bytearray(raw)
    wrong_version[4] ^= 0x7F
    sampling = {"temperature": 0.8, "seed": 7}
    cases = [
        ("the same launch (control)", {}, "baseline.bin", None),
        ("file cut to half its length", {}, variant("cut.bin", raw[: len(raw) // 2]), None),
        ("version field of the file changed", {}, variant("version.bin", bytes(wrong_version)), None),
        ("one bit flipped 10 % into the file, same length", {}, variant("flip10.bin", flipped(0.10)), None),
        ("one bit flipped 30 % into the file, same length", {}, variant("flip30.bin", flipped(0.30)), None),
        ("one bit flipped 60 % into the file, same length", {}, variant("flip60.bin", flipped(0.60)), None),
        ("one bit flipped 90 % into the file, same length", {}, variant("flip90.bin", flipped(0.90)), None),
        ("context smaller than the state (-c 512)", {"args": replaced(BASE_ARGS, "-c", "512")}, "baseline.bin", None),
        ("context smaller but large enough (-c 1024)", {"args": replaced(BASE_ARGS, "-c", "1024")}, "baseline.bin", None),
        ("KV cache type (-ctk q8_0 -ctv q8_0)", {"args": BASE_ARGS + ["-ctk", "q8_0", "-ctv", "q8_0"]}, "baseline.bin", None),
        ("another model of the same architecture", {"model": args.other_model}, "baseline.bin", None),
    ] + ([("a third model file", {"model": args.small_model}, "baseline.bin", None)] if args.small_model else []) + [
        ("rope frequency base (--rope-freq-base 5000)", {"args": BASE_ARGS + ["--rope-freq-base", "5000"]}, "baseline.bin", None),
        ("expert bias (GGML_MOE_BIAS 0.5)", {"env": dict(BASE_ENV, GGML_MOE_BIAS="0.5")}, "baseline.bin", None),
        ("expert pager off", {"env": {}}, "baseline.bin", None),
        ("thread count (-t 2)", {"args": replaced(BASE_ARGS, "-t", "2")}, "baseline.bin", None),
        ("micro-batch (-ub 32)", {"args": replaced(BASE_ARGS, "-ub", "32")}, "baseline.bin", None),
        ("sampling settings of the next request (temperature 0.8, seed 7)", {}, "baseline.bin", sampling),
        ("a prompt that differs in its first word", {"prefix": "Changed. " + prefix}, "baseline.bin", None),
    ]
    rows = []
    for name, change, filename, sample in cases:
        case_prefix = change.get("prefix", prefix)
        launch = dict(model=change.get("model"), engine_args=change.get("args"), env=change.get("env"))
        row = {"case": name}
        try:
            # What an engine with this change answers when it prefills the prefix itself.
            engine = start(**launch)
            warm_up(engine, case_prefix)
            reference = probe(engine, case_prefix, sample)
            engine.stop()
            # The same engine, given the baseline's file instead.
            engine = start(**launch)
            code, reply = engine.call("POST", "/slots/0?action=restore", {"filename": filename})
            row["restore_http"] = code
            if code != 200:
                error = reply.get("error")
                row["restore_error"] = str(error.get("message") if isinstance(error, dict) else reply)[:110]
                row["verdict"] = "refused"
            else:
                row["restored_tokens"] = reply.get("n_restored")
                _, evaluated, cached, _ = warm_up(engine, case_prefix)
                row["warmup_evaluated"], row["warmup_cached"] = evaluated, cached
                if not cached or cached < 0.9 * int(reply.get("n_restored") or 0):
                    row["verdict"] = "not reused"
                else:
                    row["verdict"] = compare(probe(engine, case_prefix, sample), reference)
            engine.stop()
        except Exception as failure:
            row["verdict"] = "could not run: %s" % failure
        rows.append(row)
        print("%-62s %s%s" % (
            name, row["verdict"],
            "" if "restore_http" not in row or row["restore_http"] == 200 and "warmup_cached" not in row else
            "  [restore %s%s]" % (row["restore_http"],
                                  ", warm-up evaluated %s, reused %s" % (row.get("warmup_evaluated"), row.get("warmup_cached"))
                                  if "warmup_cached" in row else ": " + str(row.get("restore_error")))), flush=True)
    print("baseline file:", json.dumps(header))
    if args.json:
        with open(args.json, "w") as fh:
            json.dump({"baseline": header, "cases": rows}, fh, indent=1)
    shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
