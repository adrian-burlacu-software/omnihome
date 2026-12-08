#!/usr/bin/env python3
"""What a saved prefix state belongs to: the key in `prefix-<key>-<digest>.bin`.

The headless session keeps the agent instructions' prefilled KV state on disk, so a later engine
start loads it instead of prefilling 982 tokens (docs/omarchy/llamacpp-backend.md, "Prefix state").
The proxy names each file `prefix-<key>-<digest>.bin`: `<digest>` is the first 16 hex of the
sha256 of `warmup_system_prompt()`, and `<key>` says which model bytes, engine binary, launch
arguments and pager environment produced the state.

This module is the ONE derivation of `<key>`. The guest entry point (omdroid-ai.sh), the bake tool
(docs/omarchy/tools/bake-prefix-state.py) and the harness (docs/omarchy/tools/prefix-state-test.py)
all call it, so a phone and a workstation cannot disagree, and a seed baked here is offered only
where it is valid.

The key is CONTENT based:

- A catalogue-pinned model (the model directory's `*.gguf` names and byte sizes equal one catalogue
  entry's `files`) contributes that entry's `revision` and file sha256s. No mtime, so the same
  pinned download has the same key on every phone.
- Any other model keeps the mtime of its `*.gguf` files, which is only stable on the device that
  holds them. That is a deliberate fallback: nothing here knows the bytes of an unpinned model.
- The engine binary always contributes its content sha256 (16 MB, a few hundredths of a second on
  the workstation, well under a second on the phone) instead of its mtime, which differs per phone
  because the overlay writes the file when the APK is first started.
- The launch arguments and the pager environment are unchanged, minus the flags that do not change
  what a prefill computes: the socket, the port, the thread count and pinning, and the state
  directory itself.

usage:
  prefix_state_key.py --model <dir/file.gguf> --bin <llama-server> [--catalogue <models.json>]
                      [--env GGML_MOE_POOL=64 ...] [--print-text] [-- args...]
  prefix_state_key.py --prompt-digest --server <qwen-demo-server.py>

prints `key=<16 hex>`, or the canonical text it hashed with --print-text, or `digest=<16 hex>`.
"""

import argparse
import glob
import hashlib
import importlib.util
import json
import os
import sys

KEY_VERSION = "omdroid-prefix-key-v2"

# Flags whose value changes where or how fast the engine runs, never what a prefill computes.
# A docked start (six threads, a CPU mask) must not throw the handheld state away.
EXCLUDED_WITH_VALUE = frozenset(
    (
        "--host",
        "--port",
        "-t",
        "--threads",
        "-tb",
        "--threads-batch",
        "-C",
        "--cpu-mask",
        "-Cr",
        "--cpu-range",
        "--cpu-strict",
        "--slot-save-path",
    )
)


def fail(message):
    sys.stderr.write("prefix_state_key: %s\n" % message)


def sha256_file(path, chunk=1 << 20):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            block = handle.read(chunk)
            if not block:
                break
            digest.update(block)
    return digest.hexdigest()


def filtered_args(args):
    """The launch arguments that shape the state, in launch order.

    The value of every excluded flag is dropped with it: the guest rewrites `--host` and `--port`
    itself (unix socket, or the TCP fallback), and threads and pinning come from the device.
    """
    kept = []
    skip_next = False
    for arg in args:
        if skip_next:
            skip_next = False
            continue
        if arg in EXCLUDED_WITH_VALUE:
            skip_next = True
            continue
        kept.append(arg)
    return kept


def load_catalogue(path):
    try:
        with open(path, "r", encoding="utf-8") as handle:
            document = json.load(handle)
    except (OSError, ValueError):
        return []
    models = document.get("models") if isinstance(document, dict) else None
    return [entry for entry in models if isinstance(entry, dict)] if isinstance(models, list) else []


def pinned_entry(catalogue, model_name):
    """The catalogue pin of `model_name`: its revision and its (name, bytes, sha256) files."""
    for entry in catalogue:
        if entry.get("path") != model_name:
            continue
        files = entry.get("files")
        revision = entry.get("revision")
        if not isinstance(files, list) or not files or not isinstance(revision, str) or not revision:
            continue
        wanted = []
        for item in files:
            if not isinstance(item, dict):
                wanted = []
                break
            name, size, sha = item.get("path"), item.get("bytes"), item.get("sha256")
            if not all(isinstance(value, (str, int)) for value in (name, size, sha)):
                wanted = []
                break
            if not isinstance(name, str) or not isinstance(sha, str) or not isinstance(size, int):
                wanted = []
                break
            wanted.append((name, size, sha))
        if wanted:
            return revision, wanted
    return None, None


def model_lines(model_path, catalogue, catalogue_only=False):
    """The model identity lines of the canonical text, or None when the model cannot be read."""
    model_dir = os.path.dirname(os.path.abspath(model_path))
    model_name = os.path.basename(model_dir)
    revision, wanted = pinned_entry(catalogue, model_name)

    if wanted is not None:
        if catalogue_only:
            # No weights on this host: the manifest is the catalogue, and the phone re-checks the
            # names and sizes against the real directory before it takes the pinned branch.
            matches = True
        else:
            on_disk = sorted(
                (os.path.basename(path), os.path.getsize(path)) for path in glob.glob(os.path.join(model_dir, "*.gguf"))
            )
            matches = on_disk == sorted((name, size) for name, size, _ in wanted)
        if matches:
            lines = ["model=pin", "model.path=%s" % model_name, "model.revision=%s" % revision]
            lines += ["model.file=%s %d %s" % (name, size, sha) for name, size, sha in wanted]
            return lines

    if catalogue_only:
        fail("the model directory %s is not pinned by the catalogue, and this host has no weights " % model_name +
             "to take its file sizes and mtimes from")
        return None

    files = sorted(glob.glob(os.path.join(model_dir, "*.gguf")))
    if not files:
        fail("no *.gguf in the model directory %s" % model_dir)
        return None
    lines = ["model=mtime", "model.path=%s" % model_name]
    lines += ["model.file=%s %d %d" % (os.path.basename(path), os.path.getsize(path), int(os.path.getmtime(path)))
              for path in files]
    return lines


def canonical_text(model_path, engine_bin, args, env, catalogue, catalogue_only=False):
    """The exact text the key hashes, so a disagreement is one diff away."""
    if not os.path.isfile(engine_bin):
        fail("engine binary not found: %s" % engine_bin)
        return None
    model = model_lines(model_path, catalogue, catalogue_only=catalogue_only)
    if model is None:
        return None
    lines = [KEY_VERSION]
    lines += ["arg=%s" % arg for arg in filtered_args(args)]
    lines += ["env=%s" % item for item in env]
    lines += model
    lines += ["engine=%s" % sha256_file(engine_bin)]
    return "\n".join(lines) + "\n"


def key_of(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:16]


def prompt_digest(server_path):
    """The digest the proxy puts in every state file name: sha256(warmup_system_prompt())[:16]."""
    spec = importlib.util.spec_from_file_location("omdroid_qwen_demo_server", server_path)
    if spec is None or spec.loader is None:
        fail("cannot load the proxy module %s" % server_path)
        return None
    module = importlib.util.module_from_spec(spec)
    try:
        spec.loader.exec_module(module)
    except Exception as failure:  # noqa: BLE001 - any import failure is the same answer here
        fail("cannot import the proxy module %s: %s" % (server_path, failure))
        return None
    return hashlib.sha256(module.warmup_system_prompt().encode("utf-8")).hexdigest()[:16]


def main(argv):
    parser = argparse.ArgumentParser(description="Derive the prefix-state key of one engine launch.")
    parser.add_argument("--catalogue", default="/etc/phoshdroid/ai/models.json")
    parser.add_argument("--model", help="the -m GGUF of the launch")
    parser.add_argument("--bin", dest="engine_bin", help="the engine binary (llama-server)")
    parser.add_argument("--env", action="append", default=[], help="a pager environment NAME=VALUE")
    parser.add_argument("--print-text", action="store_true", help="print the canonical text instead of the key")
    parser.add_argument(
        "--catalogue-only",
        action="store_true",
        help="this host has no weights: take the pinned file list from the catalogue",
    )
    parser.add_argument("--prompt-digest", action="store_true", help="print the proxy's prompt digest")
    parser.add_argument("--server", help="the proxy module the prompt digest comes from")
    parser.add_argument("args", nargs="*", help="the launch arguments, after --")
    options = parser.parse_args(argv)

    if options.prompt_digest:
        if not options.server:
            fail("--prompt-digest needs --server <qwen-demo-server.py>")
            return 2
        digest = prompt_digest(options.server)
        if digest is None:
            return 2
        print("digest=%s" % digest)
        return 0

    if not options.model or not options.engine_bin:
        fail("--model and --bin are required")
        return 2
    text = canonical_text(
        options.model,
        options.engine_bin,
        options.args,
        options.env,
        load_catalogue(options.catalogue),
        catalogue_only=options.catalogue_only,
    )
    if text is None:
        return 2
    if options.print_text:
        sys.stdout.write(text)
        return 0
    print("key=%s" % key_of(text))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
