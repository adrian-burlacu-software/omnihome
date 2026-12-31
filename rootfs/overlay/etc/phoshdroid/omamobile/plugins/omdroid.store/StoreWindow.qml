// SPDX-License-Identifier: MIT
import QtQuick
import Quickshell
import Quickshell.Io

// Standalone Wayland xdg_toplevel host for Omdroid App Store when launched
// directly from Omdroid Home (without an active Hyprland / omarchy-shell).
ShellRoot {
  id: shellRoot

  readonly property string homeDir: Quickshell.env("HOME") || "/home/omarchy"

  FileView {
    id: colorsFile
    path: shellRoot.homeDir + "/.local/state/omarchy/current/theme/colors.toml"
    printErrors: false
    preload: false
    blockAllReads: true
  }

  FileView {
    id: themeShellFile
    path: shellRoot.homeDir + "/.local/state/omarchy/current/theme/shell.toml"
    printErrors: false
    preload: false
    blockAllReads: true
  }

  FileView {
    id: userShellFile
    path: shellRoot.homeDir + "/.config/omarchy/shell.toml"
    printErrors: false
    preload: false
    blockAllReads: true
  }

  function readTomlValue(text, section, key) {
    if (!text) return ""
    var lines = String(text).split(/\r?\n/)
    var current = ""
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim()
      if (!line || line.charAt(0) === "#") continue
      if (line.charAt(0) === "[") {
        var end = line.indexOf("]")
        if (end > 1) current = line.slice(1, end).trim()
        continue
      }
      if (section && current !== section) continue
      if (!section && current !== "") continue
      var eq = line.indexOf("=")
      if (eq < 1) continue
      var k = line.slice(0, eq).trim()
      if (k !== key) continue
      var val = line.slice(eq + 1).trim()
      // Strip inline comment outside quotes.
      if (val.charAt(0) === '"') {
        var q = val.indexOf('"', 1)
        return q > 0 ? val.slice(1, q) : val.slice(1)
      }
      var hash = val.indexOf("#")
      if (hash >= 0) val = val.slice(0, hash).trim()
      return val
    }
    return ""
  }

  function validHex(val, fallback) {
    var s = String(val || "").trim()
    return /^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8}|[0-9A-Fa-f]{3})$/.test(s) ? s : fallback
  }

  function clampInt(val, minVal, maxVal, fallback) {
    var n = parseInt(String(val || ""), 10)
    if (!isFinite(n)) return fallback
    return Math.max(minVal, Math.min(maxVal, n))
  }

  readonly property string colorsText: colorsFile.text()
  readonly property string themeShellText: themeShellFile.text()
  readonly property string userShellText: userShellFile.text()

  readonly property color bg: validHex(readTomlValue(colorsText, "", "background"), "#1a1b26")
  readonly property color surfaceBg: validHex(
    readTomlValue(userShellText, "menu", "background")
      || readTomlValue(themeShellText, "menu", "background"),
    bg
  )
  readonly property color fg: validHex(readTomlValue(colorsText, "", "foreground"), "#c0caf5")
  readonly property color accent: validHex(readTomlValue(colorsText, "", "accent"), "#7aa2f7")
  readonly property color urgent: validHex(
    readTomlValue(colorsText, "", "urgent") || readTomlValue(colorsText, "", "red"),
    "#f7768e"
  )
  readonly property int fontBase: clampInt(
    readTomlValue(userShellText, "font", "base-size")
      || readTomlValue(themeShellText, "font", "base-size"),
    12, 22, 15
  )
  readonly property real scale: fontBase / 12.0

  FloatingWindow {
    id: win
    title: "App Store"
    visible: true
    color: shellRoot.surfaceBg
    implicitWidth: 960
    implicitHeight: 720

    onVisibleChanged: {
      if (!visible) Qt.quit()
    }

    StoreView {
      id: storeView
      anchors.fill: parent
      opened: true
      standalone: true
      bg: shellRoot.bg
      surfaceBg: shellRoot.surfaceBg
      fg: shellRoot.fg
      accent: shellRoot.accent
      urgent: shellRoot.urgent
      fontFamily: "monospace"
      fontBody: shellRoot.fontBase
      fontBodySmall: Math.max(11, Math.round(shellRoot.fontBase * 0.92))
      fontTitle: Math.round(shellRoot.fontBase * 1.17)
      fontHeading: Math.round(shellRoot.fontBase * 1.33)
      cornerRadius: 12
      spaceXs: Math.max(3, Math.round(3 * shellRoot.scale))
      spaceSm: Math.max(4, Math.round(4 * shellRoot.scale))
      spaceMd: Math.max(6, Math.round(6 * shellRoot.scale))
      spaceLg: Math.max(8, Math.round(8 * shellRoot.scale))
      spaceXl: Math.max(10, Math.round(10 * shellRoot.scale))
      spaceXxl: Math.max(12, Math.round(12 * shellRoot.scale))
      touchSize: Math.max(44, Math.round(44 * shellRoot.scale))
      animMs: 160

      onDismissRequested: Qt.quit()
    }

    Component.onCompleted: storeView.open("{}")
  }
}
