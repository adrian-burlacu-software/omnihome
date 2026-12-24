#!/bin/bash
# Headless TensorFold session entry point.
# Runs as uid 1000 inside proot without a desktop stack.
# Starts the local chat proxy on 8081 and runs vulkan_tf serve on 8080, or, when the
# host wrote ~/.config/omdroid/ai-engine for a GGUF model, llama-server on the unix socket
# that file names (docs/omarchy/llamacpp-unix-socket.md).

set -u

export HOME="${HOME:-/home/omarchy}"
export USER="${USER:-omarchy}"
export LOGNAME="${LOGNAME:-omarchy}"
export LANG="${LANG:-C.UTF-8}"
export LC_ALL="${LC_ALL:-C.UTF-8}"

AI_BIN_DIR="/etc/phoshdroid/ai/bin"
# The key derivation, the prefix-state helpers and the model catalogue live beside this script. The
# guest always runs it by its absolute path (/etc/phoshdroid/ai/omdroid-ai.sh, ProotCommandBuilder),
# so this is that directory there; a checkout or a harness that runs a copy then reads its own tree
# instead of a directory that does not exist. A session that cannot resolve it keeps prefilling.
AI_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd)"
[ -n "${AI_DIR:-}" ] || AI_DIR="/etc/phoshdroid/ai"
export PATH="$AI_BIN_DIR:$HOME/.local/bin:/usr/local/bin:${PATH:-/usr/bin:/bin}"

# Prefix-state helpers: the key derivation lives in prefix_state_key.py, the migration after the
# key became content based and the shipped seed placement live in omdroid-prefix-state.sh. Both
# travel in the same overlay tree as this script, so a guest that has one has all three. A guest
# without them keeps prefilling; the engine start says so once, further down.
PREFIX_STATE_HELPERS="$AI_DIR/omdroid-prefix-state.sh"
if [ -r "$PREFIX_STATE_HELPERS" ]; then
    . "$PREFIX_STATE_HELPERS"
fi

# Fake root: /etc/phoshdroid/sudo is the client of the root broker, the second
# proot (-0) the host app starts next to this session (launch contract section 7).
# Relink it on every start, as the desktop session does, because an updated
# install only rewrites /etc/phoshdroid. chmod because the overlay sync only
# marks .sh and .py files executable and the client has no suffix. Nothing is
# linked when the client is absent, so a dangling sudo never appears on PATH.
if [ "${OMDROID_ATTACH:-0}" != 1 ] && [ -f /etc/phoshdroid/sudo ]; then
    chmod 755 /etc/phoshdroid/sudo 2>/dev/null
    mkdir -p /usr/local/bin 2>/dev/null
    ln -sfn /etc/phoshdroid/sudo /usr/local/bin/sudo 2>/dev/null ||
        echo "omdroid-ai: could not link /usr/local/bin/sudo; root commands are unavailable" >&2
fi

# Honour OMDROID_GPU from the host instead of silently overriding the Vulkan ICD.
# Software mode drops the KGSL ICD; kgsl or an unset value keeps any caller-supplied
# VK_ICD_FILENAMES and otherwise defaults to the bundled freedreno ICD.
case "${OMDROID_GPU:-}" in
    software)
        unset VK_ICD_FILENAMES
        ;;
    kgsl|"")
        export VK_ICD_FILENAMES="${VK_ICD_FILENAMES:-/opt/omarchy-android/mesa/freedreno_icd.json}"
        ;;
    *)
        echo "omdroid-ai: unsupported OMDROID_GPU value: $OMDROID_GPU (expected kgsl or software)" >&2
        exit 1
        ;;
esac
export VULKAN_TF_PREFILL_CHUNK=8
export VULKAN_TF_NO_VISION=1
export VULKAN_TF_NO_PACK=1

MODELS_DIR="$HOME/models"
MODEL_CONFIG="$HOME/.config/omdroid/ai-model"
DEFAULT_MODEL_9B="Qwen3.5-9B-MLX-4bit"
FALLBACK_MODEL_2B="Qwen3.5-2B-MLX-4bit"
PROXY_SCRIPT="/etc/phoshdroid/ai/qwen-demo-server.py"

# Backend. The host writes ENGINE_CONF only for a llama.cpp model and deletes it for a
# TensorFold one, so without the file everything below is the TensorFold path as it was.
# The file is read line by line, never sourced: backend=, port= (the TCP fallback port), env=GGML_MOE_*=value
# (nothing else is exported) and arg= (one llama-server argument per line, in order).
ENGINE_CONF="$HOME/.config/omdroid/ai-engine"
BACKEND="tensorfold"
ENGINE_PORT=${OMDROID_ENGINE_PORT:-8080}
LLAMA_ARGS=()
LLAMA_ENV=()
if [ -f "$ENGINE_CONF" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            ""|"#"*) ;;
            backend=*) BACKEND="${line#backend=}" ;;
            port=*) ENGINE_PORT="${line#port=}" ;;
            env=GGML_MOE_*=*)
                kv="${line#env=}"
                case "${kv%%=*}" in
                    *[!A-Z0-9_]*) echo "omdroid-ai: ignoring invalid key in $ENGINE_CONF: ${kv%%=*}" >&2 ;;
                    *) export "$kv"; LLAMA_ENV+=("$kv") ;;
                esac
                ;;
            arg=*) LLAMA_ARGS+=("${line#arg=}") ;;
            *) echo "omdroid-ai: ignoring unknown line in $ENGINE_CONF: $line" >&2 ;;
        esac
    done < "$ENGINE_CONF"
    if [ "$BACKEND" != "llamacpp" ]; then
        echo "omdroid-ai: unsupported backend in $ENGINE_CONF: $BACKEND (expected llamacpp)" >&2
        exit 1
    fi
    case "$ENGINE_PORT" in
        ""|*[!0-9]*)
            echo "omdroid-ai: invalid port in $ENGINE_CONF: $ENGINE_PORT" >&2
            exit 1
            ;;
    esac
fi

# Engine transport. llama-server listens on an AF_UNIX socket by default because loopback TCP to a
# server inside the guest hangs on the phone (docs/omarchy/llamacpp-unix-socket.md).
# OMDROID_AI_ENGINE_TRANSPORT=tcp is the explicit fallback for a desktop guest, where loopback is
# fine: the launch is rewritten to 127.0.0.1 on the port named in the launch file.
ENGINE_TRANSPORT="${OMDROID_AI_ENGINE_TRANSPORT:-unix}"
case "$ENGINE_TRANSPORT" in
    unix|tcp) ;;
    *)
        echo "omdroid-ai: unsupported OMDROID_AI_ENGINE_TRANSPORT: $ENGINE_TRANSPORT (expected unix or tcp)" >&2
        exit 1
        ;;
esac
ENGINE_SOCKET=""
ENGINE_CLIENT="http://127.0.0.1:$ENGINE_PORT"
ENGINE_DESC="127.0.0.1:$ENGINE_PORT"

if [ -f "$AI_BIN_DIR/vulkan_tf" ] && [ ! -x "$AI_BIN_DIR/vulkan_tf" ]; then
    chmod 755 "$AI_BIN_DIR/vulkan_tf" 2>/dev/null || true
fi

TF_BIN="$(command -v vulkan_tf 2>/dev/null || true)"
if [ -z "$TF_BIN" ] || [ ! -x "$TF_BIN" ]; then
    echo "omdroid-ai: engine binary not found: looked for vulkan_tf in $AI_BIN_DIR, $HOME/.local/bin and /usr/local/bin" >&2
    exit 1
fi

MODEL_CHOICE=""
MODEL_FROM_CONFIG=0
if [ -f "$MODEL_CONFIG" ]; then
    IFS= read -r raw_choice < "$MODEL_CONFIG" || true
    raw_choice="${raw_choice%$'\r'}"
    raw_choice="${raw_choice#"${raw_choice%%[![:space:]]*}"}"
    raw_choice="${raw_choice%"${raw_choice##*[![:space:]]}"}"
    if [ -n "$raw_choice" ]; then
        MODEL_CHOICE="$raw_choice"
        MODEL_FROM_CONFIG=1
    fi
fi

if [ "$MODEL_FROM_CONFIG" -eq 1 ]; then
    case "$MODEL_CHOICE" in
        */*|.|..)
            echo "omdroid-ai: invalid model name in $MODEL_CONFIG: $MODEL_CHOICE" >&2
            exit 1
            ;;
    esac
    MODEL_DIR="$MODELS_DIR/$MODEL_CHOICE"
    if [ ! -d "$MODEL_DIR" ]; then
        echo "omdroid-ai: model directory not found: $MODEL_DIR" >&2
        exit 1
    fi
else
    if [ -d "$MODELS_DIR/$DEFAULT_MODEL_9B" ]; then
        MODEL_CHOICE="$DEFAULT_MODEL_9B"
        MODEL_DIR="$MODELS_DIR/$DEFAULT_MODEL_9B"
    elif [ -d "$MODELS_DIR/$FALLBACK_MODEL_2B" ]; then
        MODEL_CHOICE="$FALLBACK_MODEL_2B"
        MODEL_DIR="$MODELS_DIR/$FALLBACK_MODEL_2B"
    else
        echo "omdroid-ai: model directory not found: $MODELS_DIR/$DEFAULT_MODEL_9B (fallback $MODELS_DIR/$FALLBACK_MODEL_2B also missing)" >&2
        exit 1
    fi
fi

LLAMA_BIN=""
if [ "$BACKEND" = "llamacpp" ]; then
    if [ -f "$AI_BIN_DIR/llama-server" ] && [ ! -x "$AI_BIN_DIR/llama-server" ]; then
        chmod 755 "$AI_BIN_DIR/llama-server" 2>/dev/null || true
    fi
    LLAMA_BIN="$(command -v llama-server 2>/dev/null || true)"
    if [ -z "$LLAMA_BIN" ] || [ ! -x "$LLAMA_BIN" ]; then
        echo "omdroid-ai: engine binary not found: looked for llama-server in $AI_BIN_DIR, $HOME/.local/bin and /usr/local/bin" >&2
        exit 1
    fi
    # The expert pager maps experts at 4 KiB boundaries and aborts at load on larger
    # pages. The app refuses first; this covers every other way in.
    page_size="$(getconf PAGESIZE 2>/dev/null || python3 -c "import os; print(os.sysconf(\"SC_PAGESIZE\"))" 2>/dev/null || true)"
    if [ "$page_size" != "4096" ]; then
        echo "omdroid-ai: refusing to start llama-server: the kernel page size is ${page_size:-unknown} bytes and the expert pager in this build only works with 4096-byte pages" >&2
        exit 1
    fi
    # -lm mmap -nr keeps the weights on the file mapping: without -nr the CPU repack
    # copies K-quant experts into RAM (an OOM for a model larger than RAM) and the
    # pager registers nothing. Refuse a launch file that lost either.
    has_nr=0
    has_mmap=0
    model_arg=""
    prev=""
    for a in "${LLAMA_ARGS[@]}"; do
        case "$a" in -nr|--no-repack) has_nr=1 ;; esac
        if [ "$prev" = "-lm" ] && [ "$a" = "mmap" ]; then has_mmap=1; fi
        if [ "$prev" = "-m" ]; then model_arg="$a"; fi
        prev="$a"
    done
    if [ "$has_nr" -ne 1 ] || [ "$has_mmap" -ne 1 ]; then
        echo "omdroid-ai: refusing to start llama-server without -lm mmap -nr in $ENGINE_CONF" >&2
        exit 1
    fi
    if [ -z "$model_arg" ] || [ ! -f "$model_arg" ]; then
        echo "omdroid-ai: GGUF not found: ${model_arg:-no -m argument in $ENGINE_CONF}" >&2
        exit 1
    fi
    # The socket path travels as the --host argument, which is where llama.cpp itself decides
    # between a TCP address and a unix socket. The proxy is pointed at the same place.
    engine_host=""
    has_port_arg=0
    prev=""
    for a in "${LLAMA_ARGS[@]}"; do
        [ "$prev" = "--host" ] && engine_host="$a"
        [ "$a" = "--port" ] && has_port_arg=1
        prev="$a"
    done
    if [ "$ENGINE_TRANSPORT" = "tcp" ]; then
        tcp_args=()
        skip_next=0
        for a in "${LLAMA_ARGS[@]}"; do
            if [ "$skip_next" -eq 1 ]; then skip_next=0; continue; fi
            case "$a" in
                --host|--port) skip_next=1 ;;
                *) tcp_args+=("$a") ;;
            esac
        done
        LLAMA_ARGS=("${tcp_args[@]}" --host 127.0.0.1 --port "$ENGINE_PORT")
    else
        case "$engine_host" in
            /*) ;;
            *)
                echo "omdroid-ai: --host in $ENGINE_CONF is not a unix socket path: ${engine_host:-missing} (set OMDROID_AI_ENGINE_TRANSPORT=tcp for loopback TCP)" >&2
                exit 1
                ;;
        esac
        if [ "$has_port_arg" -eq 1 ]; then
            echo "omdroid-ai: refusing --port in a unix socket launch ($ENGINE_CONF); set OMDROID_AI_ENGINE_TRANSPORT=tcp for loopback TCP" >&2
            exit 1
        fi
        ENGINE_SOCKET="$engine_host"
        ENGINE_CLIENT="unix:$ENGINE_SOCKET"
        ENGINE_DESC="unix:$ENGINE_SOCKET"
        # A socket file left by a killed session must not survive into this one.
        rm -f "$ENGINE_SOCKET"
    fi
fi

STATE_DIR="$HOME/.local/state/omdroid"
mkdir -p "$STATE_DIR"

# Resident engine control (docs/omarchy/llamacpp-backend.md, "Warm engine"). The proxy or host
# writes engine.release to free engine RAM; this script stops the engine (SIGTERM then SIGKILL)
# and waits, then relaunches on engine.want. engine.restart stops the engine, clears crash state,
# and relaunches. engine.status records the current lifecycle state and last exit code atomically.
ENGINE_CONTROL="$STATE_DIR/engine"
ENGINE_PID_FILE="$ENGINE_CONTROL/engine.pid"
ENGINE_WANT_FILE="$ENGINE_CONTROL/engine.want"
ENGINE_RELEASE_FILE="$ENGINE_CONTROL/engine.release"
ENGINE_RESTART_FILE="$ENGINE_CONTROL/engine.restart"
ENGINE_STATUS_FILE="$ENGINE_CONTROL/engine.status"
mkdir -p "$ENGINE_CONTROL"
rm -f "$ENGINE_PID_FILE" "$ENGINE_WANT_FILE" "$ENGINE_RELEASE_FILE" "$ENGINE_RESTART_FILE" "$ENGINE_STATUS_FILE"

read_nonneg_int() {
    local val="$1"
    local def="$2"
    case "$val" in
        ""|*[!0-9]*) echo "$def" ;;
        *) echo "$(( 10#$val ))" ;;
    esac
}

read_pos_int() {
    local val="$1"
    local def="$2"
    local parsed
    parsed="$(read_nonneg_int "$val" "$def")"
    if [ "$parsed" -gt 0 ]; then
        echo "$parsed"
    else
        echo "$def"
    fi
}

ENGINE_STOP_WAIT_S="$(read_pos_int "${OMDROID_AI_ENGINE_STOP_WAIT_S:-}" 5)"
ENGINE_MAX_CRASHES="$(read_pos_int "${OMDROID_AI_ENGINE_MAX_CRASHES:-}" 3)"
ENGINE_BACKOFF_BASE_S="$(read_nonneg_int "${OMDROID_AI_ENGINE_BACKOFF_BASE_S:-}" 2)"
ENGINE_BACKOFF_MAX_S="$(read_nonneg_int "${OMDROID_AI_ENGINE_BACKOFF_MAX_S:-}" 30)"
ENGINE_STABLE_RUN_S="$(read_pos_int "${OMDROID_AI_ENGINE_STABLE_RUN_S:-}" 60)"

pid_alive() {
    local pid="$1"
    [ -n "$pid" ] || return 1
    kill -0 "$pid" 2>/dev/null || return 1
    if [ -r "/proc/$pid/stat" ]; then
        local stat_line rest proc_state
        IFS= read -r stat_line < "/proc/$pid/stat" 2>/dev/null || return 1
        rest="${stat_line##*) }"
        proc_state="${rest%% *}"
        [ "$proc_state" != "Z" ] || return 1
    fi
    return 0
}

stop_pid_escalate() {
    local pid="$1"
    local wait_s="$2"
    local label="${3:-engine}"
    local ticks=$(( wait_s * 5 ))
    local i=0
    pid_alive "$pid" || return 0
    kill -TERM "$pid" 2>/dev/null || true
    while [ "$i" -lt "$ticks" ]; do
        pid_alive "$pid" || return 0
        if sleep 0.2 2>/dev/null; then
            i=$(( i + 1 ))
        else
            sleep 1
            i=$(( i + 5 ))
        fi
    done
    if pid_alive "$pid"; then
        echo "omdroid-ai: $label pid $pid ignored SIGTERM after ${wait_s}s; sending SIGKILL" >&2
        kill -KILL "$pid" 2>/dev/null || true
    fi
}

compute_backoff_s() {
    local crashes="$1"
    local base="$ENGINE_BACKOFF_BASE_S"
    local max="$ENGINE_BACKOFF_MAX_S"
    if [ "$base" -le 0 ] || [ "$max" -le 0 ]; then
        echo 0
        return
    fi
    local delay="$base"
    local step=1
    while [ "$step" -lt "$crashes" ] && [ "$delay" -lt "$max" ]; do
        delay=$(( delay * 2 ))
        step=$(( step + 1 ))
    done
    if [ "$delay" -gt "$max" ]; then
        delay="$max"
    fi
    echo "$delay"
}

write_engine_status() {
    local st="$1"
    local recoverable="$2"
    local rc="$3"
    local crashes="$4"
    local backoff="$5"
    local reason="$6"
    local pid="$7"
    local now tmp pid_json
    now="$(date +%s 2>/dev/null || echo 0)"
    tmp="$ENGINE_STATUS_FILE.tmp.$$"
    if [ -n "$pid" ]; then
        pid_json="$pid"
    else
        pid_json="null"
    fi
    if printf '{"state":"%s","recoverable":%s,"exit_code":%s,"crashes":%s,"max_crashes":%s,"backoff_s":%s,"pid":%s,"reason":"%s","updated_at":%s}\n' \
        "$st" "$recoverable" "$rc" "$crashes" "$ENGINE_MAX_CRASHES" "$backoff" "$pid_json" "$reason" "$now" > "$tmp" 2>/dev/null; then
        mv -f "$tmp" "$ENGINE_STATUS_FILE" 2>/dev/null || rm -f "$tmp" 2>/dev/null || true
    else
        rm -f "$tmp" 2>/dev/null || true
    fi
}

# Idle release, in seconds: OMDROID_AI_ENGINE_IDLE_TIMEOUT_S, else ~/.config/omdroid/ai-engine-idle,
# else 900 (fifteen minutes). 0 keeps the engine resident for the whole session.
ENGINE_IDLE_TIMEOUT="${OMDROID_AI_ENGINE_IDLE_TIMEOUT_S:-}"
if [ -z "$ENGINE_IDLE_TIMEOUT" ]; then
    ENGINE_IDLE_FILE="$HOME/.config/omdroid/ai-engine-idle"
    if [ -f "$ENGINE_IDLE_FILE" ]; then
        IFS= read -r ENGINE_IDLE_TIMEOUT < "$ENGINE_IDLE_FILE" || true
        ENGINE_IDLE_TIMEOUT="${ENGINE_IDLE_TIMEOUT%$'\r'}"
        ENGINE_IDLE_TIMEOUT="${ENGINE_IDLE_TIMEOUT#"${ENGINE_IDLE_TIMEOUT%%[![:space:]]*}"}"
        ENGINE_IDLE_TIMEOUT="${ENGINE_IDLE_TIMEOUT%"${ENGINE_IDLE_TIMEOUT##*[![:space:]]}"}"
    fi
fi
case "$ENGINE_IDLE_TIMEOUT" in
    ""|*[!0-9]*) ENGINE_IDLE_TIMEOUT=900 ;;
esac
UI_LOG="$STATE_DIR/ai-ui.log"
AI_LOG="$STATE_DIR/ai.log"

# Prefix state on disk (docs/omarchy/llamacpp-backend.md, "Prefix state"). A cold prefill costs about
# 90 ms per token and the agent system prompt is 982 tokens, so every engine start used to spend about
# 88 s recomputing the same KV state. llama-server can write a slot to a file and load it back: the
# proxy saves the prefix after the first warm-up and loads it on every later launch. The key says what
# a file belongs to (the model files, the engine binary and the launch), so a state is never offered
# to anything but what wrote it. Thread count, pinning and the socket are left out of the key: they do
# not change what a prefill computes, and a docked start must not throw the handheld state away.
ENGINE_KV_DIR=""
ENGINE_KV_KEY=""
if [ "$BACKEND" = "llamacpp" ]; then
    kv_dir="$HOME/.cache/omdroid/engine-kv"
    kv_from_launch=0
    kv_args=()
    prev=""
    skip_next=0
    for a in "${LLAMA_ARGS[@]}"; do
        if [ "$prev" = "--slot-save-path" ]; then kv_dir="${a%/}"; kv_from_launch=1; fi
        prev="$a"
        if [ "$skip_next" -eq 1 ]; then skip_next=0; continue; fi
        case "$a" in
            --host|--port|-t|--threads|-tb|--threads-batch|-C|--cpu-mask|-Cr|--cpu-range|--cpu-strict|--slot-save-path)
                skip_next=1 ;;
            *) kv_args+=("$a") ;;
        esac
    done
    if mkdir -p "$kv_dir" 2>/dev/null && [ -w "$kv_dir" ]; then
        kv_key=""
        if command -v python3 >/dev/null 2>&1; then
            kv_env_args=()
            for kv_env in "${LLAMA_ENV[@]}"; do kv_env_args+=(--env "$kv_env"); done
            kv_out="$(python3 "$AI_DIR/prefix_state_key.py" \
                --catalogue "$AI_DIR/models.json" \
                --model "$model_arg" \
                --bin "$LLAMA_BIN" \
                "${kv_env_args[@]}" \
                -- "${kv_args[@]}" 2>"$STATE_DIR/prefix-state.log" | tail -n 1)"
            case "$kv_out" in
                key=*) kv_key="${kv_out#key=}" ;;
            esac
        fi
        case "$kv_key" in
            *[!0-9a-f]*|"") kv_key="" ;;
        esac
        if [ "${#kv_key}" -eq 16 ]; then
            ENGINE_KV_DIR="$kv_dir"
            ENGINE_KV_KEY="$kv_key"
            [ "$kv_from_launch" -eq 1 ] || LLAMA_ARGS+=(--slot-save-path "$kv_dir/")
            echo "omdroid-ai: prefix state key=$kv_key" >&2
            if command -v prefix_state_migrate >/dev/null 2>&1; then
                prefix_state_migrate "$kv_dir" "$kv_key"
                kv_seed_parent="${model_arg%/*}"
                prefix_state_seed_link "$kv_dir" "$kv_key" "$HOME/.cache/omdroid/engine-kv-seed/${kv_seed_parent##*/}"
            else
                echo "omdroid-ai: prefix state helpers are missing ($PREFIX_STATE_HELPERS); saved states are neither migrated nor seeded" >&2
            fi
        fi
    fi
    if [ -z "$ENGINE_KV_DIR" ]; then
        echo "omdroid-ai: no prefix state directory ($kv_dir); every engine start prefills the system prompt" >&2
    fi
fi

# Keep Agent packages in a private environment. Arch marks its system Python as externally
# managed, so ensurepip against that interpreter fails even with the bundled offline wheel.
# venv uses that same wheel offline and leaves the packaged Python files unchanged. Retry a
# partial environment, and keep inference available if preparation fails.
PYTHON_ENV="$HOME/.local/share/omdroid/python"
if "$PYTHON_ENV/bin/python3" -m pip --version >/dev/null 2>&1 ||
    { python3 -m venv "$PYTHON_ENV" >> "$STATE_DIR/python-bootstrap.log" 2>&1 &&
      "$PYTHON_ENV/bin/python3" -m pip --version >/dev/null 2>&1; }; then
    export VIRTUAL_ENV="$PYTHON_ENV"
    export PATH="$PYTHON_ENV/bin:$PATH"
else
    echo "omdroid-ai: could not bootstrap pip; python package installs are unavailable (see $STATE_DIR/python-bootstrap.log)" >&2
fi

# The proxy also listens on a unix socket in the session runtime dir, the only transport a guest
# client can use on the phone; the TCP listener on 8081 stays for the desktop guest and the app.
PROXY_SOCKET="${XDG_RUNTIME_DIR:-/run/user/1000}/omdroid-proxy.sock"
PROXY_ARGS=(--port "${OMDROID_PROXY_PORT:-8081}" --engine "$ENGINE_CLIENT" --unix-socket "$PROXY_SOCKET")
# A host predating reconnectable runs has no independent run credential.
RUN_TOKEN="${XDG_RUNTIME_DIR:-/run/user/1000}/omdroid-run.token"
if [ -f "$RUN_TOKEN" ]; then
    PROXY_ARGS+=(--run-token-file "$RUN_TOKEN")
fi
if [ "$BACKEND" = "llamacpp" ]; then
    PROXY_ARGS+=(--engine-control "$ENGINE_CONTROL" --engine-idle-timeout "$ENGINE_IDLE_TIMEOUT")
    if [ -n "$ENGINE_KV_DIR" ]; then
        PROXY_ARGS+=(--engine-kv-dir "$ENGINE_KV_DIR" --engine-kv-key "$ENGINE_KV_KEY")
        # Seconds of quiet before the idle conversation is saved; unset leaves the proxy its default.
        case "${OMDROID_AI_CONVERSATION_IDLE_S:-}" in
            ""|*[!0-9]*) ;;
            *) PROXY_ARGS+=(--engine-conversation-idle "$OMDROID_AI_CONVERSATION_IDLE_S") ;;
        esac
    fi
fi
python3 "$PROXY_SCRIPT" "${PROXY_ARGS[@]}" > "$UI_LOG" 2>&1 &
PROXY_PID=$!

ENGINE_PID=""
TEE_PID=""
CONTROL_POLL_PID=""
ENGINE_NAME="vulkan_tf"
if [ "$BACKEND" = "llamacpp" ]; then
    ENGINE_NAME="llama-server"
fi

cleanup() {
    if [ -n "$CONTROL_POLL_PID" ]; then
        kill "$CONTROL_POLL_PID" 2>/dev/null || true
        wait "$CONTROL_POLL_PID" 2>/dev/null || true
        CONTROL_POLL_PID=""
    fi
    if [ -n "$ENGINE_PID" ]; then
        stop_pid_escalate "$ENGINE_PID" "$ENGINE_STOP_WAIT_S" "$ENGINE_NAME"
        wait "$ENGINE_PID" 2>/dev/null || true
        ENGINE_PID=""
    fi
    rm -f "$ENGINE_PID_FILE"
    if [ -n "$ENGINE_SOCKET" ]; then
        rm -f "$ENGINE_SOCKET"
    fi
    exec 4>&- 2>/dev/null || true
    if [ -n "$TEE_PID" ]; then
        wait "$TEE_PID" 2>/dev/null || true
        TEE_PID=""
    fi
    if [ -n "${PROXY_PID:-}" ]; then
        stop_pid_escalate "$PROXY_PID" "$ENGINE_STOP_WAIT_S" "proxy"
        wait "$PROXY_PID" 2>/dev/null || true
        PROXY_PID=""
    fi
}
trap cleanup EXIT
trap "exit 130" INT
trap "exit 143" TERM

wait_for_relaunch() {
    local capped="$1"
    local backoff_s="$2"
    local entered_at="$SECONDS"
    while :; do
        if ! pid_alive "$PROXY_PID"; then
            return 1
        fi
        if [ -f "$ENGINE_RELEASE_FILE" ]; then
            rm -f "$ENGINE_RELEASE_FILE" "$ENGINE_RESTART_FILE"
            CRASH_COUNT=0
            capped=0
            backoff_s=0
            write_engine_status "cold" "true" "$ENGINE_RC" "0" "0" "released" ""
            echo "omdroid-ai: release marker received while stopped; engine state reset to cold" >&4
            continue
        fi
        if [ -f "$ENGINE_RESTART_FILE" ]; then
            rm -f "$ENGINE_RESTART_FILE" "$ENGINE_WANT_FILE"
            CRASH_COUNT=0
            write_engine_status "restarting" "true" "$ENGINE_RC" "0" "0" "restart" ""
            echo "omdroid-ai: restart requested while stopped; clearing state and relaunching $ENGINE_NAME" >&4
            return 0
        fi
        if [ -f "$ENGINE_WANT_FILE" ]; then
            if [ "$capped" -eq 1 ]; then
                rm -f "$ENGINE_WANT_FILE"
                echo "omdroid-ai: ignoring engine.want after crash cap ($ENGINE_MAX_CRASHES); write engine.restart to retry" >&4
            else
                local elapsed=$(( SECONDS - entered_at ))
                if [ "$elapsed" -lt "$backoff_s" ]; then
                    local remain=$(( backoff_s - elapsed ))
                    echo "omdroid-ai: waiting ${remain}s backoff before relaunching $ENGINE_NAME" >&4
                    while [ "$(( SECONDS - entered_at ))" -lt "$backoff_s" ]; do
                        pid_alive "$PROXY_PID" || return 1
                        [ ! -f "$ENGINE_RELEASE_FILE" ] || break
                        [ ! -f "$ENGINE_RESTART_FILE" ] || break
                        sleep 0.2 2>/dev/null || sleep 1
                    done
                    if [ -f "$ENGINE_RELEASE_FILE" ] || [ -f "$ENGINE_RESTART_FILE" ]; then
                        continue
                    fi
                fi
                rm -f "$ENGINE_WANT_FILE"
                echo "omdroid-ai: a message needs the engine; relaunching $ENGINE_NAME" >&4
                return 0
            fi
        fi
        sleep 0.2 2>/dev/null || sleep 1
    done
}

# Tee engine output to ai.log while keeping cleanup traps active so the chat
# proxy stays alive across recoverable engine exits and stops when the session ends.
exec 3>&1
exec 4> >(tee "$AI_LOG" >&3 3>&-)
TEE_PID=$!
exec 3>&-

ENGINE_RC=0
CRASH_COUNT=0
if [ "$BACKEND" = "llamacpp" ]; then
    echo "omdroid-ai: llama-server for $MODEL_CHOICE on $ENGINE_DESC, pager pool ${GGML_MOE_POOL:-unset}, idle release ${ENGINE_IDLE_TIMEOUT}s" >&4
fi

# The engine is resident: started once here, kept across messages and chats, never restarted per
# request. Idle or memory-pressure release stops it with SIGTERM then SIGKILL and waits for
# engine.want. An unexpected non-zero exit keeps the proxy alive, records status, and relaunches
# on engine.want with bounded backoff until the consecutive crash cap is reached. engine.restart
# stops the engine, clears crash state, and relaunches.
while :; do
    if [ -f "$ENGINE_RELEASE_FILE" ]; then
        rm -f "$ENGINE_RELEASE_FILE" "$ENGINE_RESTART_FILE"
        CRASH_COUNT=0
        write_engine_status "cold" "true" "$ENGINE_RC" "0" "0" "released" ""
        echo "omdroid-ai: engine released before launch; waiting for the next message" >&4
        wait_for_relaunch 0 0 || break
        continue
    fi
    rm -f "$ENGINE_WANT_FILE" "$ENGINE_RESTART_FILE" "$ENGINE_PID_FILE"
    if [ -n "$ENGINE_SOCKET" ]; then
        rm -f "$ENGINE_SOCKET"
    fi
    LAUNCH_AT="$SECONDS"
    if [ "$BACKEND" = "llamacpp" ]; then
        (
            exec 4>&-
            exec "$LLAMA_BIN" "${LLAMA_ARGS[@]}"
        ) >&4 2>&1 &
    else
        (
            exec 4>&-
            exec "$TF_BIN" serve "$MODEL_DIR" \
                --no-pack \
                --max-context 2048 \
                --host 127.0.0.1 \
                --port "$ENGINE_PORT"
        ) >&4 2>&1 &
    fi
    ENGINE_PID=$!
    printf '%s\n' "$ENGINE_PID" > "$ENGINE_PID_FILE"
    write_engine_status "running" "true" "0" "$CRASH_COUNT" "0" "started" "$ENGINE_PID"
    (
        exec 4>&-
        while [ ! -f "$ENGINE_RELEASE_FILE" ] && [ ! -f "$ENGINE_RESTART_FILE" ]; do
            pid_alive "$ENGINE_PID" || exit 0
            sleep 0.2 2>/dev/null || sleep 1
        done
        stop_pid_escalate "$ENGINE_PID" "$ENGINE_STOP_WAIT_S" "$ENGINE_NAME"
    ) &
    CONTROL_POLL_PID=$!
    wait "$ENGINE_PID"
    ENGINE_RC=$?
    ENGINE_PID=""
    rm -f "$ENGINE_PID_FILE"
    if [ -n "$ENGINE_SOCKET" ]; then
        rm -f "$ENGINE_SOCKET"
    fi
    if [ -n "$CONTROL_POLL_PID" ]; then
        kill "$CONTROL_POLL_PID" 2>/dev/null || true
        wait "$CONTROL_POLL_PID" 2>/dev/null || true
        CONTROL_POLL_PID=""
    fi

    if [ -f "$ENGINE_RELEASE_FILE" ]; then
        rm -f "$ENGINE_RELEASE_FILE" "$ENGINE_RESTART_FILE"
        CRASH_COUNT=0
        write_engine_status "cold" "true" "$ENGINE_RC" "0" "0" "released" ""
        echo "omdroid-ai: engine released after ${ENGINE_IDLE_TIMEOUT}s without a message (exit $ENGINE_RC); waiting for the next one" >&4
        wait_for_relaunch 0 0 || break
        continue
    fi

    if [ -f "$ENGINE_RESTART_FILE" ]; then
        rm -f "$ENGINE_RESTART_FILE" "$ENGINE_WANT_FILE"
        CRASH_COUNT=0
        write_engine_status "restarting" "true" "$ENGINE_RC" "0" "0" "restart" ""
        echo "omdroid-ai: restart requested (exit $ENGINE_RC); clearing state and relaunching $ENGINE_NAME" >&4
        continue
    fi

    if [ "$ENGINE_RC" -eq 0 ]; then
        write_engine_status "stopped" "false" "0" "$CRASH_COUNT" "0" "clean_exit" ""
        break
    fi

    if [ "$ENGINE_RC" -eq 137 ]; then
        if [ "$BACKEND" = "llamacpp" ]; then
            echo "omdroid-ai: llama-server was killed (SIGKILL), most likely by the low-memory killer: lower pager.pool for this model in models.json or close other apps" >&2
        else
            echo "omdroid-ai: vulkan_tf was killed (SIGKILL), most likely by the low-memory killer: close other apps or choose a smaller model" >&2
        fi
    fi

    RUN_DURATION=$(( SECONDS - LAUNCH_AT ))
    if [ "$RUN_DURATION" -ge "$ENGINE_STABLE_RUN_S" ]; then
        CRASH_COUNT=0
    fi
    CRASH_COUNT=$(( CRASH_COUNT + 1 ))
    CRASH_REASON="exit"
    if [ "$ENGINE_RC" -eq 137 ]; then
        CRASH_REASON="sigkill_lmk"
    fi

    if [ "$CRASH_COUNT" -ge "$ENGINE_MAX_CRASHES" ]; then
        write_engine_status "failed" "false" "$ENGINE_RC" "$CRASH_COUNT" "0" "crash_limit" ""
        echo "omdroid-ai: $ENGINE_NAME crashed (exit $ENGINE_RC), crash $CRASH_COUNT/$ENGINE_MAX_CRASHES; cap reached, keeping proxy alive without auto-relaunch" >&4
        wait_for_relaunch 1 0 || break
    else
        BACKOFF_S="$(compute_backoff_s "$CRASH_COUNT")"
        write_engine_status "crashed" "true" "$ENGINE_RC" "$CRASH_COUNT" "$BACKOFF_S" "$CRASH_REASON" ""
        echo "omdroid-ai: $ENGINE_NAME exited unexpectedly (exit $ENGINE_RC, crash $CRASH_COUNT/$ENGINE_MAX_CRASHES); keeping proxy alive, waiting for engine.want (backoff ${BACKOFF_S}s)" >&4
        wait_for_relaunch 0 "$BACKOFF_S" || break
    fi
done
exec 4>&-
exit "$ENGINE_RC"
