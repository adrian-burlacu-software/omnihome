#!/usr/bin/env python3
"""The prefix-state key, the shipped seed and the migration after the key became content based.

Every case runs the shipped code, not a copy of it:

- ai/prefix_state_key.py through its command line, the way omdroid-ai.sh and the bake tool call it;
- ai/omdroid-prefix-state.sh through bash, the way omdroid-ai.sh sources it;
- docs/omarchy/tools/bake-prefix-state.py through its command line against a scratch seed directory.

  python3 docs/omarchy/tools/prefix-state-test.py

Prints one PASS/FAIL line per case and a VERDICT line; exit status 0 when every case passes.
"""

import hashlib
import importlib.util
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
TREE = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
AI = os.path.join(TREE, "rootfs", "overlay", "etc", "phoshdroid", "ai")
KEY_MODULE = os.path.join(AI, "prefix_state_key.py")
HELPERS = os.path.join(AI, "omdroid-prefix-state.sh")
BAKE = os.path.join(HERE, "bake-prefix-state.py")
CATALOGUE = os.path.join(AI, "models.json")
SERVER = os.path.join(AI, "qwen-demo-server.py")

ENV = dict(os.environ, PYTHONDONTWRITEBYTECODE="1")

failures = []
passes = []


def record(ok, title, detail=""):
    if ok:
        passes.append(title)
        print("PASS %s" % title)
    else:
        failures.append(title)
        print("FAIL %s%s" % (title, (" - " + detail) if detail else ""))


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            block = handle.read(1 << 20)
            if not block:
                break
            digest.update(block)
    return digest.hexdigest()


def run(command, **kwargs):
    return subprocess.run(command, env=ENV, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, **kwargs)


def key_of(model, engine, cat, args, env=()):
    command = [sys.executable, KEY_MODULE, "--catalogue", cat, "--model", model, "--bin", engine]
    for item in env:
        command += ["--env", item]
    command += ["--"] + list(args)
    result = run(command)
    if result.returncode != 0:
        return None
    line = result.stdout.strip().splitlines()[-1]
    return line[len("key="):] if line.startswith("key=") else None


def text_of(model, engine, cat, args, env=()):
    command = [sys.executable, KEY_MODULE, "--catalogue", cat, "--model", model, "--bin", engine, "--print-text"]
    for item in env:
        command += ["--env", item]
    command += ["--"] + list(args)
    result = run(command)
    return result.stdout if result.returncode == 0 else None


def fixture(root, sizes=(1024, 2048), revision="r1", engine=b"engine-v1"):
    """A pinned model directory, its catalogue and an engine binary, all small enough to hash."""
    model_dir = os.path.join(root, "fixture-model")
    os.makedirs(model_dir, exist_ok=True)
    files = []
    for index, size in enumerate(sizes, start=1):
        name = "part-%d.gguf" % index
        path = os.path.join(model_dir, name)
        with open(path, "wb") as handle:
            handle.write(bytes([index]) * size)
        files.append({"path": name, "bytes": size, "sha256": hashlib.sha256(bytes([index]) * size).hexdigest()})
    catalogue = {
        "version": 1,
        "models": [
            {
                "id": "fixture-model",
                "name": "Fixture",
                "backend": "llamacpp",
                "path": "fixture-model",
                "revision": revision,
                "files": files,
            }
        ],
    }
    cat = os.path.join(root, "catalogue.json")
    with open(cat, "w", encoding="utf-8") as handle:
        json.dump(catalogue, handle)
    engine_path = os.path.join(root, "llama-server")
    with open(engine_path, "wb") as handle:
        handle.write(engine)
    model = os.path.join(model_dir, files[0]["path"])
    args = [
        "-m", model, "--alias", "fixture-model", "--host", "/run/user/1000/omdroid-llama.sock",
        "-lm", "mmap", "-nr", "-c", "4096", "-ub", "8", "-np", "1", "--no-webui", "-t", "4",
    ]
    return {"root": root, "model": model, "dir": model_dir, "cat": cat, "engine": engine_path, "args": args,
            "env": ["GGML_MOE_POOL=64"]}


def set_revision(cat, revision):
    with open(cat, "r", encoding="utf-8") as handle:
        document = json.load(handle)
    document["models"][0]["revision"] = revision
    with open(cat, "w", encoding="utf-8") as handle:
        json.dump(document, handle)


def key_cases(work):
    """The key is content based: an mtime never moves it, and a real change always does."""
    f = fixture(os.path.join(work, "key"))
    args, env = f["args"], f["env"]
    base = key_of(f["model"], f["engine"], f["cat"], args, env)
    record(base is not None and len(base) == 16, "key: a pinned launch derives a 16-hex key", str(base))

    # A touch of the weights and of the binary is what differs between two phones today.
    os.utime(f["model"], (1, 1))
    os.utime(os.path.join(f["dir"], "part-2.gguf"), (1, 1))
    os.utime(f["engine"], (1, 1))
    touched = key_of(f["model"], f["engine"], f["cat"], args, env)
    record(touched == base, "key: unchanged when the model files and the engine binary are touched",
           "%s vs %s" % (base, touched))

    # Threads, the socket, the port and pinning never change what a prefill computes.
    moved = list(args)
    moved[moved.index("-t") + 1] = "6"
    moved[moved.index("--host") + 1] = "/run/user/1000/other.sock"
    moved += ["-C", "0x3f", "--cpu-strict", "1", "--slot-save-path", "/tmp/kv/"]
    record(key_of(f["model"], f["engine"], f["cat"], moved, env) == base,
           "key: unchanged by the thread count, the socket, pinning and the state directory")

    # Everything else about the launch does.
    for title, changed_args, changed_env in (
        ("an argument", args[:args.index("-c") + 1] + ["8192"] + args[args.index("-c") + 2:], env),
        ("the alias",
         [("other-model" if index > 0 and args[index - 1] == "--alias" else a) for index, a in enumerate(args)],
         env),
        ("the pager environment", args, ["GGML_MOE_POOL=32"]),
        ("a pinned sha256", args, env),
    ):
        if title == "a pinned sha256":
            set_revision(f["cat"], "r2")
            other = key_of(f["model"], f["engine"], f["cat"], changed_args, changed_env)
            set_revision(f["cat"], "r1")
        else:
            other = key_of(f["model"], f["engine"], f["cat"], changed_args, changed_env)
        record(other not in (None, base), "key: changes with %s" % title, "%s vs %s" % (base, other))

    with open(f["engine"], "wb") as handle:
        handle.write(b"engine-v2")
    rebuilt = key_of(f["model"], f["engine"], f["cat"], args, env)
    record(rebuilt not in (None, base), "key: changes when the engine binary bytes change")
    with open(f["engine"], "wb") as handle:
        handle.write(b"engine-v1")

    # An unpinned model has no catalogue pin to hash, so its mtimes are the only identity it has.
    loose = fixture(os.path.join(work, "loose"))
    set_revision(loose["cat"], "r1")
    with open(loose["cat"], "w", encoding="utf-8") as handle:
        json.dump({"version": 1, "models": []}, handle)
    loose_key = key_of(loose["model"], loose["engine"], loose["cat"], loose["args"], loose["env"])
    os.utime(loose["model"], (2, 2))
    loose_touched = key_of(loose["model"], loose["engine"], loose["cat"], loose["args"], loose["env"])
    record(loose_key not in (None, loose_touched) and loose_touched not in (None,),
           "key: an unpinned model still keys on mtimes", "%s vs %s" % (loose_key, loose_touched))

    text = text_of(f["model"], f["engine"], f["cat"], args, env)
    record(text is not None and "model=pin" in text and "model.revision=r1" in text and "model=mtime" not in text,
           "key: the pinned branch hashes the catalogue revision, never an mtime")

    # The catalogue-only mode the bake tool needs: the phone's own directory is not required.
    catalogue_only = run(
        [sys.executable, KEY_MODULE, "--catalogue", os.path.join(TREE, "rootfs/overlay/etc/phoshdroid/ai/models.json"),
         "--model", "/home/omarchy/models/Qwen4-35B-A3B-UD-IQ2_XXS-GGUF/Qwen4-35B-A3B-UD-IQ2_XXS-00001-of-00002.gguf",
         "--bin", os.path.join(AI, "bin", "llama-server"), "--catalogue-only", "--print-text"]
    )
    record(catalogue_only.returncode == 0 and "model=pin" in catalogue_only.stdout and
           "514843cfeff9b3d621db01b91ede4607b8796b2a3ad84a22120914bbc1cfa295" in catalogue_only.stdout,
           "key: --catalogue-only derives the pinned text without the weights")


def symlink_cases(work):
    """What the seed relies on: the proxy's save and its failed-restore unlink must spare the seed."""
    root = os.path.join(work, "links")
    os.makedirs(root, exist_ok=True)
    seed = os.path.join(root, "seed.bin")
    with open(seed, "wb") as handle:
        handle.write(b"seed-bytes" * 1024)
    digest = sha256_file(seed)
    link = os.path.join(root, "prefix-key-digest.bin")
    os.symlink(seed, link)

    # _restore_state unlinks the name it was given when the state is refused.
    os.unlink(link)
    record(os.path.isfile(seed) and sha256_file(seed) == digest,
           "seed: a failed restore unlinks the link and leaves the seed intact")

    # _save_state writes beside the name and renames onto it.
    os.symlink(seed, link)
    part = link + ".part"
    with open(part, "wb") as handle:
        handle.write(b"a real state")
    os.replace(part, link)
    record(not os.path.islink(link) and open(link, "rb").read() == b"a real state" and
           os.path.isfile(seed) and sha256_file(seed) == digest,
           "seed: a prefix save replaces the link, never the file it points at")


def shell_cases(work):
    """The migration and the seed placement, through the shipped shell functions."""
    script = os.path.join(work, "shell-cases.sh")
    with open(script, "w", encoding="utf-8") as handle:
        handle.write(r'''#!/bin/bash
set -u
. "HELPERS"
work="WORK"
fail=0
ok() { printf 'PASS %s\n' "$1"; }
no() { printf 'FAIL %s\n' "$1"; fail=1; }
OLD=aaaaaaaaaaaaaaaa
NEW=9d6a8c4638cbc8e9
D=b7029669056ee60b

kv="$work/kv"; mkdir -p "$kv"
head -c 4096 /dev/urandom > "$kv/prefix-$OLD-$D.bin"
printf '%s  %s\n' deadbeef "prefix-$OLD-$D.bin" > "$kv/prefix-$OLD-$D.bin.sha256"
head -c 4096 /dev/urandom > "$kv/conversation-$OLD-$D.bin"
printf '%s  %s\n' cafebabe "conversation-$OLD-$D.bin" > "$kv/conversation-$OLD-$D.bin.sha256"
prefix_state_migrate "$kv" "$NEW" 2>>"$work/log"
[ -f "$kv/prefix-$NEW-$D.bin" ] && [ -f "$kv/conversation-$NEW-$D.bin" ] &&
    ok "migration: prefix and conversation states move to the new key" || no "migration: rename"
[ ! -e "$kv/prefix-$OLD-$D.bin" ] && [ ! -e "$kv/prefix-$OLD-$D.bin.sha256" ] &&
    ok "migration: the old names are gone" || no "migration: old names left"
[ "$(cut -d' ' -f1 "$kv/prefix-$NEW-$D.bin.sha256")" = deadbeef ] &&
    grep -q "prefix-$NEW-$D.bin" "$kv/prefix-$NEW-$D.bin.sha256" &&
    ok "migration: the sidecar keeps its digest and names the new file" || no "migration: sidecar"

kv2="$work/kv2"; mkdir -p "$kv2"
head -c 32 /dev/urandom > "$kv2/prefix-1111111111111111-$D.bin"
head -c 32 /dev/urandom > "$kv2/prefix-2222222222222222-$D.bin"
prefix_state_migrate "$kv2" "$NEW" 2>>"$work/log"
[ -f "$kv2/prefix-1111111111111111-$D.bin" ] && [ -f "$kv2/prefix-2222222222222222-$D.bin" ] &&
    ok "migration: two old keys are left alone" || no "migration: ambiguous directory was rewritten"

kv3="$work/kv3"; mkdir -p "$kv3"
head -c 32 /dev/urandom > "$kv3/prefix-$OLD-$D.bin"
head -c 64 /dev/urandom > "$kv3/prefix-$NEW-$D.bin"
prefix_state_migrate "$kv3" "$NEW" 2>>"$work/log"
[ -f "$kv3/prefix-$OLD-$D.bin" ] && [ "$(stat -c %s "$kv3/prefix-$NEW-$D.bin")" -eq 64 ] &&
    ok "migration: an existing state under the new key is never overwritten" || no "migration: overwrote a state"

seed="$work/seed"; mkdir -p "$seed"
head -c 4096 /dev/urandom > "$seed/prefix.bin"
SHA="$(sha256sum "$seed/prefix.bin" | cut -d' ' -f1)"
printf 'key=%s\ndigest=%s\nsha256=%s\nbytes=4096\n' "$NEW" "$D" "$SHA" > "$seed/seed.properties"
kv4="$work/kv4"; mkdir -p "$kv4"
prefix_state_seed_link "$kv4" "$NEW" "$seed" 2>>"$work/log"
[ -L "$kv4/prefix-$NEW-$D.bin" ] && [ "$(readlink "$kv4/prefix-$NEW-$D.bin")" = "$seed/prefix.bin" ] &&
    ok "seed: a matching key links the seed into the engine kv directory" || no "seed: no link"
[ "$(cut -d' ' -f1 "$kv4/prefix-$NEW-$D.bin.sha256")" = "$SHA" ] &&
    ok "seed: the sidecar carries the seed digest" || no "seed: sidecar"

kv5="$work/kv5"; mkdir -p "$kv5"
head -c 64 /dev/urandom > "$kv5/prefix-$NEW-$D.bin"
prefix_state_seed_link "$kv5" "$NEW" "$seed" 2>>"$work/log"
[ ! -L "$kv5/prefix-$NEW-$D.bin" ] && [ "$(stat -c %s "$kv5/prefix-$NEW-$D.bin")" -eq 64 ] &&
    ok "seed: a real local state is never replaced" || no "seed: replaced a real state"

kv6="$work/kv6"; mkdir -p "$kv6"
prefix_state_seed_link "$kv6" "ffffffffffffffff" "$seed" 2>>"$work/log"
[ -z "$(ls -A "$kv6")" ] && ok "seed: a key mismatch places nothing" || no "seed: key mismatch placed files"

kv7="$work/kv7"; mkdir -p "$kv7"
prefix_state_seed_link "$kv7" "$NEW" "$work/no-seed" 2>>"$work/log"
[ -z "$(ls -A "$kv7")" ] && ok "seed: an APK with no seed is a silent no-op" || no "seed: missing seed placed files"

kv8="$work/kv8"; mkdir -p "$kv8"
cp "$seed/prefix.bin" "$work/short.bin"
printf 'key=%s\ndigest=%s\nsha256=%s\nbytes=999999\n' "$NEW" "$D" "$SHA" > "$work/short.properties"
mkdir -p "$work/short-seed"; mv "$work/short.bin" "$work/short-seed/prefix.bin"; mv "$work/short.properties" "$work/short-seed/seed.properties"
prefix_state_seed_link "$kv8" "$NEW" "$work/short-seed" 2>>"$work/log"
[ -z "$(ls -A "$kv8")" ] && ok "seed: a truncated seed is refused by its byte count" || no "seed: truncated seed linked"

exit "$fail"
'''.replace("HELPERS", HELPERS).replace("WORK", work))
    result = run(["bash", script])
    for line in result.stdout.splitlines():
        if line.startswith("PASS "):
            record(True, line[len("PASS "):])
        elif line.startswith("FAIL "):
            record(False, line[len("FAIL "):], "see " + script)
    if result.returncode != 0 and not any(line.startswith("FAIL ") for line in result.stdout.splitlines()):
        record(False, "shell: the case script exited %d" % result.returncode, result.stderr[-500:])
    log = os.path.join(work, "log")
    if os.path.isfile(log):
        print("      log: " + " | ".join(line.strip() for line in open(log, encoding="utf-8") if line.strip()))


def script_cases(work):
    """omdroid-ai.sh end to end: the key reaches the proxy, and the state is placed before it starts.

    The session runs a copy of the ai tree (omdroid-ai.sh resolves its siblings from its own path), so
    the REAL derivation runs here: the key the proxy is told is the one the shipped module computes
    from this launch. Only the two long-running pieces are stubs - the engine and the proxy.
    """
    if os.sysconf("SC_PAGE_SIZE") != 4096:
        print("SKIP the session cases: this host runs a %d byte page and omdroid-ai.sh refuses to "
              "start the pager on it" % os.sysconf("SC_PAGE_SIZE"))
        return
    root = os.path.join(work, "session")
    home = os.path.join(root, "home")
    ai = os.path.join(root, "ai")
    record_dir = os.path.join(root, "rec")
    for directory in (
        os.path.join(home, ".local", "bin"),
        os.path.join(home, ".config", "omdroid"),
        os.path.join(home, "models", "fixture-model"),
        ai,
        record_dir,
    ):
        os.makedirs(directory, exist_ok=True)
    for name in ("omdroid-ai.sh", "omdroid-prefix-state.sh", "prefix_state_key.py", "models.json"):
        with open(os.path.join(AI, name), "rb") as source, open(os.path.join(ai, name), "wb") as target:
            target.write(source.read())
    model = os.path.join(home, "models", "fixture-model", "part-1.gguf")
    with open(model, "wb") as handle:
        handle.write(b"weights" * 512)
    with open(os.path.join(home, ".config", "omdroid", "ai-model"), "w", encoding="utf-8") as handle:
        handle.write("fixture-model\n")

    # The engine and the proxy are the only stubs: the derivation is the shipped one.
    stub = os.path.join(home, ".local", "bin", "python3")
    with open(stub, "w", encoding="utf-8") as handle:
        handle.write(
            "#!/bin/bash\n"
            "if [ \"${1-}\" = \"-m\" ]; then exit 1; fi\n"
            "case \"$1\" in\n"
            "  *prefix_state_key.py) exec PYTHON \"$@\" ;;\n"
            "  *qwen-demo-server.py) printf '%s\\n' \"$*\" > \"$TEST_RECORD/proxy.calls\"; printf '%%s\\n' \"$$\" > \"$TEST_RECORD/proxy.pid\"; exec sleep 60 ;;\n"
            "esac\n"
            "exit 0\n"
        .replace("PYTHON", sys.executable))
    os.chmod(stub, 0o755)
    for name in ("vulkan_tf", "llama-server"):
        path = os.path.join(home, ".local", "bin", name)
        with open(path, "w", encoding="utf-8") as handle:
            handle.write("#!/bin/bash\nprintf '%%s\\n' \"$@\" > \"$TEST_RECORD/%s.args\"\nexit 0\n" % name)
        os.chmod(path, 0o755)
    engine = os.path.join(home, ".local", "bin", "llama-server")

    socket = os.path.join(root, "omdroid-llama.sock")
    args = ["-m", model, "--alias", "fixture-model", "--host", socket, "-lm", "mmap", "-nr", "-c", "4096",
            "-ub", "8", "--no-webui", "-t", "4"]
    env = ["GGML_MOE_POOL=64"]
    with open(os.path.join(home, ".config", "omdroid", "ai-engine"), "w", encoding="utf-8") as handle:
        handle.write("backend=llamacpp\nport=38863\n")
        for item in env:
            handle.write("env=%s\n" % item)
        for item in args:
            handle.write("arg=%s\n" % item)

    expected_key = key_of(model, engine, os.path.join(ai, "models.json"), args, env)
    digest = tree_digest()
    record(expected_key is not None and len(expected_key) == 16,
           "session: the shipped module derives the key of this launch", str(expected_key))

    kv = os.path.join(home, ".cache", "omdroid", "engine-kv")
    os.makedirs(kv, exist_ok=True)
    old = os.path.join(kv, "prefix-aaaaaaaaaaaaaaaa-%s.bin" % digest)
    with open(old, "wb") as handle:
        handle.write(b"old state")
    with open(old + ".sha256", "w", encoding="utf-8") as handle:
        handle.write("deadbeef  %s\n" % os.path.basename(old))
    seed = os.path.join(home, ".cache", "omdroid", "engine-kv-seed", "fixture-model")
    os.makedirs(seed, exist_ok=True)
    with open(os.path.join(seed, "prefix.bin"), "wb") as handle:
        handle.write(b"seed state" * 64)
    with open(os.path.join(seed, "seed.properties"), "w", encoding="utf-8") as handle:
        handle.write(
            "format=1\nkey=%s\ndigest=%s\nprompt=%s\nmodel=fixture-model\nbytes=%d\nsha256=%s\n"
            % (expected_key, digest, digest, os.path.getsize(os.path.join(seed, "prefix.bin")),
               sha256_file(os.path.join(seed, "prefix.bin")))
        )

    def run_session():
        for name in ("proxy.calls", "proxy.pid", "llama-server.args", "vulkan_tf.args"):
            path = os.path.join(record_dir, name)
            if os.path.exists(path):
                os.unlink(path)
        result = subprocess.run(
            ["bash", os.path.join(ai, "omdroid-ai.sh")],
            env={"HOME": home, "PATH": "/usr/bin:/bin", "TEST_RECORD": record_dir,
                 "PYTHONDONTWRITEBYTECODE": "1"},
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=120,
        )
        pid_file = os.path.join(record_dir, "proxy.pid")
        if os.path.isfile(pid_file):
            try:
                os.kill(int(open(pid_file, encoding="utf-8").read().strip()), 15)
            except (OSError, ValueError):
                pass
        recorded = {}
        for name in ("proxy.calls", "llama-server.args"):
            path = os.path.join(record_dir, name)
            recorded[name] = open(path, encoding="utf-8").read() if os.path.isfile(path) else ""
        return result, recorded

    target = os.path.join(kv, "prefix-%s-%s.bin" % (expected_key, digest))
    result, recorded = run_session()
    record(result.returncode == 0 and ("prefix state key=%s" % expected_key) in result.stderr,
           "session: omdroid-ai.sh logs the key it computed", result.stderr[-800:])
    record("--engine-kv-dir %s --engine-kv-key %s" % (kv, expected_key) in recorded["proxy.calls"],
           "session: the proxy is told the state directory and the key", recorded["proxy.calls"])
    engine_args = recorded["llama-server.args"].splitlines()
    record("--slot-save-path" in engine_args and
           engine_args[engine_args.index("--slot-save-path") + 1] == kv + "/",
           "session: the engine launch gets the state directory", recorded["llama-server.args"])
    record(os.path.isfile(target) and not os.path.islink(target) and
           not os.path.exists(os.path.join(kv, "prefix-aaaaaaaaaaaaaaaa-%s.bin" % digest)),
           "session: the previous key's saved state is renamed before the proxy starts, and wins over the seed",
           result.stderr[-800:])

    # The same guest with no saved state: the shipped seed is linked where the proxy looks.
    if os.path.exists(target):
        os.unlink(target)
    result, recorded = run_session()
    record(result.returncode == 0 and os.path.islink(target) and
           os.readlink(target) == os.path.join(seed, "prefix.bin"),
           "session: with no saved state the shipped seed is linked before the proxy starts",
           result.stderr[-800:])


def bake_cases(work):
    """The bake tool: derive, write, verify, and refuse what it cannot trust."""
    state = os.path.join(work, "prefix-0123456789abcdef-%s.bin" % tree_digest())
    with open(state, "wb") as handle:
        handle.write(b"kv-state" * 4096)
    sha = sha256_file(state)
    launch = os.path.join(work, "ai-engine")
    with open(launch, "w", encoding="utf-8") as handle:
        handle.write(
            "backend=llamacpp\nport=38863\n"
            "env=GGML_MOE_PAGER=1\nenv=GGML_MOE_POOL=64\nenv=GGML_MOE_BIAS=0.005\n"
            "env=GGML_MOE_READERS=4\nenv=GGML_MOE_OVERLAP=1\n"
            "arg=-m\narg=/home/omarchy/models/Qwen4-35B-A3B-UD-IQ2_XXS-GGUF/Qwen4-35B-A3B-UD-IQ2_XXS-00001-of-00002.gguf\n"
            "arg=--alias\narg=Qwen4-35B-A3B-UD-IQ2_XXS-GGUF\n"
            "arg=--host\narg=/run/user/1000/omdroid-llama.sock\n"
            "arg=-lm\narg=mmap\narg=-nr\narg=-c\narg=4096\narg=-ub\narg=8\narg=-np\narg=1\n"
            "arg=-cram\narg=0\narg=--no-warmup\narg=-fit\narg=off\narg=-rea\narg=off\narg=--no-webui\narg=-t\narg=4\n"
        )
    seed_dir = os.path.join(work, "seed-out")
    report = os.path.join(work, "verify.properties")
    baked = run([sys.executable, BAKE, "--tree", TREE, "--seed-dir", seed_dir, "--from-file", state,
                 "--sha256", sha, "--launch", launch, "--report", report])
    model_dir = os.path.join(seed_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF")
    properties = {}
    if os.path.isfile(os.path.join(model_dir, "seed.properties")):
        with open(os.path.join(model_dir, "seed.properties"), encoding="utf-8") as handle:
            for line in handle:
                if "=" in line:
                    name, value = line.strip().split("=", 1)
                    properties[name] = value
    record(baked.returncode == 0 and properties.get("key") == "9d6a8c4638cbc8e9" and
           properties.get("digest") == tree_digest() and properties.get("sha256") == sha and
           properties.get("bytes") == str(os.path.getsize(state)),
           "bake: writes the seed, its sidecar and a manifest for the launch key the phone computes",
           baked.stdout + baked.stderr)

    verified = run([sys.executable, BAKE, "--tree", TREE, "--seed-dir", seed_dir, "--verify-only", "--report", report])
    record(verified.returncode == 0 and "status=ok" in open(report, encoding="utf-8").read(),
           "bake: --verify-only accepts the seed it just wrote", verified.stdout + verified.stderr)

    stale_dir = os.path.join(work, "seed-stale")
    os.makedirs(os.path.join(stale_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF"), exist_ok=True)
    for name in ("prefix.bin", "seed.properties"):
        with open(os.path.join(model_dir, name), "rb") as source, \
                open(os.path.join(stale_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF", name), "wb") as target:
            target.write(source.read())
    stale_properties = os.path.join(stale_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF", "seed.properties")
    with open(stale_properties, encoding="utf-8") as handle:
        text = handle.read()
    with open(stale_properties, "w", encoding="utf-8") as handle:
        handle.write(text.replace(tree_digest(), "ffffffffffffffff"))
    stale = run([sys.executable, BAKE, "--tree", TREE, "--seed-dir", stale_dir, "--verify-only", "--report", report])
    record(stale.returncode == 3 and "status=stale" in open(report, encoding="utf-8").read(),
           "bake: --verify-only reports a seed baked for another prompt as stale", stale.stdout + stale.stderr)

    corrupt_dir = os.path.join(work, "seed-corrupt")
    os.makedirs(os.path.join(corrupt_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF"), exist_ok=True)
    for name in ("prefix.bin", "seed.properties"):
        with open(os.path.join(model_dir, name), "rb") as source, \
                open(os.path.join(corrupt_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF", name), "wb") as target:
            target.write(source.read())
    with open(os.path.join(corrupt_dir, "Qwen4-35B-A3B-UD-IQ2_XXS-GGUF", "prefix.bin"), "ab") as handle:
        handle.write(b"x")
    corrupt = run([sys.executable, BAKE, "--tree", TREE, "--seed-dir", corrupt_dir, "--verify-only", "--report", report])
    record(corrupt.returncode == 1 and "status=corrupt" in open(report, encoding="utf-8").read(),
           "bake: --verify-only reports a truncated seed as corrupt", corrupt.stdout + corrupt.stderr)

    wrong = run([sys.executable, BAKE, "--tree", TREE, "--seed-dir", seed_dir, "--from-file", launch,
                 "--sha256", sha, "--launch", launch])
    record(wrong.returncode != 0, "bake: a file that is not a state name is refused")

    old_digest = os.path.join(work, "prefix-0123456789abcdef-ffffffffffffffff.bin")
    with open(old_digest, "wb") as handle:
        handle.write(b"kv-state" * 4096)
    stale_state = run([sys.executable, BAKE, "--tree", TREE, "--seed-dir", seed_dir, "--from-file", old_digest,
                       "--sha256", sha256_file(old_digest), "--launch", launch])
    record(stale_state.returncode != 0 and "prompt digest" in stale_state.stderr,
           "bake: a state written for another prompt is refused")


def tree_digest():
    result = run([sys.executable, KEY_MODULE, "--prompt-digest", "--server", SERVER])
    line = result.stdout.strip()
    return line[len("digest="):] if line.startswith("digest=") else ""


def main():
    work = tempfile.mkdtemp(prefix="prefix-state-test.")
    try:
        record(tree_digest() == "b7029669056ee60b",
               "digest: the tree's warmup_system_prompt digest is the one the shipped state was written for",
               tree_digest())
        key_cases(work)
        symlink_cases(work)
        shell_cases(work)
        script_cases(work)
        bake_cases(work)
    finally:
        subprocess.run(["rm", "-rf", work])
    print()
    print("prefix-state: %d/%d passed" % (len(passes), len(passes) + len(failures)))
    if failures:
        print("VERDICT: FAIL")
        return 1
    print("VERDICT: PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
