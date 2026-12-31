// SPDX-License-Identifier: MIT
import QtQuick
import Quickshell
import Quickshell.Io
import Quickshell.Wayland
import qs.Commons
import qs.Commons as Commons

// Touch-friendly Omdroid App Store panel.
// Summoned via `omarchy-shell shell summon omdroid.store '{}'` from the App Store
// desktop entry or Omarchy Menu -> Install -> App Store. Works in both mobile
// and desktop modes; unmaps its PanelWindow while closed (0 MiB wl_shm idle).
Item {
  id: root

  // Injected by shell.qml.
  property var shell: null
  property var manifest: null
  property string omarchyPath: Quickshell.env("OMARCHY_PATH")

  readonly property string pluginId: (manifest && manifest.id) || "omdroid.store"
  property bool opened: false

  readonly property color surfaceBg: Commons.Color.menu && Commons.Color.menu.background
    ? Commons.Color.menu.background : Commons.Color.background

  function open(payloadJson) {
    opened = true
    storeView.open(payloadJson || "{}")
  }

  function close() {
    opened = false
    storeView.close()
  }

  function dismiss() {
    close()
    if (shell && typeof shell.hide === "function") shell.hide(pluginId)
  }

  function handleBack() {
    return storeView.handleBack()
  }

  // Mobile back-gesture integration (optional; ignored if omamobile.back is absent).
  Loader {
    active: root.opened
    source: Qt.resolvedUrl("../omamobile.back/BackLinkClient.qml")
    onLoaded: {
      if (!item) return
      item.name = "app store"
      item.handler = function() { return root.handleBack() }
      item.active = Qt.binding(function() { return root.opened })
    }
  }

  IpcHandler {
    target: "omdroid.store"
    function summon(payload: string): string {
      root.open(payload || "{}")
      return "ok"
    }
    function close(): string {
      root.dismiss()
      return "ok"
    }
    function status(): string {
      return JSON.stringify(storeView.statusObject())
    }
  }

  PanelWindow {
    id: panel
    visible: root.opened
    anchors { top: true; bottom: true; left: true; right: true }
    exclusionMode: ExclusionMode.Normal
    WlrLayershell.namespace: "omdroid-store"
    WlrLayershell.layer: WlrLayer.Top
    WlrLayershell.keyboardFocus: root.opened ? WlrKeyboardFocus.OnDemand : WlrKeyboardFocus.None
    color: root.surfaceBg

    StoreView {
      id: storeView
      anchors.fill: parent
      opened: root.opened
      standalone: false
      bg: Commons.Color.background
      surfaceBg: root.surfaceBg
      fg: Commons.Color.foreground
      accent: Commons.Color.accent
      urgent: Commons.Color.urgent
      fontFamily: Style.font.family
      fontBody: Style.font.body
      fontBodySmall: Style.font.bodySmall
      fontTitle: Style.font.title
      fontHeading: Style.font.heading
      cornerRadius: Style.cornerRadius
      spaceXs: Style.spacing.xs
      spaceSm: Style.spacing.sm
      spaceMd: Style.spacing.md
      spaceLg: Style.spacing.lg
      spaceXl: Style.spacing.xl
      spaceXxl: Style.spacing.xxl
      touchSize: Math.max(44, Style.space(46))
      animMs: Style.duration(160)

      onDismissRequested: {
        root.opened = false
        if (root.shell && typeof root.shell.hide === "function") root.shell.hide(root.pluginId)
      }
      onCatalogMutated: {
        if (root.shell && root.shell.appLibrary && typeof root.shell.appLibrary.refreshIcons === "function") {
          root.shell.appLibrary.refreshIcons()
        }
      }
    }
  }
}
