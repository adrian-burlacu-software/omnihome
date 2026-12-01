#!/bin/bash
# Show Qwen3.5-9B serving from inside Omdroid; open Brave at the printed URL.
#
# Run this in a terminal inside Omdroid. The engine stays in the foreground so this window IS the
# demo: its log lines are the server running. The chat page is served on 8081 and proxies to the
# engine on 8080, so Brave (on the phone, same network namespace) needs no CORS or extra flags.
set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
MODEL="${QWEN_MODEL:-$HOME/models/Qwen3.5-9B-MLX-4bit}"
ENGINE_PORT="${QWEN_ENGINE_PORT:-8080}"
UI_PORT="${QWEN_UI_PORT:-8081}"
TF_BIN="$(command -v vulkan_tf || echo "$HOME/.local/bin/vulkan_tf")"

export PATH="/usr/local/bin:$HOME/.local/bin:$PATH"
export VK_ICD_FILENAMES="${VK_ICD_FILENAMES:-/opt/omarchy-android/mesa/freedreno_icd.json}"
export VULKAN_TF_PREFILL_CHUNK="${VULKAN_TF_PREFILL_CHUNK:-8}"
export VULKAN_TF_NO_VISION="${VULKAN_TF_NO_VISION:-1}"
export VULKAN_TF_NO_PACK="${VULKAN_TF_NO_PACK:-1}"

[ -x "$TF_BIN" ] || { echo "vulkan_tf not found"; exit 1; }
[ -d "$MODEL" ] || { echo "model not found: $MODEL"; exit 1; }

# Chat page first, so Brave has something to load while the weights upload.
python3 "$HERE/qwen-demo-server.py" --port "$UI_PORT" --engine "http://127.0.0.1:$ENGINE_PORT" \
  > "$HERE/demo-ui.log" 2>&1 &
UI_PID=$!
trap 'kill $UI_PID 2>/dev/null' EXIT INT TERM

echo "=============================================================="
echo " Qwen3.5-9B on the phone GPU (TensorFold, Vulkan)"
echo " Open in Brave:  http://127.0.0.1:$UI_PORT"
echo " Engine API:     http://127.0.0.1:$ENGINE_PORT/v1"
echo " Press Ctrl+C here to stop. This window shows the engine log."
echo "=============================================================="

exec "$TF_BIN" serve "$MODEL" --no-pack --max-context "${QWEN_MAX_CONTEXT:-2048}" \
  --host 127.0.0.1 --port "$ENGINE_PORT"
