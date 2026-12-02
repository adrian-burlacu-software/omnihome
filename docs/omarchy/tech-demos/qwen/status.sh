#!/bin/bash
# Show whether TensorFold is running inside Omdroid, and how it is doing.
# Run in any guest terminal. Safe when nothing is running.
#
# Notes: /proc/net/tcp is not readable from the proot guest, so "is it up" is answered by the API
# itself. The process is matched by exact name (pgrep -x) because a -f pattern would also match the
# shell whose command line contains it.
set -u
PORT="${QWEN_ENGINE_PORT:-8080}"
UI_PORT="${QWEN_UI_PORT:-8081}"
MODEL="${QWEN_MODEL:-$HOME/models/Qwen3.5-9B-MLX-4bit}"

echo "== process"
PID="$(pgrep -x vulkan_tf | head -1)"
if [ -n "${PID:-}" ]; then
  echo "  running: pid $PID"
  ps -o etime= -p "$PID" 2>/dev/null | awk '{gsub(/^ +/,""); print "  uptime: "$0}'
  if [ -r "/proc/$PID/status" ]; then
    awk -F': *' '/VmRSS|VmHWM/ {printf "  %s: %.2f GiB\n", $1, $2/1048576}' "/proc/$PID/status"
  fi
  if [ -r "/proc/$PID/cmdline" ]; then
    tr '\0' ' ' < "/proc/$PID/cmdline" | cut -c1-140 | sed 's/^/  cmd: /'; echo
  fi
else
  echo "  not running (no vulkan_tf process)"
fi

echo "== engine api  http://127.0.0.1:$PORT/v1"
OUT="$(curl -s --max-time 6 "http://127.0.0.1:$PORT/v1/models" 2>/dev/null)"
if [ -n "$OUT" ]; then
  echo "  answering: ${OUT:0:200}"
else
  echo "  no answer"
fi

echo "== chat page  http://127.0.0.1:$UI_PORT"
CODE="$(curl -s -o /dev/null -w '%{http_code}' --max-time 6 "http://127.0.0.1:$UI_PORT/" 2>/dev/null)"
if [ "${CODE:-000}" = "200" ]; then
  echo "  up - open http://127.0.0.1:$UI_PORT in Brave"
else
  echo "  not serving (http=${CODE:-000})"
fi

echo "== model"
if [ -d "$MODEL" ]; then echo "  $(du -sh "$MODEL" 2>/dev/null | cut -f1) at $MODEL"; else echo "  missing: $MODEL"; fi

echo "== memory"
free -m 2>/dev/null | awk 'NR==1{print "  "$0} NR==2{printf "  total %.1f GiB  used %.1f GiB  available %.1f GiB\n", $2/1024, $3/1024, $7/1024}'

echo "== gpu temperature"
T="$(cat /sys/class/kgsl/kgsl-3d0/temp 2>/dev/null)"
if [ -n "${T:-}" ]; then
  echo "  kgsl: $((T/1000)) C"
else
  found=0
  for z in /sys/class/thermal/thermal_zone*; do
    [ -r "$z/type" ] || continue
    case "$(cat "$z/type" 2>/dev/null)" in
      *gpu*|*GPUSS*|*kgsl*)
        t="$(cat "$z/temp" 2>/dev/null)"; printf "  %s: %s C\n" "$(cat "$z/type")" "$((t/1000))"; found=1;;
    esac
  done
  [ "$found" = 0 ] && echo "  not readable from the guest"
fi
