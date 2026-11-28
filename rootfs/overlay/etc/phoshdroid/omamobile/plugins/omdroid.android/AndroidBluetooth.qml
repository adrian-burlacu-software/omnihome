// Data/actions only; the visible widget remains Omarchy's own Panel and DeviceRow.
import QtQuick
import Quickshell
import Quickshell.Io
import "BluetoothModel.js" as Model

Item {
  id: root
  property bool active: false
  property double now: Date.now()
  property var snapshot: ({})
  property var devices: []
  readonly property string client: {
    var id = ""
    for (var i = 0; i < 32; i++) id += Math.floor(Math.random() * 16).toString(16)
    return id
  }
  readonly property var permitted: Model.flag(snapshot, "permitted", now)
  readonly property var available: Model.flag(snapshot, "available", now)
  readonly property var radioEnabled: Model.flag(snapshot, "enabled", now)
  readonly property bool scanning: Model.flag(snapshot, "scanning", now) === true
  readonly property string helper: String(Qt.resolvedUrl("bluetooth-request.py")).replace(/^file:\/\//, "")
  readonly property string status: {
    if (!Model.fresh(snapshot, now)) return "Bluetooth status unavailable"
    if (available === false) return "No Bluetooth adapter"
    if (permitted !== true) return "Allow nearby devices access"
    if (!radioEnabled) return "Turned Off"
    if (snapshot.result === "pairing") return "Confirm pairing in Android"
    var messages = {paired: "Paired", "not-paired": "Pairing did not complete",
      failed: "Pairing failed", expired: "Scan again to pair", timeout: "Pairing timed out", unavailable: "Action unavailable"}
    if (scanning) return "Scanning for devices…"
    if (messages[snapshot.result] && now - snapshot.resultAt >= 0 && now - snapshot.resultAt < 15000) return messages[snapshot.result]
    if (snapshot.status === "scan-unavailable") return "Scan unavailable · try again"
    if (snapshot.status === "recent-scan") return "Recent scan · try again shortly"
    var count = devices.filter(function(d) { return d.connected }).length
    if (count > 0) return count + " connected"
    return "Ready · scan to find devices"
  }
  function send(action, device) {
    var command = ["python3", helper, action, client]
    if (device) command.push(device)
    Quickshell.execDetached(command)
  }
  function scan() { send(permitted === true ? "scan" : "access") }
  function refresh() {
    now = Date.now()
    var next = Model.rows(snapshot, now)
    if (JSON.stringify(next) !== JSON.stringify(devices)) devices = next
  }
  onActiveChanged: {
    if (active) { send("observe"); if (permitted === true) send("scan") }
    else send("stop")
  }
  onPermittedChanged: if (active && permitted === true) send("scan")
  Timer { interval: 10000; repeat: true; running: root.active; onTriggered: root.send("observe") }
  Timer { interval: 3000; repeat: true; running: true; onTriggered: root.refresh() }
  FileView {
    path: "/tmp/omdroid-android/bluetooth.json"
    watchChanges: true
    onFileChanged: reload()
    onLoaded: { root.snapshot = Model.parse(text()); root.refresh() }
    onLoadFailed: { root.snapshot = ({}); root.refresh() }
  }
  Component.onDestruction: if (active) send("stop")
}
