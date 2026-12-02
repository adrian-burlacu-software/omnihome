#!/bin/bash
# install-qwen-demo.sh -- copy the Qwen3.5-9B chat demo into a running Omdroid guest.
#
# Usage:  export TABLET_SERIAL=<adb serial>; docs/omarchy/tools/install-qwen-demo.sh
#
# Copies three files to /home/omarchy/qwen-demo/ in the guest, makes them executable and prints the
# run instructions. The model itself is NOT copied (about 5.6 GB): see
# docs/omarchy/tech-demo-qwen35.md for fetching and converting it.
set -eu
export PATH="$HOME/Android/Sdk/platform-tools:$PATH"
T=${TABLET_SERIAL:?set TABLET_SERIAL to the adb serial of the device}
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/../tech-demos/qwen"
DEST=/home/omarchy/qwen-demo

[ -f "$SRC/start-demo.sh" ] || { echo "demo sources not found at $SRC"; exit 1; }

bash "$HERE/gx.sh" "mkdir -p $DEST" >/dev/null 2>&1

for f in start-demo.sh qwen-demo-server.py status.sh; do
  echo "copying $f"
  bash "$HERE/gpush.sh" "$SRC/$f" "$DEST/$f" >/dev/null
done

bash "$HERE/gx.sh" "chmod +x $DEST/start-demo.sh $DEST/status.sh && ls -l $DEST" 2>&1 | grep -v "file pushed"

cat <<EOF

Installed into the guest at $DEST

To run the demo:
  1. open a terminal inside Omdroid (foot)
  2. $DEST/start-demo.sh
  3. open Brave at http://127.0.0.1:8081

To check on it from another terminal:
  $DEST/status.sh
EOF
