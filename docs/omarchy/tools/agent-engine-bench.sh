#!/bin/bash
# agent-engine-bench.sh stage <label> <ai dir> [engine preload.so] | run <label> [driver args] | pull <label> | clean
#
# Times a cold start of the Agent engine on the test device with agent-engine-bench.py: the real
# session script, proxy, llama-server and model, under the same proot arguments and environment the
# app uses for its headless session (ProotCommandBuilder.buildHeadlessCommand).
#
# What it changes on the phone, and what it does not:
#   - everything it writes is under <app>/cache/omdroid-agent-bench (and a drop in /data/local/tmp);
#     "clean" removes both
#   - the installed guest is the read-only root: /etc/phoshdroid/ai, /home/omarchy, /tmp and
#     /run/user/1000 are replaced by binds of the bench's own directories, so a pushed script never
#     lands in the guest and the app's launch file, logs, chats and runtime directory are not touched
#   - the model files, the engine binaries and the Python environment are the installed ones
#
# <ai dir> is an etc/phoshdroid/ai tree (bin/ is ignored: the installed binaries are used), for
# instance the output of: git archive <ref> rootfs/overlay/etc/phoshdroid/ai | tar x
#
# With a third argument to stage, that label's llama-server is the installed binary started with the
# given aarch64 library in LD_PRELOAD, for measuring a change to the engine without rebuilding it.
#
# It refuses to run while the app has a session or an engine up, while the screen is on, or with
# less than MIN_FREE_MIB of available memory (default 5120): the engine keeps 4.5 GB resident.
#
#   TABLET_SERIAL=<serial> agent-engine-bench.sh stage new rootfs/overlay/etc/phoshdroid/ai
#   TABLET_SERIAL=<serial> agent-engine-bench.sh run new --drop-cache
set -euo pipefail
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
D=${ADB_SERIAL:-${TABLET_SERIAL:?set TABLET_SERIAL to the adb serial of the test device}}
PKG=${AGENT_PACKAGE:-com.phoshdroid.tensorfold}
MIN_FREE_MIB=${MIN_FREE_MIB:-5120}
HERE=$(cd "$(dirname "$0")" && pwd)
DROP=/data/local/tmp/omdroid-agent-bench
APP=/data/user/0/$PKG
B=$APP/cache/omdroid-agent-bench
P=$APP/files/usr
R=$P/var/lib/proot-distro/installed-rootfs/omarchy

[ "$(adb -s "$D" get-state 2>/dev/null | tr -d '\r')" = device ] || { echo "device $D is not reachable" >&2; exit 4; }
ra() { adb -s "$D" shell run-as "$PKG" "$@" | tr -d '\r'; }
# A script for the app uid goes in on stdin: adb joins its arguments with spaces, which would hand
# everything after the first ";" to the shell user instead.
rs() { adb -s "$D" shell "run-as $PKG sh -s" 2>&1 | tr -d '\r'; }

busy() {
    # One line per reason the phone is not free; nothing when it is.
    rs <<'EOF'
for d in /proc/[0-9]*; do
    c=$(cat $d/comm 2>/dev/null) || continue
    case "$c" in libproot.so|llama-server) echo "the app has $c running (pid ${d#/proc/})" ;; esac
done
EOF
    local kb
    kb=$(adb -s "$D" shell 'grep MemAvailable /proc/meminfo' < /dev/null | tr -dc 0-9)
    [ "${kb:-0}" -ge $((MIN_FREE_MIB * 1024)) ] || echo "only $((${kb:-0} / 1024)) MiB available, $MIN_FREE_MIB wanted"
    if adb -s "$D" shell 'dumpsys power | grep -c "mWakefulness=Awake"' < /dev/null | grep -q '^[1-9]'; then echo "the screen is on"; fi
}

case "${1:?stage, run, pull or clean}" in
stage)
    label=${2:?label}; src=${3:?ai dir}; preload=${4:-}
    tmp=$(mktemp -d)
    tar -C "$src" --exclude=./bin -cf - . | tar -C "$tmp" -xf -
    adb -s "$D" shell "rm -rf $DROP/$label && mkdir -p $DROP/$label/ai $DROP/driver" < /dev/null
    adb -s "$D" push "$tmp/." "$DROP/$label/ai/" >/dev/null
    adb -s "$D" push "$HERE/agent-engine-bench.py" "$DROP/driver/" >/dev/null
    if [ -n "$preload" ]; then adb -s "$D" push "$preload" "$DROP/$label/engine-preload.so" >/dev/null; fi
    rm -rf "$tmp"
    rs <<EOF
set -e
L=$B/$label
mkdir -p \$L $B/driver
rm -rf \$L/ai
cp -r $DROP/$label/ai \$L/ai
mkdir -p \$L/ai/bin \$L/home/.config/omdroid \$L/home/models \$L/home/.local/share/omdroid/python \$L/run \$L/tmp
cp $DROP/driver/agent-engine-bench.py $B/driver/
cp $R/home/omarchy/.config/omdroid/ai-engine $R/home/omarchy/.config/omdroid/ai-model \$L/home/.config/omdroid/
rm -rf \$L/ai-bin
if [ -f $DROP/$label/engine-preload.so ]; then
    mkdir -p \$L/ai-bin \$L/ai/bin.real
    cp $DROP/$label/engine-preload.so \$L/ai-bin/engine-preload.so
    printf '%s\n' '#!/bin/sh' 'LD_PRELOAD=/etc/phoshdroid/ai/bin/engine-preload.so exec /etc/phoshdroid/ai/bin.real/llama-server "\$@"' > \$L/ai-bin/llama-server
    chmod 755 \$L/ai-bin/llama-server
    ln -s ../bin.real/vulkan_tf \$L/ai-bin/vulkan_tf
    echo "engine preload staged: \$(ls \$L/ai-bin | tr '\n' ' ')"
fi
echo "staged \$L: \$(grep -c '^arg=' \$L/home/.config/omdroid/ai-engine) launch arguments, \$(ls \$L/ai | wc -l) entries in ai/"
EOF
    ;;
run)
    label=${2:?label}; shift 2
    reasons=$(busy)
    [ -z "$reasons" ] || { echo "not running: $reasons" >&2; exit 5; }
    NL=$(adb -s "$D" shell pm path "$PKG" | head -1 | sed 's/package://; s#/base.apk##' | tr -d '\r')/lib/arm64
    script=$(mktemp)
    cat > "$script" <<EOF
#!/system/bin/sh
L=$B/$label; F=$R/etc/phoshdroid/fake-proc
MODELS=$R/home/omarchy/models; [ -d $APP/files/models/agent ] && MODELS=$APP/files/models/agent
VENV=$R/home/omarchy/.local/share/omdroid/python
# bin/python3 there is a link to the guest's /usr/bin/python3, which only resolves inside proot.
VB=""
if [ -d \$VENV/bin ]; then VB="-b \$VENV:/home/omarchy/.local/share/omdroid/python"; else echo "bench: no installed Python environment; this run pays for creating one" >&2; fi
# The installed engine binaries, or this label's wrapper in front of them.
BIN="-b $R/etc/phoshdroid/ai/bin:/etc/phoshdroid/ai/bin"
if [ -d \$L/ai-bin ]; then BIN="-b \$L/ai-bin:/etc/phoshdroid/ai/bin -b $R/etc/phoshdroid/ai/bin:/etc/phoshdroid/ai/bin.real"; fi
rm -rf \$L/run \$L/tmp; mkdir -p \$L/run \$L/tmp
export HOME=/home/omarchy USER=omarchy LOGNAME=omarchy XDG_RUNTIME_DIR=/run/user/1000 LANG=C.UTF-8 LC_ALL=C.UTF-8
export TERM=xterm-256color OMARCHY_PATH=/usr/share/omarchy OMARCHY_PROOT=1 TMPDIR=/tmp
export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export LD_LIBRARY_PATH=$NL:/opt/omarchy-android/mesa/root/usr/lib LIBGL_DRIVERS_PATH=/opt/omarchy-android/mesa/root/usr/lib/dri
export PROOT_TMP_DIR=\$L/tmp PROOT_LOADER=$NL/libproot-loader.so OMDROID_GPU=kgsl OMDROID_GPU_SOURCE=bench
exec $NL/libproot.so --kill-on-exit --link2symlink -i 1000:1000 -w /home/omarchy -r $R \\
 -b /dev -b /proc -b /sys -b \$L/tmp:/tmp -b \$L/tmp:/dev/shm -b \$L/run:/run/user/1000 \\
 -b /dev/null:/proc/bus/pci/devices -b \$F/stat:/proc/stat -b \$F/meminfo:/proc/meminfo \\
 -b \$F/loadavg:/proc/loadavg -b \$F/uptime:/proc/uptime -b \$F/cpuinfo:/proc/cpuinfo \\
 -b \$L/home:/home/omarchy -b \$MODELS:/home/omarchy/models \$VB \\
 -b \$L/ai:/etc/phoshdroid/ai \$BIN -b $B/driver:/bench \\
 /usr/bin/python3 /bench/agent-engine-bench.py --label $label --out /home/omarchy/results.jsonl $*
EOF
    adb -s "$D" push "$script" "$DROP/run-$label.sh" >/dev/null
    rm -f "$script"
    adb -s "$D" shell "run-as $PKG sh $DROP/run-$label.sh" < /dev/null | tr -d '\r'
    ;;
pull)
    label=${2:?label}
    ra cat "$B/$label/home/results.jsonl"
    ;;
clean)
    ra rm -rf "$B" < /dev/null
    adb -s "$D" shell "rm -rf $DROP" < /dev/null
    echo "left under the app: $(ra ls "$B" 2>/dev/null | wc -l); left in the drop: $(adb -s "$D" shell "ls $DROP 2>/dev/null" | wc -l)"
    ;;
*)
    echo "unknown command: $1" >&2; exit 2 ;;
esac
