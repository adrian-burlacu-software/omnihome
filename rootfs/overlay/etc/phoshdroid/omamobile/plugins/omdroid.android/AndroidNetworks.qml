// Data and actions only. All visible controls remain Omarchy's built-in components.
import QtQuick
import Quickshell
import Quickshell.Io
import "AndroidModel.js" as Model

Item {
  id: root
  property bool active: false
  property double now: Date.now()
  property var snapshot: ({})
  property string lastId: ""
  property string lastSsid: ""
  property string result: ""
  readonly property string helper: String(Qt.resolvedUrl("wifi-request.py")).replace(/^file:\/\//, "")
  signal changed()
  signal completed(string status)
  function scan() { Quickshell.execDetached(["python3", helper, "scan"]); observe() }
  function observe() { Quickshell.execDetached(["python3", helper, "observe"]) }
  function connectNetwork(ssid, security, password) {
    if (join.running) return
    lastId = ""
    lastSsid = ssid
    result = "confirming"
    join.secret = JSON.stringify({ssid: ssid, security: security, password: password})
    join.running = true
  }
  function acceptResult() {
    if (!lastId || snapshot.joinId !== lastId || !snapshot.joinStatus) return
    if (snapshot.joinStatus === result) return
    result = snapshot.joinStatus
    if (result !== "confirming") completed(result)
  }
  onActiveChanged: if (active) observe()
  Timer { interval: 10000; repeat: true; running: root.active; onTriggered: root.observe() }
  Timer { interval: 3000; repeat: true; running: root.active; onTriggered: { root.now = Date.now(); root.changed() } }
  FileView {
    path: "/tmp/omdroid-android/wifi.json"
    watchChanges: true
    onFileChanged: reload()
    onLoaded: {
      root.snapshot = Model.parseNetworks(text())
      root.now = Date.now()
      root.acceptResult()
      root.changed()
    }
    onLoadFailed: { root.snapshot = ({}); root.changed() }
  }
  Process {
    id: join
    command: ["python3", root.helper, "connect"]
    property string secret: ""
    stdinEnabled: true
    onStarted: { write(secret + "\n"); secret = "" }
    stdout: StdioCollector {
      onStreamFinished: { root.lastId = text.trim(); root.acceptResult() }
    }
    onExited: function(code) { if (code !== 0) root.completed("unavailable") }
  }
}
