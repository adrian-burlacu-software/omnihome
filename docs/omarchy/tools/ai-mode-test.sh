#!/bin/bash
# Host-runnable test for the headless TensorFold guest entry point and its assets.
# No device, no Android, no GPU: builds a scratch sandbox with stub vulkan_tf and
# python3 binaries and fake model directories, then checks every contract rule.
#
# usage: ai-mode-test.sh
# Exit status 0 when every check passes.
set -u

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
ai_dir="$root/rootfs/overlay/etc/phoshdroid/ai"
script="$ai_dir/omdroid-ai.sh"
proxy_copy="$ai_dir/qwen-demo-server.py"
proxy_orig="$root/docs/omarchy/tech-demos/qwen/qwen-demo-server.py"
models_json="$ai_dir/models.json"
packager="$root/rootfs/package-omarchy-rootfs.sh"
host_python="$(command -v python3)"
fail=0

say() { printf '%s %s\n' "$1" "$2"; }
pass() { say PASS "$1"; }
bad() { say FAIL "$1"; fail=1; }

# 1. bash -n on the script.
if [ -x "$script" ] && bash -n "$script"; then
    pass "1. bash -n passes on executable omdroid-ai.sh"
else
    bad "1. bash -n or executable check failed for $script"
    echo "VERDICT: FAIL"
    exit 1
fi

# 2. No reference to desktop compositor or shell components.
forbidden="$(grep -inE 'cage|hyprland|quickshell|fit-x11|omarchy-watch|omarchy-plugin-index|plugin[- ]index|watcher' "$script" || true)"
if [ -z "$forbidden" ]; then
    pass "2. no reference to cage, Hyprland, Quickshell, fit-x11, omarchy-watch, watcher, or plugin index"
else
    bad "2. forbidden desktop reference found in omdroid-ai.sh: $forbidden"
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/ai-mode-test.XXXXXX")" || exit 1
cleanup() {
    # Reap any leftover stub proxy if a test exited unexpectedly.
    for pf in "$work"/*/rec/proxy.pid; do
        [ -f "$pf" ] || continue
        pid="$(cat "$pf" 2>/dev/null || true)"
        [ -n "$pid" ] && kill "$pid" 2>/dev/null || true
    done
    rm -rf "$work"
}
trap cleanup EXIT

make_sandbox() {
    # Usage: make_sandbox <case_name> <with_engine:0|1>
    local name="$1" with_engine="$2"
    local base="$work/$name"
    local home="$base/home"
    local rec="$base/rec"
    mkdir -p "$home/.local/bin" "$home/.config/omdroid" "$home/models" "$rec"

    cat > "$home/.local/bin/python3" <<'EOF'
#!/bin/bash
printf '%s %s\n' "$$" "$*" >> "$TEST_RECORD/proxy.calls"
printf '%s\n' "$$" > "$TEST_RECORD/proxy.pid"
printf 'proxy-stub: listening on 8081\n'
exec sleep 60
EOF
    chmod 755 "$home/.local/bin/python3"

    if [ "$with_engine" = "1" ]; then
        cat > "$home/.local/bin/vulkan_tf" <<'EOF'
#!/bin/bash
# Wait briefly so the background proxy stub finishes writing its startup record.
tries=0
while [ ! -s "$TEST_RECORD/proxy.pid" ] && [ "$tries" -lt 50 ]; do
    sleep 0.02
    tries=$((tries + 1))
done
printf '%s\n' "$@" > "$TEST_RECORD/engine.args"
{
    printf 'VK_ICD_FILENAMES=%s\n' "${VK_ICD_FILENAMES-}"
    printf 'VK_ICD_FILENAMES_SET=%s\n' "${VK_ICD_FILENAMES+1}"
    printf 'VULKAN_TF_PREFILL_CHUNK=%s\n' "${VULKAN_TF_PREFILL_CHUNK-}"
    printf 'VULKAN_TF_NO_VISION=%s\n' "${VULKAN_TF_NO_VISION-}"
    printf 'VULKAN_TF_NO_PACK=%s\n' "${VULKAN_TF_NO_PACK-}"
    printf 'PATH=%s\n' "${PATH-}"
} > "$TEST_RECORD/engine.env"
printf 'engine-stub: serving ready\n'
exit 0
EOF
        chmod 755 "$home/.local/bin/vulkan_tf"
    fi
}

run_case() {
    # Usage: run_case <case_name> [KEY=VALUE ...]
    local name="$1"
    shift
    local base="$work/$name"
    env -i \
        HOME="$base/home" \
        PATH="/usr/bin:/bin" \
        TEST_RECORD="$base/rec" \
        "$@" \
        bash "$script" > "$base/stdout" 2> "$base/stderr"
}

# 3. Missing model directory: explicit choice and absent-config default both fail cleanly.
make_sandbox "missing-explicit" 1
printf 'NoSuchModel-4bit\n' > "$work/missing-explicit/home/.config/omdroid/ai-model"
run_case "missing-explicit"
rc_me=$?
err_me="$(cat "$work/missing-explicit/stderr")"
lines_me="$(wc -l < "$work/missing-explicit/stderr")"

make_sandbox "missing-default" 1
run_case "missing-default"
rc_md=$?
err_md="$(cat "$work/missing-default/stderr")"
lines_md="$(wc -l < "$work/missing-default/stderr")"

if [ "$rc_me" -ne 0 ] && [ "$lines_me" -eq 1 ] && [ ! -s "$work/missing-explicit/stdout" ] &&
   printf '%s\n' "$err_me" | grep -qF "$work/missing-explicit/home/models/NoSuchModel-4bit" &&
   [ ! -e "$work/missing-explicit/rec/proxy.calls" ] && [ ! -e "$work/missing-explicit/rec/engine.args" ] &&
   [ "$rc_md" -ne 0 ] && [ "$lines_md" -eq 1 ] && [ ! -s "$work/missing-default/stdout" ] &&
   printf '%s\n' "$err_md" | grep -qF "$work/missing-default/home/models/Qwen3.5-9B-MLX-4bit" &&
   [ ! -e "$work/missing-default/rec/proxy.calls" ] && [ ! -e "$work/missing-default/rec/engine.args" ]; then
    pass "3. missing model directory exits non-zero with one readable line naming the expected path"
else
    bad "3. missing model check failed (explicit rc=$rc_me lines=$lines_me err=[$err_me]; default rc=$rc_md lines=$lines_md err=[$err_md])"
fi

# 4. Missing engine binary: exits non-zero with a readable message naming all three search paths.
make_sandbox "missing-engine" 0
mkdir -p "$work/missing-engine/home/models/Qwen3.5-9B-MLX-4bit"
run_case "missing-engine"
rc_eng=$?
err_eng="$(cat "$work/missing-engine/stderr")"
lines_eng="$(wc -l < "$work/missing-engine/stderr")"

if [ "$rc_eng" -ne 0 ] && [ "$lines_eng" -eq 1 ] && [ ! -s "$work/missing-engine/stdout" ] &&
   printf '%s\n' "$err_eng" | grep -qF "vulkan_tf" &&
   printf '%s\n' "$err_eng" | grep -qF "/etc/phoshdroid/ai/bin, $work/missing-engine/home/.local/bin and /usr/local/bin" &&
   [ ! -e "$work/missing-engine/rec/proxy.calls" ]; then
    pass "4. missing engine binary exits non-zero with one readable line naming /etc/phoshdroid/ai/bin first and all three search paths"
else
    bad "4. missing engine check failed (rc=$rc_eng lines=$lines_eng err=[$err_eng])"
fi

# 5. Happy path: engine args, Vulkan/TensorFold env vars, PATH, and ai.log tee.
make_sandbox "happy" 1
mkdir -p "$work/happy/home/models/Qwen3.5-9B-MLX-4bit"
run_case "happy"
rc_happy=$?
happy_home="$work/happy/home"
happy_rec="$work/happy/rec"
expected_args="$(printf '%s\n' serve "$happy_home/models/Qwen3.5-9B-MLX-4bit" --no-pack --max-context 2048 --host 127.0.0.1 --port 8080)"
actual_args="$(cat "$happy_rec/engine.args" 2>/dev/null || true)"
env_vk="$(grep '^VK_ICD_FILENAMES=' "$happy_rec/engine.env" 2>/dev/null || true)"
env_chunk="$(grep '^VULKAN_TF_PREFILL_CHUNK=' "$happy_rec/engine.env" 2>/dev/null || true)"
env_vision="$(grep '^VULKAN_TF_NO_VISION=' "$happy_rec/engine.env" 2>/dev/null || true)"
env_pack="$(grep '^VULKAN_TF_NO_PACK=' "$happy_rec/engine.env" 2>/dev/null || true)"
env_path="$(grep '^PATH=' "$happy_rec/engine.env" 2>/dev/null || true)"
ai_log="$happy_home/.local/state/omdroid/ai.log"

if [ "$rc_happy" -eq 0 ] &&
   [ "$actual_args" = "$expected_args" ] &&
   [ "$env_vk" = "VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json" ] &&
   [ "$env_chunk" = "VULKAN_TF_PREFILL_CHUNK=8" ] &&
   [ "$env_vision" = "VULKAN_TF_NO_VISION=1" ] &&
   [ "$env_pack" = "VULKAN_TF_NO_PACK=1" ] &&
   printf '%s\n' "$env_path" | grep -qF "PATH=/etc/phoshdroid/ai/bin:$happy_home/.local/bin:/usr/local/bin:" &&
   [ -f "$ai_log" ] && grep -qF "engine-stub: serving ready" "$ai_log" &&
   grep -qF "engine-stub: serving ready" "$work/happy/stdout"; then
    pass "5. happy path invokes vulkan_tf with model path, --port 8080, four Vulkan env vars, /etc/phoshdroid/ai/bin first in PATH, and tees ai.log"
else
    bad "5. happy path failed (rc=$rc_happy args=[$actual_args] env=[$env_vk|$env_chunk|$env_vision|$env_pack|$env_path] ai_log=$(cat "$ai_log" 2>/dev/null || echo missing))"
fi

# 6. Model choice file honoured; absent it, 9B wins when present, 2B when only 2B exists.
make_sandbox "choice-file" 1
mkdir -p "$work/choice-file/home/models/Qwen3.5-9B-MLX-4bit" \
         "$work/choice-file/home/models/Qwen3.5-2B-MLX-4bit"
printf 'Qwen3.5-2B-MLX-4bit\n' > "$work/choice-file/home/.config/omdroid/ai-model"
run_case "choice-file"
rc_cf=$?
model_cf="$(sed -n '2p' "$work/choice-file/rec/engine.args" 2>/dev/null || true)"

make_sandbox "default-9b" 1
mkdir -p "$work/default-9b/home/models/Qwen3.5-9B-MLX-4bit" \
         "$work/default-9b/home/models/Qwen3.5-2B-MLX-4bit"
run_case "default-9b"
rc_d9=$?
model_d9="$(sed -n '2p' "$work/default-9b/rec/engine.args" 2>/dev/null || true)"

make_sandbox "fallback-2b" 1
mkdir -p "$work/fallback-2b/home/models/Qwen3.5-2B-MLX-4bit"
run_case "fallback-2b"
rc_f2=$?
model_f2="$(sed -n '2p' "$work/fallback-2b/rec/engine.args" 2>/dev/null || true)"

if [ "$rc_cf" -eq 0 ] && [ "$model_cf" = "$work/choice-file/home/models/Qwen3.5-2B-MLX-4bit" ] &&
   [ "$rc_d9" -eq 0 ] && [ "$model_d9" = "$work/default-9b/home/models/Qwen3.5-9B-MLX-4bit" ] &&
   [ "$rc_f2" -eq 0 ] && [ "$model_f2" = "$work/fallback-2b/home/models/Qwen3.5-2B-MLX-4bit" ]; then
    pass "6. model choice file honoured; absent config picks 9B when present and 2B when only 2B exists"
else
    bad "6. model selection failed (choice rc=$rc_cf model=[$model_cf]; 9B rc=$rc_d9 model=[$model_d9]; 2B rc=$rc_f2 model=[$model_f2])"
fi

# 7. Proxy started exactly once, logged under ~/.local/state/omdroid/, and killed on exit.
proxy_calls_file="$happy_rec/proxy.calls"
proxy_count=0
[ -f "$proxy_calls_file" ] && proxy_count="$(wc -l < "$proxy_calls_file")"
proxy_line="$(cat "$proxy_calls_file" 2>/dev/null || true)"
proxy_pid="$(cat "$happy_rec/proxy.pid" 2>/dev/null || true)"
ui_log="$happy_home/.local/state/omdroid/ai-ui.log"
proxy_alive=0
if [ -n "$proxy_pid" ] && kill -0 "$proxy_pid" 2>/dev/null; then
    proxy_alive=1
fi

if [ "$proxy_count" -eq 1 ] &&
   printf '%s\n' "$proxy_line" | grep -qF "/etc/phoshdroid/ai/qwen-demo-server.py --port 8081 --engine http://127.0.0.1:8080" &&
   [ -f "$ui_log" ] && grep -qF "proxy-stub: listening on 8081" "$ui_log" &&
   [ "$proxy_alive" -eq 0 ]; then
    pass "7. proxy started once with expected args, logged under ~/.local/state/omdroid/ai-ui.log, and stopped on exit"
else
    bad "7. proxy check failed (count=$proxy_count line=[$proxy_line] ui_log=$(cat "$ui_log" 2>/dev/null || echo missing) alive=$proxy_alive)"
fi

# 8. No apostrophes inside comments in omdroid-ai.sh.
if "$host_python" - "$script" <<'PY'
import sys

path = sys.argv[1]
bad_lines = []
with open(path, "r", encoding="utf-8") as fh:
    for lineno, raw in enumerate(fh, 1):
        line = raw.rstrip("\n")
        in_single = False
        in_double = False
        escaped = False
        comment = None
        for i, ch in enumerate(line):
            if escaped:
                escaped = False
                continue
            if ch == "\\" and not in_single:
                escaped = True
                continue
            if ch == "'" and not in_double:
                in_single = not in_single
                continue
            if ch == '"' and not in_single:
                in_double = not in_double
                continue
            if ch == "#" and not in_single and not in_double:
                if i == 0 or line[i - 1].isspace():
                    comment = line[i:]
                    break
        if comment is not None and "'" in comment:
            bad_lines.append((lineno, comment))

if bad_lines:
    for lineno, text in bad_lines:
        print(f"line {lineno}: {text}", file=sys.stderr)
    sys.exit(1)
PY
then
    pass "8. omdroid-ai.sh contains no apostrophes inside comments"
else
    bad "8. apostrophe found inside a comment in omdroid-ai.sh"
fi

# 9. Shipped models.json matches catalogue schema and statuses.
if "$host_python" - "$models_json" <<'PY'
import json
import sys

with open(sys.argv[1], "r", encoding="utf-8") as fh:
    data = json.load(fh)

assert data.get("version") == 1, f"bad version: {data.get('version')}"
models = data.get("models")
assert isinstance(models, list) and len(models) == 2, f"unexpected models list: {models}"
required = {"id", "name", "arch", "weights_gib", "path", "status", "licence"}
by_path = {}
for m in models:
    assert required.issubset(m.keys()), f"missing keys in {m}"
    by_path[m["path"]] = m

assert by_path["Qwen3.5-2B-MLX-4bit"]["status"] == "expected"
assert by_path["Qwen3.5-9B-MLX-4bit"]["status"] == "verified-adreno840"
PY
then
    pass "9. models.json valid with Qwen3.5-2B (expected) and Qwen3.5-9B (verified-adreno840)"
else
    bad "9. models.json schema or entries invalid"
fi

# 10. qwen-demo-server.py image copy differs from original only by its one-line header.
if "$host_python" - "$proxy_orig" "$proxy_copy" "$work/qwen-demo-server.pyc" <<'PY'
import py_compile
import sys

orig_path, copy_path, cfile_path = sys.argv[1], sys.argv[2], sys.argv[3]
py_compile.compile(copy_path, cfile=cfile_path, doraise=True)
orig = open(orig_path, "r", encoding="utf-8").readlines()
copy = open(copy_path, "r", encoding="utf-8").readlines()
assert len(copy) == len(orig) + 1, f"line count diff: orig={len(orig)} copy={len(copy)}"
assert copy[0] == orig[0], "shebang mismatch"
assert copy[1].startswith("#") and "docs/omarchy/tech-demos/qwen/qwen-demo-server.py" in copy[1], f"bad header: {copy[1]!r}"
assert copy[2:] == orig[1:], "body differs from original"
PY
then
    pass "10. qwen-demo-server.py compiles and matches original except for one-line header"
else
    bad "10. qwen-demo-server.py differs from original or failed syntax check"
fi

# 11. Packager syntax and ai/ install block verification in a scratch staging dir.
if bash -n "$packager"; then
    stage_out="$(
        OVERLAY_DIR="$root/rootfs/overlay"
        WORK="$work/packager"
        mkdir -p "$WORK/stage/etc/phoshdroid"
        block="$(awk '/^# Headless TensorFold session tree/ { on = 1 } on { print } on && /^fi$/ { exit }' "$packager")"
        [ -n "$block" ] || exit 1
        eval "$block"
    )"
    stage_ai="$work/packager/stage/etc/phoshdroid/ai"
    if [ -x "$stage_ai/omdroid-ai.sh" ] &&
       [ -x "$stage_ai/qwen-demo-server.py" ] &&
       [ -x "$stage_ai/bin/vulkan_tf" ] &&
       [ -f "$stage_ai/bin/README.md" ] &&
       [ -f "$stage_ai/models.json" ] &&
       printf '%s\n' "$stage_out" | grep -qF "Installed /etc/phoshdroid/ai:" &&
       printf '%s\n' "$stage_out" | grep -qF "omdroid-ai.sh"; then
        pass "11. package-omarchy-rootfs.sh passes bash -n and installs /etc/phoshdroid/ai with executable omdroid-ai.sh and bin/vulkan_tf"
    else
        bad "11. packager ai/ staging check failed (out=[$stage_out])"
    fi
else
    bad "11. bash -n failed on $packager"
fi

# 12. Bundled vulkan_tf binary is present, executable, >10 MB, and begins with ELF magic.
bundled_tf="$ai_dir/bin/vulkan_tf"
bundled_readme="$ai_dir/bin/README.md"
if "$host_python" - "$bundled_tf" "$bundled_readme" <<'PY'
import os
import sys

bin_path, readme_path = sys.argv[1], sys.argv[2]
assert os.path.isfile(bin_path), f"missing {bin_path}"
assert os.access(bin_path, os.X_OK), f"not executable: {bin_path}"
size = os.path.getsize(bin_path)
assert size > 10 * 1024 * 1024, f"too small: {size} bytes"
with open(bin_path, "rb") as fh:
    magic = fh.read(4)
assert magic == b"\x7fELF", f"bad magic: {magic!r}"
assert os.path.isfile(readme_path), f"missing {readme_path}"
readme = open(readme_path, "r", encoding="utf-8").read()
assert "Apache-2.0" in readme, "README missing Apache-2.0 provenance"
PY
then
    pass "12. bundled ai/bin/vulkan_tf is present, executable, >10 MB, ELF magic valid, with Apache-2.0 README"
else
    bad "12. bundled ai/bin/vulkan_tf binary or README check failed"
fi

# 13. Page JavaScript (as Python renders it) parses under node --check.
# The page lives inside a Python triple-quoted string, so a JS escape is parsed by Python
# first. Validate the page Python actually renders, not the raw source file.
if command -v node >/dev/null 2>&1; then
    RENDERED="$work/rendered-page.js"
    if "$host_python" - "$proxy_copy" "$RENDERED" <<'PY'
import importlib.util, re, sys
spec = importlib.util.spec_from_file_location("qds", sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
match = re.search(r"<script>([\s\S]*?)</script>", module.PAGE)
if not match:
    sys.exit("no <script> in the page")
open(sys.argv[2], "w", encoding="utf-8").write(match.group(1))
PY
    then
        if node --check "$RENDERED" >/dev/null 2>&1; then
            pass "13. page JavaScript (as Python renders it) parses"
        else
            bad "13. page JavaScript fails to parse as rendered - check JS escapes inside the Python string"
        fi
    else
        bad "13. could not render the page from qwen-demo-server.py"
    fi
else
    echo "SKIP 13. page JavaScript parse check (node not installed)"
fi

# 14. Rendered page has zero login/password/token UI and zero innerHTML usage.
if "$host_python" - "$proxy_copy" <<'PY'
import importlib.util, re, sys

path = sys.argv[1]
src = open(path, "r", encoding="utf-8").read()
assert "@import" not in src, "external @import found in server source"
assert "https://" not in src, "remote https URL found in server source"

spec = importlib.util.spec_from_file_location("qds", path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
page = module.PAGE

forbidden = [
    ("password", r"password"),
    ("login", r"login"),
    ("sign in", r"sign\s+in"),
    ("auth token", r"auth\s+token"),
    ("api key", r"api\s+key"),
    ("innerHTML", r"innerHTML"),
]
for label, pat in forbidden:
    m = re.search(pat, page, re.IGNORECASE)
    assert m is None, f"forbidden UI token {label!r} matched {m.group(0)!r}"
PY
then
    pass "14. rendered page contains no login/password/auth-token/api-key UI or innerHTML"
else
    bad "14. rendered page failed no-auth / safe-DOM check"
fi

# 15. Chat-store round trip and offline HTTP CRUD with HOME in a temp dir and no engine.
if HOME="$work/store-home" "$host_python" - "$proxy_copy" "$models_json" <<'PY'
import importlib.util, json, os, socket, sys, threading, urllib.error, urllib.request
from http.server import ThreadingHTTPServer

proxy_path, models_path = sys.argv[1], sys.argv[2]
home = os.environ["HOME"]
os.makedirs(os.path.join(home, "models", "Qwen3.5-9B-MLX-4bit"), exist_ok=True)

spec = importlib.util.spec_from_file_location("qds_store", proxy_path)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)

store = mod.ChatStore()
expected_dir = os.path.join(home, ".local", "share", "tensorfold", "chats")
assert store.root == expected_dir, f"unexpected store root: {store.root}"

# Direct store round trip: create, list, append (user, assistant, tool), update, delete.
c1 = store.create(title="First chat")
c2 = store.create(title="Second chat", system="be brief", temperature=0.4, max_tokens=128, seed=7)
assert os.path.isfile(os.path.join(expected_dir, c1["id"] + ".json"))
assert os.path.isfile(os.path.join(expected_dir, c2["id"] + ".json"))
assert not any(n.startswith(".tmp-") for n in os.listdir(expected_dir)), "leftover temp file"

listed = store.list_chats()
assert len(listed) == 2 and {x["id"] for x in listed} == {c1["id"], c2["id"]}
for entry in listed:
    assert {"id", "title", "updated"}.issubset(entry.keys())

store.append_message(c1["id"], "user", "hello", auto_title=False)
store.append_message(c1["id"], "assistant", "hi there", truncated=False, stats={"tokens": 2})
for st in ("ok", "error", "denied", "stopped"):
    store.append_message(c1["id"], "tool", command="uname -a", output="Linux", status=st)

try:
    store.append_message(c1["id"], "tool", command="bad", output="", status="unknown")
    raise AssertionError("expected ValueError for invalid tool status")
except ValueError:
    pass

# Fresh store instance must see persisted JSON with message types intact.
reloaded = mod.ChatStore().get(c1["id"])
assert reloaded["title"] == "First chat"
assert len(reloaded["messages"]) == 6
assert reloaded["messages"][0]["type"] == "user"
assert reloaded["messages"][1]["type"] == "assistant"
assert reloaded["messages"][2]["type"] == "tool"
assert reloaded["messages"][2]["command"] == "uname -a"
assert reloaded["messages"][2]["output"] == "Linux"
assert [m["status"] for m in reloaded["messages"][2:]] == ["ok", "error", "denied", "stopped"]

# Path traversal IDs rejected.
for bad_id in ("../escape", "a/b", ".hidden", ""):
    try:
        store.get(bad_id)
        raise AssertionError(f"expected ValueError for {bad_id!r}")
    except ValueError:
        pass

assert store.delete(c2["id"]) is True
assert not os.path.exists(os.path.join(expected_dir, c2["id"] + ".json"))
assert len(store.list_chats()) == 1

# Find an unused closed port so the engine is guaranteed offline.
s = socket.socket()
s.bind(("127.0.0.1", 0))
closed_port = s.getsockname()[1]
s.close()

class OfflineHandler(mod.Handler):
    engine = f"http://127.0.0.1:{closed_port}"
    store = mod.ChatStore()
    models_json_path = models_path

    def log_message(self, fmt, *args):
        pass

srv = ThreadingHTTPServer(("127.0.0.1", 0), OfflineHandler)
port = srv.server_address[1]
t = threading.Thread(target=srv.serve_forever, daemon=True)
t.start()

def req(method, path, payload=None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"content-type": "application/json"} if data is not None else {}
    r = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(r, timeout=5) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read().decode("utf-8"))

try:
    code, st = req("GET", "/api/status")
    assert code == 503 and "error" in st

    code, models_res = req("GET", "/api/models")
    assert code == 200 and models_res["engine_up"] is False
    by_id = {m["id"]: m for m in models_res["models"]}
    assert by_id["qwen35-9b-mlx4"]["installed"] is True
    assert by_id["qwen35-2b-mlx4"]["installed"] is False

    code, created = req("POST", "/api/chats", {"title": "Offline chat", "temperature": 0.3, "max_tokens": 512})
    assert code == 201 and created["title"] == "Offline chat" and created["max_tokens"] == 512

    code, chat_list = req("GET", "/api/chats")
    assert code == 200 and len(chat_list["chats"]) == 2

    code, patched = req("PATCH", f"/api/chats/{created['id']}", {"title": "Renamed offline", "system": "sys prompt"})
    assert code == 200 and patched["title"] == "Renamed offline" and patched["system"] == "sys prompt"

    code, fetched = req("GET", f"/api/chats/{created['id']}")
    assert code == 200 and fetched["title"] == "Renamed offline" and fetched["system"] == "sys prompt"

    code, deleted = req("DELETE", f"/api/chats/{created['id']}")
    assert code == 200 and deleted["deleted"] == created["id"]

    code, missing = req("GET", f"/api/chats/{created['id']}")
    assert code == 404

    # Confirm no shell execution endpoint exists.
    for exec_path in ("/api/exec", "/api/run", "/api/tool", "/api/shell"):
        code, _ = req("POST", exec_path, {"command": "echo hi"})
        assert code == 404, f"unexpected endpoint {exec_path} returned {code}"
finally:
    srv.shutdown()
    srv.server_close()
PY
then
    pass "15. chat-store round trip and offline HTTP CRUD pass with HOME in temp dir"
else
    bad "15. chat-store round trip or offline HTTP CRUD check failed"
fi

# 16. Functional streaming, persistence, edit/regenerate, and abort-truncation test against stub engine.
if HOME="$work/stream-home" "$host_python" - "$proxy_copy" "$models_json" <<'PY'
import http.client, importlib.util, json, os, sys, threading, time, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

proxy_path, models_path = sys.argv[1], sys.argv[2]
home = os.environ["HOME"]
os.makedirs(os.path.join(home, "models", "Qwen3.5-9B-MLX-4bit"), exist_ok=True)

spec = importlib.util.spec_from_file_location("qds_stream", proxy_path)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)

recorded_requests = []

class StubEngine(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass

    def do_GET(self):
        if self.path == "/v1/models":
            body = json.dumps({
                "object": "list",
                "data": [{"id": "stub-qwen", "context_length": 2048}],
            }).encode("utf-8")
            self.send_response(200)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        else:
            self.send_response(404)
            self.end_headers()

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self.send_response(404)
            self.end_headers()
            return
        length = int(self.headers.get("content-length") or 0)
        req_body = json.loads(self.rfile.read(length).decode("utf-8"))
        recorded_requests.append(req_body)

        if not req_body.get("stream"):
            reply = {
                "id": "stub",
                "choices": [{"index": 0, "message": {"role": "assistant", "content": "sync answer"}}],
                "usage": {"completion_tokens": 2},
                "tokens_per_sec": 12.5,
            }
            body = json.dumps(reply).encode("utf-8")
            self.send_response(200)
            self.send_header("content-type", "application/json")
            self.send_header("content-length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        last_user = ""
        for m in reversed(req_body.get("messages") or []):
            if m.get("role") == "user":
                last_user = m.get("content") or ""
                break

        if last_user == "long-stream":
            pieces = [f"part{i} " for i in range(1, 13)]
            delay = 0.06
        elif last_user == "edited first":
            pieces = ["edited ", "reply"]
            delay = 0.02
        else:
            pieces = ["Hel", "lo ", "from ", "stub", "!"]
            delay = 0.05

        self.send_response(200)
        self.send_header("content-type", "text/event-stream; charset=utf-8")
        self.send_header("connection", "close")
        self.end_headers()
        try:
            for idx, piece in enumerate(pieces):
                if idx > 0:
                    time.sleep(delay)
                frame = json.dumps({"choices": [{"delta": {"content": piece}}]})
                self.wfile.write(("data: " + frame + "\n\n").encode("utf-8"))
                self.wfile.flush()
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, OSError):
            pass

stub_srv = ThreadingHTTPServer(("127.0.0.1", 0), StubEngine)
stub_port = stub_srv.server_address[1]
threading.Thread(target=stub_srv.serve_forever, daemon=True).start()

class TestProxyHandler(mod.Handler):
    engine = f"http://127.0.0.1:{stub_port}"
    store = mod.ChatStore()
    models_json_path = models_path

    def log_message(self, fmt, *args):
        pass

proxy_srv = ThreadingHTTPServer(("127.0.0.1", 0), TestProxyHandler)
proxy_port = proxy_srv.server_address[1]
threading.Thread(target=proxy_srv.serve_forever, daemon=True).start()

def get_json(path):
    with urllib.request.urlopen(f"http://127.0.0.1:{proxy_port}{path}", timeout=5) as r:
        return r.status, json.loads(r.read().decode("utf-8"))

def post_json(path, payload):
    data = json.dumps(payload).encode("utf-8")
    r = urllib.request.Request(
        f"http://127.0.0.1:{proxy_port}{path}",
        data=data,
        headers={"content-type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(r, timeout=5) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))

try:
    # 1. /api/status shape unchanged
    code, status = get_json("/api/status")
    assert code == 200 and status == {"model": "stub-qwen"}, f"bad status: {status}"

    # 2. /api/models reports context_length from running engine
    code, models_info = get_json("/api/models")
    assert code == 200 and models_info["engine_up"] is True and models_info["context_length"] == 2048

    # 3. Non-streaming /api/chat still works
    code, sync_res = post_json("/api/chat", {"prompt": "ping"})
    assert code == 200 and sync_res["answer"] == "sync answer"
    assert sync_res["completion_tokens"] == 2 and sync_res["tokens_per_sec"] == 12.5

    # 4. Streaming arrives incrementally and persists chat + assistant message + params
    conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=10)
    stream_body = json.dumps({
        "prompt": "say hello",
        "system": "You are concise.",
        "temperature": 0.7,
        "max_tokens": 128,
        "seed": 42,
        "model": "qwen35-9b-mlx4",
    })
    conn.request("POST", "/api/chat/stream", body=stream_body, headers={"content-type": "application/json"})
    resp = conn.getresponse()
    assert resp.status == 200
    chat_id = resp.getheader("x-chat-id")
    assert chat_id, "missing x-chat-id header"

    arrived_times = []
    chunks = []
    while True:
        raw = resp.fp.readline()
        if not raw:
            break
        line = raw.decode("utf-8").strip()
        if not line.startswith("data: "):
            continue
        data = line[6:].strip()
        if data == "[DONE]":
            break
        parsed = json.loads(data)
        piece = parsed["choices"][0]["delta"].get("content", "")
        if piece:
            arrived_times.append(time.monotonic())
            chunks.append(piece)
    conn.close()

    assert "".join(chunks) == "Hello from stub!", f"unexpected stream: {chunks}"
    assert len(arrived_times) == 5
    span = arrived_times[-1] - arrived_times[0]
    assert span >= 0.14, f"stream looked buffered, total span only {span:.3f}s"

    # Verify engine received system prompt, params, seed, and model
    last_req = recorded_requests[-1]
    assert last_req["model"] == "qwen35-9b-mlx4"
    assert last_req["temperature"] == 0.7
    assert last_req["max_tokens"] == 128
    assert last_req["seed"] == 42
    assert last_req["messages"][0] == {"role": "system", "content": "You are concise."}
    assert last_req["messages"][1] == {"role": "user", "content": "say hello"}

    # Verify persisted chat JSON on disk
    chat_file = os.path.join(home, ".local", "share", "tensorfold", "chats", chat_id + ".json")
    assert os.path.isfile(chat_file), "chat file not created"
    code, chat_obj = get_json(f"/api/chats/{chat_id}")
    assert code == 200
    assert len(chat_obj["messages"]) == 2
    assert chat_obj["messages"][0]["type"] == "user" and chat_obj["messages"][0]["content"] == "say hello"
    assert chat_obj["messages"][1]["type"] == "assistant"
    assert chat_obj["messages"][1]["content"] == "Hello from stub!"
    assert chat_obj["messages"][1]["truncated"] is False
    assert chat_obj["messages"][1]["stats"]["tokens"] == 5

    # 5. Regenerate replaces the last assistant message rather than duplicating user turn
    conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=10)
    conn.request("POST", "/api/chat/stream", body=json.dumps({"chat_id": chat_id, "regenerate": True}),
                 headers={"content-type": "application/json"})
    resp = conn.getresponse()
    assert resp.status == 200
    resp.read()
    conn.close()
    _, after_regen = get_json(f"/api/chats/{chat_id}")
    assert len(after_regen["messages"]) == 2

    # 6. Edit-and-resend truncates from edit_index onward
    conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=10)
    conn.request("POST", "/api/chat/stream", body=json.dumps({"chat_id": chat_id, "prompt": "edited first", "edit_index": 0}),
                 headers={"content-type": "application/json"})
    resp = conn.getresponse()
    assert resp.status == 200
    resp.read()
    conn.close()
    _, after_edit = get_json(f"/api/chats/{chat_id}")
    assert len(after_edit["messages"]) == 2
    assert after_edit["messages"][0]["content"] == "edited first"
    assert after_edit["messages"][1]["content"] == "edited reply"

    # 7. Client abort mid-stream persists partial answer marked truncated=True
    _, abort_chat = post_json("/api/chats", {"title": "Abort test"})
    abort_id = abort_chat["id"]
    conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=10)
    conn.request("POST", "/api/chat/stream", body=json.dumps({"chat_id": abort_id, "prompt": "long-stream"}),
                 headers={"content-type": "application/json"})
    resp = conn.getresponse()
    assert resp.status == 200
    got_pieces = []
    while len(got_pieces) < 3:
        raw = resp.fp.readline()
        if not raw:
            break
        line = raw.decode("utf-8").strip()
        if line.startswith("data: "):
            parsed = json.loads(line[6:].strip())
            piece = parsed["choices"][0]["delta"].get("content", "")
            if piece:
                got_pieces.append(piece)
    # Abort by closing both response and connection so the OS TCP socket actually closes.
    resp.close()
    conn.close()
    assert len(got_pieces) == 3

    # Wait briefly for proxy thread to observe disconnect and flush truncated record.
    persisted = None
    deadline = time.monotonic() + 3.0
    while time.monotonic() < deadline:
        _, cur = get_json(f"/api/chats/{abort_id}")
        if len(cur["messages"]) >= 2:
            persisted = cur
            break
        time.sleep(0.05)

    assert persisted is not None, "aborted partial assistant reply was not persisted"
    assert persisted["messages"][0]["type"] == "user"
    asst = persisted["messages"][1]
    assert asst["type"] == "assistant"
    assert asst["truncated"] is True, f"expected truncated=True, got {asst}"
    full_12 = "".join(f"part{i} " for i in range(1, 13))
    assert asst["content"].startswith("part1 part2 part3 "), f"partial answer lost chunks: {asst['content']!r}"
    assert len(asst["content"]) < len(full_12), f"expected partial answer, got full text: {asst['content']!r}"
finally:
    proxy_srv.shutdown()
    proxy_srv.server_close()
    stub_srv.shutdown()
    stub_srv.server_close()
PY
then
    pass "16. functional stream test proves incremental SSE, persistence, edit/regenerate, and truncated abort capture"
else
    bad "16. functional streaming and persistence test failed"
fi

# 17. Rendered markdown renderer handles markdown features safely without HTML injection.
if command -v node >/dev/null 2>&1; then
    if "$host_python" - "$proxy_copy" "$work/md-test.mjs" <<'PY'
import importlib.util, re, sys

spec = importlib.util.spec_from_file_location("qds_md", sys.argv[1])
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)
m = re.search(r"<script>([\s\S]*?)</script>", mod.PAGE)
assert m, "missing script"
js = m.group(1)

# Extract pure helper functions from the rendered script and exercise them in a minimal mock DOM.
start = js.index("function isSafeUrl(")
end = js.index("function formatShortTime(")
md_funcs = js[start:end]
exp_start = js.index("function buildMarkdownExport(")
exp_end = js.index("exportMdBtn.addEventListener(")
exp_func = js[exp_start:exp_end]

harness = """
function makeNode(tag) {
  return {
    tag,
    className: '',
    textContent: '',
    href: '',
    target: '',
    rel: '',
    type: '',
    children: [],
    listeners: {},
    appendChild(child) {
      if (child && child.tag === '#fragment') {
        this.children.push(...child.children);
      } else {
        this.children.push(child);
      }
      return child;
    },
    addEventListener(ev, fn) { this.listeners[ev] = fn; }
  };
}
const document = {
  createElement: (tag) => makeNode(tag.toLowerCase()),
  createTextNode: (text) => ({ tag: '#text', textContent: String(text) }),
  createDocumentFragment: () => makeNode('#fragment')
};
function copyText() {}
function formatStatsText() { return ''; }
""" + md_funcs + "\n" + exp_func + """

function collect(node, pred, out = []) {
  if (!node) return out;
  if (pred(node)) out.push(node);
  for (const c of (node.children || [])) collect(c, pred, out);
  return out;
}
function fullText(node) {
  if (!node) return '';
  if (node.tag === '#text') return node.textContent;
  if (node.children && node.children.length) return node.children.map(fullText).join('');
  return node.textContent || '';
}

const sample = [
  '# Heading One',
  '',
  'A **bold** and *italic* and `inline_code` line with [safe](http://127.0.0.1:8081) and [bad](javascript:alert(1)).',
  '',
  '---',
  '',
  '- bullet one',
  '- bullet two',
  '',
  '1. first',
  '2. second',
  '',
  '```python',
  'print("<script>alert(1)</script>")',
  '```',
  '',
  '<script>alert(1)</script><img src=x onerror=alert(1)>'
].join('\\n');

const frag = renderMarkdown(sample);
const h1s = collect(frag, n => n.tag === 'h1');
if (h1s.length !== 1 || fullText(h1s[0]) !== 'Heading One') throw new Error('h1 failed');
if (collect(frag, n => n.tag === 'strong').length !== 1) throw new Error('strong failed');
if (collect(frag, n => n.tag === 'em').length !== 1) throw new Error('em failed');
if (collect(frag, n => n.tag === 'hr').length !== 1) throw new Error('hr failed');
if (collect(frag, n => n.tag === 'ul').length !== 1) throw new Error('ul failed');
if (collect(frag, n => n.tag === 'ol').length !== 1) throw new Error('ol failed');
const links = collect(frag, n => n.tag === 'a');
if (links.length !== 1 || links[0].href !== 'http://127.0.0.1:8081') throw new Error('link sanitize failed');
const copyBtns = collect(frag, n => n.tag === 'button' && n.className === 'code-copy');
if (copyBtns.length !== 1) throw new Error('code copy button missing');
if (collect(frag, n => n.tag === 'script' || n.tag === 'img').length !== 0) throw new Error('HTML injection occurred');
const allText = fullText(frag);
if (!allText.includes('<script>alert(1)</script>')) throw new Error('raw HTML should be rendered as literal text');

const mdOut = buildMarkdownExport({
  title: 'Demo',
  temperature: 0,
  max_tokens: 256,
  seed: null,
  system: 'be brief',
  messages: [
    { type: 'user', content: 'hi' },
    { type: 'tool', command: 'ls', output: 'a.txt', status: 'ok' },
    { type: 'assistant', content: 'done', truncated: false }
  ]
});
if (!mdOut.includes('## User') || !mdOut.includes('## Tool (ok)') || !mdOut.includes('## Assistant')) {
  throw new Error('markdown export missing expected sections');
}
"""
open(sys.argv[2], "w", encoding="utf-8").write(harness)
PY
    then
        if node "$work/md-test.mjs"; then
            pass "17. markdown renderer and export pass safely with zero HTML injection"
        else
            bad "17. markdown renderer functional test failed"
        fi
    else
        bad "17. failed to build markdown test harness"
    fi
else
    echo "SKIP 17. markdown renderer functional check (node not installed)"
fi

# 14. OMDROID_GPU handling: software drops VK_ICD_FILENAMES; kgsl honours an existing value
#     or falls back to freedreno; unsupported values fail cleanly without starting processes.
make_sandbox "gpu-software" 1
mkdir -p "$work/gpu-software/home/models/Qwen3.5-9B-MLX-4bit"
run_case "gpu-software" \
    OMDROID_GPU=software \
    VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json
rc_gs=$?
gs_set="$(grep '^VK_ICD_FILENAMES_SET=' "$work/gpu-software/rec/engine.env" 2>/dev/null || true)"

make_sandbox "gpu-custom-icd" 1
mkdir -p "$work/gpu-custom-icd/home/models/Qwen3.5-9B-MLX-4bit"
run_case "gpu-custom-icd" \
    OMDROID_GPU=kgsl \
    VK_ICD_FILENAMES=/custom/turnip_icd.json
rc_gc=$?
gc_val="$(grep '^VK_ICD_FILENAMES=' "$work/gpu-custom-icd/rec/engine.env" 2>/dev/null || true)"

make_sandbox "gpu-kgsl-default" 1
mkdir -p "$work/gpu-kgsl-default/home/models/Qwen3.5-9B-MLX-4bit"
run_case "gpu-kgsl-default" \
    OMDROID_GPU=kgsl
rc_gk=$?
gk_val="$(grep '^VK_ICD_FILENAMES=' "$work/gpu-kgsl-default/rec/engine.env" 2>/dev/null || true)"

make_sandbox "gpu-invalid" 1
mkdir -p "$work/gpu-invalid/home/models/Qwen3.5-9B-MLX-4bit"
run_case "gpu-invalid" \
    OMDROID_GPU=virgl
rc_gi=$?
err_gi="$(cat "$work/gpu-invalid/stderr")"
lines_gi="$(wc -l < "$work/gpu-invalid/stderr")"

if [ "$rc_gs" -eq 0 ] && [ "$gs_set" = "VK_ICD_FILENAMES_SET=" ] &&
   [ "$rc_gc" -eq 0 ] && [ "$gc_val" = "VK_ICD_FILENAMES=/custom/turnip_icd.json" ] &&
   [ "$rc_gk" -eq 0 ] && [ "$gk_val" = "VK_ICD_FILENAMES=/opt/omarchy-android/mesa/freedreno_icd.json" ] &&
   [ "$rc_gi" -ne 0 ] && [ "$lines_gi" -eq 1 ] && [ ! -s "$work/gpu-invalid/stdout" ] &&
   printf '%s\n' "$err_gi" | grep -qF "virgl" &&
   [ ! -e "$work/gpu-invalid/rec/proxy.calls" ] && [ ! -e "$work/gpu-invalid/rec/engine.args" ]; then
    pass "14. OMDROID_GPU honoured (software unsets VK_ICD_FILENAMES, kgsl preserves existing or defaults to freedreno, unknown fails cleanly)"
else
    bad "14. OMDROID_GPU check failed (sw rc=$rc_gs set=[$gs_set]; custom rc=$rc_gc val=[$gc_val]; kgsl rc=$rc_gk val=[$gk_val]; bad rc=$rc_gi lines=$lines_gi err=[$err_gi])"
fi

if [ "$fail" -eq 0 ]; then
    echo "VERDICT: PASS"
    exit 0
fi
echo "VERDICT: FAIL"
exit 1
