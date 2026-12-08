#!/usr/bin/env bash
# Build and install the **device-test** Omdroid Agent APK.
#
# The release asset gate needs the signed `omdroid-graphics-runtime` package, which this machine
# cannot produce (see docs/omarchy/r20-device-test.md). A device build therefore ships assets that
# match what the guest actually contains:
#
#   guest-runtime.properties  the agent-owned cohort (omdroid-graphics-runtime-20261202-2-agent1)
#   host-prefix.properties    the host prefix 0.1.12 installed (sha 0aaedff7…, 71,844,011 B)
#   bootstrap.bin             that same host prefix
#   rootfs-agent.bin          the agent image, carrying the same cohort
#
# Never use this APK for a release: the cohort is not the desktop one.
#
#   TABLET_SERIAL=<tablet-adb-address> docs/omarchy/tools/build-test-apk.sh
set -euo pipefail

repo=$(cd "$(dirname "$0")/../../.." && pwd)
assets="$repo/app/src/main/assets"
test_assets="${OMDROID_TEST_ASSETS:-/home/phil/omarchy-payload/r20-test-assets}"
adb=${ADB:-/home/phil/Android/Sdk/platform-tools/adb}
serial=${TABLET_SERIAL:?set TABLET_SERIAL to the device serial}

for f in guest-runtime.properties host-prefix.properties bootstrap.bin rootfs-agent.bin; do
  if [ ! -f "$test_assets/$f" ]; then
    echo "missing $test_assets/$f" >&2
    exit 1
  fi
done

for f in guest-runtime.properties host-prefix.properties bootstrap.bin rootfs-agent.bin; do
  cp -f "$test_assets/$f" "$assets/$f"
  echo "asset $f <- $test_assets"
done

# AGENTS.md: after an asset change, delete the output APK or the package step appends to it.
rm -f "$repo/app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk"

cd "$repo"
./gradlew :app:assembleTensorfoldDebug -Dorg.gradle.jvmargs="-Xmx8g -Dfile.encoding=UTF-8" --console=plain

apk="$repo/app/build/outputs/apk/tensorfold/debug/app-tensorfold-debug.apk"
ls -la "$apk"

"$adb" -s "$serial" push "$apk" /data/local/tmp/omdroid-agent-test.apk
"$adb" -s "$serial" shell pm install -r -t /data/local/tmp/omdroid-agent-test.apk
echo "installed. cold start: adb -s $serial shell am start -n com.phoshdroid.tensorfold/com.phoshdroid.app.TensorFoldActivity"
