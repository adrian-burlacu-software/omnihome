// SPDX-License-Identifier: MIT
import QtQuick
import Quickshell
import Quickshell.Io
import "AndroidModel.js" as Model

Item {
  id: root
  readonly property bool hosted: Quickshell.env("OMARCHY_PROOT") === "1"
  // Callers with a closed panel (QuickSettings) can set active: root.opened
  // so no FileView watch or expiry timer runs while the panel is hidden.
  property bool active: true
  property var snapshot: ({})
  property double now: Date.now()
  readonly property bool available: hosted && snapshot.schema === 2
  readonly property string wifiKind: hosted ? Model.wifiKind(snapshot, now) : "unknown"
  readonly property var wifiDetails: hosted ? Model.wifiDetails(snapshot, now) : ({})
  readonly property var wifiAddressRows: Model.addressRows(wifiDetails)
  // The bundled shell predates Commons.Translations; keep labels Qt-translatable.
  function t(key) {
    switch (key) {
      case "on": return qsTr("On")
      case "off": return qsTr("Off")
      case "connected": return qsTr("Connected")
      case "displaySettings": return qsTr("Display & brightness settings")
      case "volumeSettings": return qsTr("Android volume")
      case "showKeyboard": return qsTr("Show")
      default: return qsTr("Android settings")
    }
  }
  // A field is known only while the host's observation of it is inside the guest's window
  // (contract section 13); a field that has aged out is unknown, not false.
  function value(key) { return hosted && Model.fresh(snapshot, key, now) ? snapshot[key] : undefined }
  function known(key) { return value(key) !== undefined }
  function status(key) { return value(key) === true ? t("on") : value(key) === false ? t("off") : t("settings") }
  function open(page) {
    if (!hosted) return
    Quickshell.execDetached(["python3", String(Qt.resolvedUrl("android-control.py")).replace(/^file:\/\//, ""), page])
  }
  function refresh() {
    if (!hosted) return
    data.reload()
  }
  function armExpiry() {
    expiryTimer.stop()
    if (!hosted || !active) return
    var ms = Model.nextExpiryMs(root.snapshot, root.now)
    if (ms > 0) {
      expiryTimer.interval = Math.max(250, ms + 50)
      expiryTimer.start()
    }
  }
  onActiveChanged: {
    if (hosted && active) {
      root.now = Date.now()
      data.reload()
      armExpiry()
    } else {
      expiryTimer.stop()
    }
  }
  FileView {
    id: data
    path: root.hosted && root.active ? "/tmp/omdroid-android/state.json" : ""
    watchChanges: root.hosted && root.active
    onFileChanged: reload()
    onLoaded: { root.now = Date.now(); root.snapshot = Model.parse(text()); root.armExpiry() }
    onLoadFailed: { root.snapshot = ({}); expiryTimer.stop() }
  }
  // Single-shot timer armed for the earliest field's TTL deadline: never fires
  // while the host keeps publishing every 8 s, eliminating 3 s idle wakeups.
  Timer {
    id: expiryTimer
    repeat: false
    onTriggered: {
      root.now = Date.now()
      root.armExpiry()
    }
  }
}
