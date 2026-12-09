#!/bin/bash
# Agent first load on the phone: engine cold starts, the base branch's scripts against this checkout's.
#
#   TABLET_SERIAL=<adb serial> agent-first-load-chain.sh [output dir]
#
# Arms, alternating, each followed by a first message and a greedy question with log-probabilities:
#   old   the base's scripts (BASE, default origin/main): every start prefills the prefix
#   new   this checkout's HEAD: the first start prefills and saves, later starts restore
#   np    optional (ENGINE_PRELOAD=<aarch64 .so>): new, with that library preloaded into the engine
# and then, in pairs: a turn after which the idle conversation is written, and the next message of that
# chat in a new session, which must find the conversation in the engine instead of prefilling it.
# Starts marked cold drop the page cache of the model and of the state files first.
#
# It only starts while the phone is free: screen off, no proot or llama-server of the app, no
# llama-server of any app, 5 GiB available. It waits WAIT_MAX seconds for that (default 2700) and then
# gives up. Nothing is written into the installed guest (its scripts, launch file and logs are hashed
# before and after), everything staged is removed at the end, and the chain waits for the thermal
# status it started with. The median table is printed last and written to <output dir>/summary.txt.
set -uo pipefail
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
N=${TABLET_SERIAL:?set TABLET_SERIAL to the adb serial of the phone}
command -v adb >/dev/null || { echo "adb is not on PATH; nothing was done" >&2; exit 2; }
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(git -C "$HERE" rev-parse --show-toplevel)
O=${1:-$(mktemp -d -t agent-first-load.XXXXXX)}
BASE=${BASE:-origin/main}
PKG=${OMDROID_PACKAGE:-com.phoshdroid.tensorfold}
APP=/data/user/0/$PKG
R=$APP/files/usr/var/lib/proot-distro/installed-rootfs/omarchy
WAIT_MAX=${WAIT_MAX:-2700}
GAP=${GAP:-45}
RUNS=${RUNS:-3}
mkdir -p "$O/tree" "$O/base"
git -C "$REPO" archive HEAD rootfs/overlay/etc/phoshdroid/ai docs/omarchy/tools/agent-engine-bench.py docs/omarchy/tools/agent-engine-bench.sh | tar x -C "$O/tree" || exit 1
git -C "$REPO" archive "$BASE" rootfs/overlay/etc/phoshdroid/ai | tar x -C "$O/base" || exit 1
BENCH=$O/tree/docs/omarchy/tools/agent-engine-bench.sh
log() { echo "$(date -u +%T) $*" | tee -a "$O/chain.log"; }
state() { adb -s "$N" get-state 2>/dev/null | tr -d '\r'; }
thermal() { adb -s "$N" shell 'dumpsys thermalservice | grep -m1 "Thermal Status" | tr -dc 0-9' < /dev/null 2>/dev/null | tr -d '\r'; }
caps() { adb -s "$N" shell 'cat /sys/devices/system/cpu/cpufreq/policy*/scaling_max_freq | tr "\n" " "' < /dev/null 2>/dev/null | tr -d '\r'; }
rs() { adb -s "$N" shell "run-as $PKG sh -s" 2>/dev/null | tr -d '\r'; }
free_reasons() {
    rs <<'EOF' | sort -u | tr '\n' ';'
for d in /proc/[0-9]*; do
    c=$(cat $d/comm 2>/dev/null) || continue
    case "$c" in libproot.so|llama-server) echo "app has $c" ;; esac
done
EOF
    local kb engines
    kb=$(adb -s "$N" shell 'grep MemAvailable /proc/meminfo' < /dev/null 2>/dev/null | tr -dc 0-9)
    [ "${kb:-0}" -ge $((5120 * 1024)) ] || printf '%s MiB free;' "$((${kb:-0} / 1024))"
    if adb -s "$N" shell 'dumpsys power | grep -c "mWakefulness=Awake"' < /dev/null 2>/dev/null | grep -q '^[1-9]'; then printf 'screen on;'; fi
    # The shell user sees every process: an engine of the desktop app counts as much as the Agent's.
    engines=$(adb -s "$N" shell 'ps -A -o NAME | grep -c llama-server' < /dev/null 2>/dev/null | tr -dc 0-9)
    [ "${engines:-0}" = 0 ] || printf 'a llama-server is running on the phone;'
}
guest_fingerprint() {
    rs <<EOF
sha256sum $R/etc/phoshdroid/ai/omdroid-ai.sh $R/etc/phoshdroid/ai/qwen-demo-server.py $R/home/omarchy/.config/omdroid/ai-engine | cut -c1-64
stat -c '%Y %s %n' $R/home/omarchy/.local/state/omdroid/ai.log $R/home/omarchy/.local/state/omdroid/ai-ui.log $R/home/omarchy/.local/state/omdroid/engine
ls -a $R/home/omarchy/.cache 2>/dev/null | wc -l
ls $APP/files/agent-state/chats | wc -l
EOF
}

STAGED=0
cleanup() {
    if [ "$STAGED" = 1 ]; then
        if [ "$(state)" = device ]; then
            log "clean: $(bash "$BENCH" clean 2>&1 | tail -1)"
        else
            log "LEFT BEHIND: the phone is unreachable; run '$BENCH clean' when it is back"
        fi
    fi
    log "CHAINDONE $(date -u +%FT%T)"
}
trap cleanup EXIT

waited=0
while :; do
    case "$N" in *._tcp|*:*) adb connect "$N" >/dev/null 2>&1 ;; esac
    if [ "$(state)" = device ]; then
        why=$(free_reasons)
        if [ -z "$why" ]; then break; fi
        [ $((waited % 600)) -eq 0 ] && log "phone not free: $why"
    else
        [ $((waited % 600)) -eq 0 ] && log "waiting for $N on adb"
    fi
    if [ "$waited" -ge "$WAIT_MAX" ]; then log "gave up after ${WAIT_MAX}s; nothing was staged"; exit 3; fi
    sleep 30; waited=$((waited + 30))
done
THERMAL0=$(thermal); CAPS0=$(caps)
log "start: thermal=$THERMAL0 caps=$CAPS0 head=$(git -C "$REPO" rev-parse --short HEAD) base=$(git -C "$REPO" rev-parse --short "$BASE")"
adb -s "$N" shell 'grep -E "MemAvailable|MemTotal" /proc/meminfo; df -k /data | tail -1' 2>/dev/null | tr -d '\r' | tee -a "$O/chain.log"
guest_fingerprint > "$O/guest-before.txt"

STAGED=1
bash "$BENCH" stage old "$O/base/rootfs/overlay/etc/phoshdroid/ai" 2>&1 | tail -1 | tee -a "$O/chain.log"
bash "$BENCH" stage new "$O/tree/rootfs/overlay/etc/phoshdroid/ai" 2>&1 | tail -1 | tee -a "$O/chain.log"
if [ -n "${ENGINE_PRELOAD:-}" ]; then
    bash "$BENCH" stage np "$O/tree/rootfs/overlay/etc/phoshdroid/ai" "$ENGINE_PRELOAD" 2>&1 | tail -2 | tee -a "$O/chain.log"
fi
run_no=0
one() {
    # one <label> [driver args]: rest, wait (bounded) until the phone is cool and free, run.
    local label=$1 rested=0 held=0 why; shift
    sleep "$GAP"
    while [ "$(thermal)" != "${THERMAL0:-0}" ] && [ "$rested" -lt 300 ]; do sleep 15; rested=$((rested + 15)); done
    why=$(free_reasons)
    while [ -n "$why" ] && [ "$held" -lt 1200 ]; do sleep 60; held=$((held + 60)); why=$(free_reasons); done
    if [ -n "$why" ] || [ "$(state)" != device ]; then log "SKIP $label $*: ${why:-unreachable}"; return 1; fi
    run_no=$((run_no + 1))
    log "run $run_no $label $* thermal=$(thermal) cooled_s=$rested"
    bash "$BENCH" run "$label" --max-tokens 16 "$@" > "$O/run-$run_no-$label.out" 2>&1
    log "run $run_no rc=$? thermal_after=$(thermal)"
}
one new --drop-cache                    # the start that prefills and saves
for _ in $(seq "$RUNS"); do
    one old --drop-cache
    one new --drop-cache
    one new
done
if [ -n "${ENGINE_PRELOAD:-}" ]; then
    one np --drop-cache                 # its engine is another file, so its key and its state are its own
    for _ in $(seq "$RUNS"); do one np --drop-cache; done
fi
# Last: a conversation on disk is what every later start of this stage loads instead of the prefix.
for _ in $(seq "$RUNS"); do
    one new --conversation save               # a long first message, then the idle slot is written
    one new --drop-cache --conversation continue   # a new engine, the same chat, its next message
done
for label in old new np; do
    bash "$BENCH" pull "$label" > "$O/results-$label.jsonl" 2>/dev/null
    log "pulled $label: $(wc -l < "$O/results-$label.jsonl") lines"
done
guest_fingerprint > "$O/guest-after.txt"
log "installed guest unchanged: $(cmp -s "$O/guest-before.txt" "$O/guest-after.txt" && echo yes || echo NO)"
cooled=0
while [ "$(state)" = device ] && [ "$(thermal)" -gt "${THERMAL0:-0}" ] 2>/dev/null && [ "$cooled" -lt 900 ]; do sleep 30; cooled=$((cooled + 30)); done
log "end: thermal=$(thermal) (started at ${THERMAL0:-?}, waited ${cooled}s) caps=$(caps) (started at $CAPS0)"
python3 "$HERE/agent-first-load-summary.py" "$O"/results-*.jsonl | tee "$O/summary.txt"
