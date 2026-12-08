#!/system/bin/sh
# fsprobe.sh -- what one small-file create costs on the device's /data, with one writer
# and with four, and what a bulk write reaches. It writes only inside its own directory
# under /data/local/tmp and removes only that directory.
#
#   adb push fsprobe.sh /data/local/tmp/ && adb shell sh /data/local/tmp/fsprobe.sh
#
# Output is raw `label seconds.nanos` stamps: one pair per phase, N files per writer.
# The floor phases run the same shell loop against /dev/null, so what the loop itself
# costs can be taken off the create numbers.
D=/data/local/tmp/omdroid-fsprobe.$$
N=${1:-4000}
mkdir "$D" || exit 1
payload=$(head -c 3000 /dev/zero | tr '\0' x)
stamp() { echo "$1 $(date +%s.%N)"; }
one() {
    mkdir -p "$1"
    i=0
    while [ $i -lt "$2" ]; do
        echo "$payload" > "$1/f$i"
        i=$((i + 1))
    done
}
floor() {
    i=0
    while [ $i -lt "$1" ]; do
        echo "$payload" > /dev/null
        i=$((i + 1))
    done
}
echo "files $N"
stamp floor-start; floor "$N"; stamp floor-end
stamp create1-start; one "$D/a" "$N"; stamp create1-end
stamp overwrite1-start; one "$D/a" "$N"; stamp overwrite1-end
stamp create4-start
one "$D/b1" "$N" & one "$D/b2" "$N" & one "$D/b3" "$N" & one "$D/b4" "$N" &
wait
stamp create4-end
stamp floor4-start
floor "$N" & floor "$N" & floor "$N" & floor "$N" &
wait
stamp floor4-end
stamp bulk-start
dd if=/dev/zero of="$D/big" bs=1048576 count=512 2>/dev/null
stamp bulk-written
sync
stamp bulk-synced
rm -r "$D"
echo done
