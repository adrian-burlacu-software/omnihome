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

if [ "$fail" -eq 0 ]; then
    # The page lives inside a Python triple-quoted string, so a JS escape is parsed by Python
    # first. A `\n` written for JavaScript becomes a real newline in the served source and
    # kills the whole script (seen on device as "Uncaught SyntaxError"). Validate the page
    # Python actually renders, not the file that holds it.
    if command -v node >/dev/null 2>&1; then
        RENDERED=$(mktemp --suffix=.js)
        if python3 - "$RENDERED" <<'PY'
import importlib.util, re, sys
spec = importlib.util.spec_from_file_location(
    "qds", "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
match = re.search(r"<script>([\s\S]*?)</script>", module.PAGE)
if not match:
    sys.exit("no <script> in the page")
open(sys.argv[1], "w", encoding="utf-8").write(match.group(1))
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
        rm -f "$RENDERED"
    else
        echo "SKIP 13. page JavaScript parse check (node not installed)"
    fi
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
