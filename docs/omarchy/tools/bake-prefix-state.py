#!/usr/bin/env python3
"""Bake the agent instructions' prefilled KV state into a seed the Agent APK ships.

A cold prefill of the agent system prompt costs about 90 ms per token (982 tokens, ~90 s on the
Fold). llama-server can write that slot to a file and load it back, and the proxy already does that
for every start after the first (docs/omarchy/llamacpp-backend.md, "Prefix state"). This tool turns
the state one phone produced into a seed that every install with the same model can load on its
FIRST start: the file, the sidecar the restore checks, and the manifest that says which launch key
and prompt digest it belongs to.

The state file is reused, not regenerated: what it holds (same model bytes, same engine binary,
same launch arguments, same pager environment, same system prompt) is exactly what the new key
describes. Only its label changes.

  # bake from a state file pulled off the phone, with the launch file it ran under
  docs/omarchy/tools/bake-prefix-state.py \\
      --from-file ~/.cache/omdroid/engine-kv-seed/prefix-96fc61399b2e7a5b-b7029669056ee60b.bin \\
      --sha256 658d0983456b8ff6d65e8c819b23a6fe55bbca5977bc60c4bc5872026cb7c2d7 \\
      --launch ~/.cache/omdroid/engine-kv-seed/ai-engine

  # pull both off a running phone instead (needs adb; untested in this round)
  docs/omarchy/tools/bake-prefix-state.py --serial <serial> \\
      --from-file /data/data/com.phoshdroid.tensorfold/files/usr/.../engine-kv/prefix-....bin \\
      --launch /data/data/com.phoshdroid.tensorfold/files/usr/.../.config/omdroid/ai-engine

  # the build runs this to decide whether the seed still matches the tree
  docs/omarchy/tools/bake-prefix-state.py --verify-only

The key comes from ai/prefix_state_key.py, the same module omdroid-ai.sh runs at every start, so a
seed is offered only to a launch that computes its key. The prompt digest comes from the tree's own
qwen-demo-server.py: a seed baked before a prompt change is dead weight, and --verify-only reports
it stale instead of shipping it.
"""

import argparse
import importlib.util
import os
import shutil
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
TREE = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
AI_DIR = os.path.join(TREE, "rootfs", "overlay", "etc", "phoshdroid", "ai")
DEFAULT_CATALOGUE = os.path.join(AI_DIR, "models.json")
DEFAULT_SERVER = os.path.join(AI_DIR, "qwen-demo-server.py")
DEFAULT_SEED_DIR = os.path.join(TREE, "rootfs", "prefix-seed")
SEED_FORMAT = "1"
PROPERTIES = "seed.properties"
SEED_FILE = "prefix.bin"


def fail(message):
    sys.stderr.write("bake-prefix-state: %s\n" % message)


def load_key_module():
    """The guest's own derivation, imported from the tree (never a copy of it)."""
    path = os.path.join(AI_DIR, "prefix_state_key.py")
    spec = importlib.util.spec_from_file_location("omdroid_prefix_state_key", path)
    if spec is None or spec.loader is None:
        raise SystemExit("bake-prefix-state: cannot load %s" % path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def sha256_file(path):
    import hashlib

    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            block = handle.read(1 << 20)
            if not block:
                break
            digest.update(block)
    return digest.hexdigest()


def parse_launch(text):
    """The launch file as omdroid-ai.sh reads it: arg= in order, and the pager env it exports.

    The file is never sourced there either: only backend=, port=, env=GGML_MOE_* and arg= lines
    mean anything, and everything else is ignored with a note.
    """
    backend = "tensorfold"
    args = []
    env = []
    notes = []
    for line in text.splitlines():
        if not line or line.startswith("#"):
            continue
        if line.startswith("backend="):
            backend = line[len("backend="):]
        elif line.startswith("port="):
            continue
        elif line.startswith("env="):
            pair = line[len("env="):]
            name = pair.split("=", 1)[0]
            if not pair.startswith("GGML_MOE_") or not name:
                notes.append("ignoring an env line the guest would not export: %s" % pair)
                continue
            env.append(pair)
        elif line.startswith("arg="):
            args.append(line[len("arg="):])
        else:
            notes.append("ignoring an unknown launch line: %s" % line)
    return backend, args, env, notes


def model_argument(args):
    """The value of the last -m, as omdroid-ai.sh finds it."""
    model = ""
    previous = ""
    for arg in args:
        if previous == "-m":
            model = arg
        previous = arg
    return model


def read_state_name(path):
    """(key, digest) from a state file name, or (None, None) when it is not one."""
    base = os.path.basename(path)
    for prefix in ("prefix-", "conversation-"):
        if not base.startswith(prefix) or not base.endswith(".bin"):
            continue
        rest = base[len(prefix):-len(".bin")]
        parts = rest.split("-")
        if len(parts) != 2:
            continue
        key, digest = parts
        if len(key) == 16 and len(digest) == 16 and all(c in "0123456789abcdef" for c in key + digest):
            return key, digest
    return None, None


def launch_key(module, launch_path, catalogue):
    """The key the phone computes for this launch file."""
    with open(launch_path, "r", encoding="utf-8") as handle:
        backend, args, env, notes = parse_launch(handle.read())
    for note in notes:
        fail(note)
    if backend != "llamacpp":
        raise SystemExit("bake-prefix-state: the launch file is a %s launch; only llama.cpp keeps prefix state" % backend)
    model = model_argument(args)
    if not model:
        raise SystemExit("bake-prefix-state: the launch file has no -m argument")
    # The engine binary is the one this tree ships: the phone runs the same overlay file.
    engine = os.path.join(AI_DIR, "bin", "llama-server")
    if not os.path.isfile(engine):
        raise SystemExit("bake-prefix-state: %s is missing; the seed must name the binary the phone runs" % engine)
    text = module.canonical_text(model, engine, args, env, catalogue, catalogue_only=True)
    if text is None:
        raise SystemExit("bake-prefix-state: could not derive the key (see above)")
    return module.key_of(text), text, model


def write_properties(path, fields, order):
    lines = ["format=%s" % SEED_FORMAT]
    lines += ["%s=%s" % (name, fields[name]) for name in order if name in fields]
    with open(path, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")


def read_properties(path):
    values = {}
    try:
        with open(path, "r", encoding="utf-8") as handle:
            for line in handle:
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                name, value = line.split("=", 1)
                values[name] = value
    except OSError:
        return None
    return values


PROPERTY_ORDER = ("key", "digest", "prompt", "model", "engine", "bytes", "sha256", "state", "source", "created")


def pull(serial, device_path, into):
    """adb pull one file off the phone (the only mode that needs a device)."""
    target = os.path.join(into, os.path.basename(device_path))
    command = ["adb"]
    if serial:
        command += ["-s", serial]
    command += ["pull", device_path, target]
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode != 0:
        raise SystemExit("bake-prefix-state: %s failed: %s" % (" ".join(command), result.stdout.strip()))
    return target


def bake(options, module, catalogue):
    state_path = options.from_file
    launch_path = options.launch
    scratch = None
    if options.serial is not None:
        scratch = tempfile.mkdtemp(prefix="omdroid-bake-")
        state_path = pull(options.serial, state_path, scratch)
        launch_path = pull(options.serial, launch_path, scratch)
    if not state_path or not os.path.isfile(state_path):
        raise SystemExit("bake-prefix-state: --from-file %s is not a file" % state_path)
    if not launch_path or not os.path.isfile(launch_path):
        raise SystemExit("bake-prefix-state: --launch %s is not a file" % launch_path)

    old_key, digest = read_state_name(state_path)
    if old_key is None:
        raise SystemExit(
            "bake-prefix-state: %s is not named prefix-<16 hex>-<16 hex>.bin; pass the state file itself"
            % os.path.basename(state_path)
        )

    tree_digest = module.prompt_digest(options.server)
    if tree_digest is None:
        raise SystemExit("bake-prefix-state: cannot read the prompt digest of %s" % options.server)
    if digest != tree_digest:
        raise SystemExit(
            "bake-prefix-state: the state was written for prompt digest %s and this tree ships %s; "
            "its content is a different prefix and cannot be reused" % (digest, tree_digest)
        )

    key, text, model = launch_key(module, launch_path, catalogue)
    model_name = os.path.basename(os.path.dirname(model))

    if options.print_text:
        sys.stdout.write(text)
    if options.dry_run:
        print("key=%s digest=%s model=%s state=%s" % (key, digest, model_name, os.path.basename(state_path)))
        return 0

    sha = options.sha256
    sidecar = state_path + ".sha256"
    if not sha and os.path.isfile(sidecar):
        with open(sidecar, "r", encoding="utf-8") as handle:
            fields = handle.read().split()
        sha = fields[0] if fields else None
    measured = sha256_file(state_path)
    if sha is None:
        sha = measured
        fail("no --sha256 and no sidecar: recording the digest computed here (%s)" % sha)
    elif sha != measured:
        raise SystemExit("bake-prefix-state: %s hashes to %s, not the recorded %s" % (state_path, measured, sha))

    seed_dir = os.path.join(options.seed_dir, model_name)
    os.makedirs(seed_dir, exist_ok=True)
    destination = os.path.join(seed_dir, SEED_FILE)
    if os.path.exists(destination):
        os.unlink(destination)
    try:
        os.link(state_path, destination)
    except OSError:
        shutil.copyfile(state_path, destination)
    with open(os.path.join(seed_dir, SEED_FILE + ".sha256"), "w", encoding="utf-8") as handle:
        handle.write("%s  %s\n" % (sha, "prefix-%s-%s.bin" % (key, digest)))

    fields = {
        "key": key,
        "digest": digest,
        "prompt": tree_digest,
        "model": model_name,
        "engine": module.sha256_file(os.path.join(AI_DIR, "bin", "llama-server")),
        "bytes": str(os.path.getsize(destination)),
        "sha256": sha,
        "state": "prefix-%s-%s.bin" % (key, digest),
        "source": os.path.basename(state_path),
        "created": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
    }
    write_properties(os.path.join(seed_dir, PROPERTIES), fields, PROPERTY_ORDER)
    if scratch:
        shutil.rmtree(scratch, ignore_errors=True)
    print("baked %s: key=%s digest=%s bytes=%s sha256=%s" % (seed_dir, key, digest, fields["bytes"], sha))
    return 0


def verify(options, module):
    """Check every seed in the directory against itself and against the tree."""
    seed_dir = options.seed_dir
    fields = {}
    problems = []
    stale = []
    if not os.path.isdir(seed_dir):
        write_report(options, {"status": "missing", "message": "no seed directory", "count": "0"})
        print("no baked seed in %s (gitignored build input); nothing to ship" % seed_dir)
        return 0
    models = sorted(
        name for name in os.listdir(seed_dir) if os.path.isdir(os.path.join(seed_dir, name))
    )
    tree_digest = module.prompt_digest(options.server)
    if tree_digest is None:
        problems.append("cannot read the prompt digest of %s" % options.server)
    kept = []
    for model in models:
        directory = os.path.join(seed_dir, model)
        values = read_properties(os.path.join(directory, PROPERTIES))
        if values is None:
            problems.append("%s has no %s" % (model, PROPERTIES))
            continue
        if values.get("format") != SEED_FORMAT:
            problems.append("%s has format=%s, expected %s" % (model, values.get("format"), SEED_FORMAT))
            continue
        seed = os.path.join(directory, SEED_FILE)
        size = values.get("bytes", "")
        sha = values.get("sha256", "")
        if not os.path.isfile(seed):
            problems.append("%s is missing %s" % (model, SEED_FILE))
            continue
        if not size.isdigit() or os.path.getsize(seed) != int(size):
            problems.append("%s: %s is %d bytes, the manifest says %s" % (model, SEED_FILE, os.path.getsize(seed), size))
            continue
        if len(sha) != 64:
            problems.append("%s has no 64-hex sha256" % model)
            continue
        if sha256_file(seed) != sha:
            problems.append("%s: %s does not hash to %s" % (model, SEED_FILE, sha))
            continue
        if values.get("digest") != values.get("prompt"):
            problems.append("%s: the manifest names two different prompt digests" % model)
            continue
        if tree_digest is not None and values.get("digest") != tree_digest:
            stale.append("%s: baked for prompt %s, the tree ships %s" % (model, values.get("digest"), tree_digest))
            continue
        kept.append(model)

    if problems:
        write_report(
            options,
            {"status": "corrupt", "message": "; ".join(problems), "count": str(len(models))},
        )
        for problem in problems:
            fail(problem)
        return 1
    if stale:
        write_report(options, {"status": "stale", "message": "; ".join(stale), "count": str(len(models))})
        for message in stale:
            fail("stale seed: %s" % message)
        return 3
    write_report(
        options,
        {
            "status": "ok",
            "message": "verified %d seed(s) for prompt %s" % (len(kept), tree_digest),
            "count": str(len(kept)),
            "models": ",".join(kept),
            "digest": tree_digest or "",
        },
    )
    print("verified %d seed(s) for prompt %s: %s" % (len(kept), tree_digest, ", ".join(kept)))
    return 0


def write_report(options, fields):
    if not options.report:
        return
    parent = os.path.dirname(os.path.abspath(options.report))
    os.makedirs(parent, exist_ok=True)
    write_properties(options.report, fields, ("status", "message", "count", "models", "digest"))


def main(argv):
    parser = argparse.ArgumentParser(description="Bake or verify the prefix-state seed the Agent APK ships.")
    parser.add_argument("--tree", default=TREE, help="the repository root (default: this tool's tree)")
    parser.add_argument("--seed-dir", default=None, help="where the seed is written (default <tree>/rootfs/prefix-seed)")
    parser.add_argument("--from-file", help="the prefix state file to bake")
    parser.add_argument("--launch", help="the ai-engine launch file the phone ran (device path with --serial)")
    parser.add_argument("--serial", nargs="?", const="", default=None, help="adb serial to pull both files from")
    parser.add_argument("--sha256", help="the digest recorded for the state file (default: its sidecar)")
    parser.add_argument("--server", default=None, help="the proxy module the prompt digest comes from")
    parser.add_argument("--verify-only", action="store_true", help="check the seed against the tree and exit")
    parser.add_argument("--print-text", action="store_true", help="print the canonical key text")
    parser.add_argument("--dry-run", action="store_true", help="derive and report, write nothing")
    parser.add_argument("--report", help="write a status report here (properties; the build reads it)")
    options = parser.parse_args(argv)

    if options.seed_dir is None:
        options.seed_dir = os.path.join(options.tree, "rootfs", "prefix-seed")
    options.server = options.server or os.path.join(options.tree, "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py")

    module = load_key_module()
    catalogue = module.load_catalogue(os.path.join(options.tree, "rootfs/overlay/etc/phoshdroid/ai/models.json"))

    if options.verify_only:
        return verify(options, module)
    return bake(options, module, catalogue)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
