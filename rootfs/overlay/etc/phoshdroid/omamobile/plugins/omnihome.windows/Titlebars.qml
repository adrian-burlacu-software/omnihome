// SPDX-License-Identifier: MIT
pragma ComponentBehavior: Bound
import QtQuick
import Quickshell
import Quickshell.Io
import Quickshell.Hyprland
import Quickshell.Wayland
import qs.Commons
import qs.Commons as Commons
import "TitlebarModel.js" as Model

// Omnihome: titlebars for a phone. Omarchy's own (hyprbars) are 30 px and
// made for a mouse; these are made for a thumb.
//
// Every window on the workspace on screen gets a handle: a short pill just
// above it, in a strip the tiled windows leave free at the top of the screen
// (a Bottom-layer surface with an exclusive zone), so the handle never
// covers the app. Tap the handle and it opens into a bar the width of the
// window: the app's icon and name, then Float/Dock, Full screen, Home and
// Close, each a finger wide. The bar folds back into the handle by itself a
// few seconds after the last touch.
//
// Drag the handle (or the open bar) to move the window. A tiled window comes
// loose as a floating one under the finger. Let go at the left or right edge
// and it fills that half; at the top, it is tiled full screen again. A
// translucent preview shows where it will land.
//
// Handles hide while the app drawer, recent apps or quick settings are open
// (they cover the windows). A full-screen window gets only a faint pill at
// the top of the screen, on the overlay layer above it: tap it to leave
// full screen. Geometry comes from
// Hyprland (Quickshell.Hyprland's client records), every move goes through
// Hyprland.dispatch, and TitlebarModel.js has the arithmetic.
Item {
  id: root

  // Injected by the host.
  property var shell: null
  property var manifest: null

  readonly property string pluginId: (manifest && manifest.id) || "omnihome.windows"

  // Nothing to summon: the titlebars are always there.
  function open(payloadJson) {
    Qt.callLater(function() {
      if (root.shell && typeof root.shell.hide === "function") root.shell.hide(root.pluginId)
    })
  }
  function close() {}

  // ---------------------------------------------------------------- sizes (logical px)

  readonly property int stripH: Math.max(26, Style.space(28))
  readonly property int handleW: Math.max(96, Style.space(120))
  readonly property int barH: Math.max(48, Style.space(52))
  readonly property int button: Math.max(44, Style.space(48))
  readonly property int collapseMs: 4000
  readonly property color foreground: Commons.Color.menu.text
  readonly property color barColor: Commons.Color.menu.background

  // ---------------------------------------------------------------- Hyprland state

  property int revision: 0
  property var covering: ({})
  readonly property bool covered: Object.keys(covering).length > 0

  Connections {
    target: Hyprland
    function onRawEvent(event) {
      if (event.name === "activewindowv2") {
        root.noWindowFocused = Model.noWindow(event.data)
        if (root.noWindowFocused) {
          focusGuard.restart()
        } else {
          focusGuard.stop()
          root.windowFocused(String(event.data).trim())
        }
      }
      if ((event.name === "openlayer" || event.name === "closelayer")
          && Model.NO_KEYBOARD_LAYERS.indexOf(String(event.data || "")) >= 0) {
        root.keyboardlessLayers = Model.withLayer(root.keyboardlessLayers,
            String(event.data), event.name === "openlayer")
        if (root.keyboardlessLayers.length > 0) menuFocusRecord.clearField()
      }
      if (Model.WATCH.indexOf(event.name) < 0) return
      if (event.name === "openlayer" || event.name === "closelayer") {
        var ns = String(event.data || "")
        if (Model.COVERS.indexOf(ns) < 0) return
        var next = Object.assign({}, root.covering)
        if (event.name === "openlayer") next[ns] = true
        else delete next[ns]
        root.covering = next
        return
      }
      refresh.restart()
    }
  }

  Timer {
    id: refresh
    interval: 50
    onTriggered: {
      Hyprland.refreshToplevels()
      if (typeof Hyprland.refreshMonitors === "function") Hyprland.refreshMonitors()
      settle.restart()
    }
  }
  // The records arrive a moment after the request.
  Timer { id: settle; interval: 80; onTriggered: root.revision += 1 }

  // Layout changes nobody announces (the keyboard resizing the output, a
  // neighbour closing): look again every second while a window is shown.
  Timer {
    interval: 1000
    repeat: true
    running: (root.windows.length > 0 || root.fullscreenWindows.length > 0) && root.dragging === ""
    onTriggered: refresh.restart()
  }

  Component.onCompleted: refresh.restart()

  readonly property var screenInfo: Quickshell.screens.length > 0 ? Quickshell.screens[0] : null
  readonly property var screen: ({ w: screenInfo ? screenInfo.width : 0, h: screenInfo ? screenInfo.height : 0 })

  readonly property var clients: {
    revision
    var list = Hyprland.toplevels.values
    var out = []
    for (var i = 0; i < list.length; i++) if (list[i].lastIpcObject) out.push(list[i].lastIpcObject)
    return out
  }
  readonly property var monitorRecord: {
    revision
    var m = Hyprland.focusedMonitor
    return m && m.lastIpcObject ? m.lastIpcObject : null
  }
  readonly property int workspaceId: {
    revision
    var m = Hyprland.focusedMonitor
    if (m && m.activeWorkspace) return m.activeWorkspace.id
    return monitorRecord && monitorRecord.activeWorkspace ? monitorRecord.activeWorkspace.id : -1
  }
  readonly property var windows: Model.windowsOn(clients, workspaceId)
  readonly property var addresses: windows.map(function(w) { return w.address })
  readonly property var fullscreenWindows: Model.fullscreenOn(clients, workspaceId)
  readonly property bool anyTiled: windows.some(function(w) { return !w.floating })
  readonly property var area: Model.workArea(clients, screen, stripH, monitorRecord ? monitorRecord.reserved : null)

  function windowAt(address) {
    for (var i = 0; i < windows.length; i++) if (windows[i].address === address) return windows[i]
    return null
  }

  // ---------------------------------------------------------------- actions

  function target(address) { return "window = \"address:" + address + "\"" }
  function dispatch(expr) { Hyprland.dispatch(expr) }

  function focusWindow(address) { dispatch("hl.dsp.focus({ " + target(address) + " })") }

  function closeWindow(address) { dispatch("hl.dsp.window.close({ " + target(address) + " })") }

  function fullscreen(address) {
    dispatch("hl.dsp.window.fullscreen({ mode = \"fullscreen\", action = \"toggle\", " + target(address) + " })")
  }

  function place(address, rect) {
    dispatch("hl.dsp.window.resize({ x = " + rect.w + ", y = " + rect.h + ", " + target(address) + " })")
    dispatch("hl.dsp.window.move({ x = " + rect.x + ", y = " + rect.y + ", " + target(address) + " })")
  }

  function setFloating(address, on) {
    dispatch("hl.dsp.window.float({ action = \"" + (on ? "on" : "off") + "\", " + target(address) + " })")
  }

  // Float/Dock: a tiled window comes loose in the middle of the work area;
  // a floating one goes back into the tiling.
  function toggleFloating(address) {
    var w = windowAt(address)
    if (!w) return
    if (w.floating) {
      setFloating(address, false)
    } else {
      setFloating(address, true)
      place(address, Model.floatRect(area, area.x + area.w / 2, area.y + area.h * 0.15, stripH))
    }
    refresh.restart()
  }

  // Home: the app stays open, the home screen shows (as recent apps' Home).
  function goHome() {
    dispatch("hl.dsp.focus({ workspace = \"empty\" })")
    Quickshell.execDetached(["qs", "ipc", "-p", Quickshell.shellDir, "call", "shell", "call", "omamobile.home", "goHome", ""])
  }

  function noAnim(address, on) {
    dispatch("hl.dsp.window.set_prop({ prop = \"no_anim\", value = \"" + (on ? "1" : "unset") + "\", " + target(address) + " })")
  }

  // ---------------------------------------------------------------- drag

  // The window being dragged, where it is meant to be now, and where a drop
  // would snap it.
  property string dragging: ""
  property var dragRect: null
  property string snap: ""
  property var pendingMove: null

  Timer {
    id: moveSend
    interval: 33
    onTriggered: {
      if (!root.pendingMove || root.dragging === "") return
      root.dispatch("hl.dsp.window.move({ x = " + root.pendingMove.x + ", y = " + root.pendingMove.y + ", " + root.target(root.dragging) + " })")
      root.pendingMove = null
    }
  }

  function dragStart(address, fingerX, fingerY) {
    var w = windowAt(address)
    if (!w) return null
    noAnim(address, true)
    focusWindow(address)
    var rect = { x: w.x, y: w.y, w: w.w, h: w.h }
    if (!w.floating) {
      rect = Model.floatRect(area, fingerX, fingerY, stripH)
      setFloating(address, true)
      place(address, rect)
    }
    dragging = address
    dragRect = rect
    snap = ""
    return rect
  }

  function dragMove(start, dx, dy, fingerX, fingerY) {
    if (dragging === "") return
    var pos = Model.dragPos(start, dx, dy, screen, stripH)
    dragRect = { x: pos.x, y: pos.y, w: start.w, h: start.h }
    snap = Model.snapTarget(fingerX, fingerY, screen)
    pendingMove = pos
    if (!moveSend.running) moveSend.start()
  }

  function dragEnd() {
    if (dragging === "") return
    var address = dragging
    moveSend.stop()
    if (snap === "top") {
      setFloating(address, false)
    } else if (snap === "left" || snap === "right") {
      place(address, Model.snapRect(snap, area))
    } else if (dragRect) {
      dispatch("hl.dsp.window.move({ x = " + dragRect.x + ", y = " + dragRect.y + ", " + target(address) + " })")
    }
    dragging = ""
    dragRect = null
    snap = ""
    pendingMove = null
    animBack.address = address
    animBack.restart()
    refresh.restart()
  }

  Timer {
    id: animBack
    property string address: ""
    interval: 400
    onTriggered: if (address !== "") root.noAnim(address, false)
  }

  // ---------------------------------------------------------------- surfaces

  // The strip tiled windows leave free at the top: the handles' place.
  PanelWindow {
    id: strip
    visible: root.anyTiled && !root.covered
    anchors { top: true; left: true; right: true }
    implicitHeight: root.stripH
    exclusiveZone: root.stripH
    color: root.barColor
    WlrLayershell.namespace: "omnihome-titlebar-strip"
    WlrLayershell.layer: WlrLayer.Bottom
    WlrLayershell.keyboardFocus: WlrKeyboardFocus.None
  }

  // Full screen: a faint pill at the top centre, over the window. Tap to
  // leave full screen. It fades further a few seconds after showing, so it
  // sits lightly over a video.
  PanelWindow {
    id: fullscreenHandle
    readonly property string address: root.fullscreenWindows.length > 0 ? root.fullscreenWindows[0] : ""
    visible: address !== "" && !root.covered
    anchors { top: true }
    implicitWidth: root.handleW
    implicitHeight: root.stripH
    exclusionMode: ExclusionMode.Ignore
    color: "transparent"
    WlrLayershell.namespace: "omnihome-titlebar-fullscreen"
    WlrLayershell.layer: WlrLayer.Overlay
    WlrLayershell.keyboardFocus: WlrKeyboardFocus.None

    property bool faded: false
    onVisibleChanged: { faded = false; if (visible) fade.restart() }
    Timer { id: fade; interval: 3000; onTriggered: fullscreenHandle.faded = true }

    Rectangle {
      anchors.centerIn: parent
      width: 56
      height: 6
      radius: 3
      color: Util.alpha(root.foreground, fullscreenHandle.faded ? 0.25 : 0.7)
      Behavior on color { ColorAnimation { duration: 400 } }
    }
    MouseArea {
      anchors.fill: parent
      onClicked: {
        root.fullscreen(fullscreenHandle.address)
        refresh.restart()
      }
    }
  }

  // ---------------------------------------------------------------- focus guard
  //
  // Keyboard focus that goes to no window (Home from recent apps or from a
  // titlebar: an empty workspace) never reaches the text-focus sensor: Hyprland
  // sends the input method no deactivate then, so the sensor's record keeps
  // the last app's text field ("1 0 13", a terminal) and Android's keyboard
  // came up over the home screen at the next re-check. With no window focused
  // nothing types anywhere, so the record says so: the sensor's own "0" line.
  // A layer that takes a text field later (the drawer's search) activates the
  // input method again, and the sensor writes its record anew.
  // Hyprland sends no activate either when that window gets the focus back
  // (its text field never went away as far as Hyprland knows), so the record
  // cleared for it is written back then, and the keyboard follows it as before.
  // Any other window activates the input method itself if it has a field.
  //
  // From Hyprland's latest activewindowv2 (Quickshell's activeToplevel keeps
  // the last window when focus goes to none).
  property bool noWindowFocused: false
  property string focusedAddress: ""
  property string clearedFor: ""
  property string clearedRecord: ""
  function windowFocused(address) {
    var cleared = root.clearedFor
    var record = root.clearedRecord
    root.focusedAddress = address
    root.clearedFor = ""
    root.clearedRecord = ""
    if (cleared === "" || cleared !== address) return
    textFocusRecord.reload()
    textFocusRecord.waitForJob()
    if (Model.recordHasField(textFocusRecord.text())) return
    if (String(textFocusRecord.text()).trim() !== "0") return
    console.log("omnihome-focus: window back; its text field record restored")
    textFocusRecord.setText(record)
  }
  FileView {
    id: textFocusRecord
    path: Quickshell.env("XDG_RUNTIME_DIR") + "/omdroid-text-focus"
    printErrors: false
  }
  // Omnihome: the Omarchy menu (and the image picker) focus a search field as they
  // open, which raised the phone's keyboard over a menu made to be tapped. While one
  // is open, a text-field record is cleared as soon as it is written; the keyboard
  // button on the key bar still brings the keyboard up to type a search.
  property var keyboardlessLayers: []
  FileView {
    id: menuFocusRecord
    path: Quickshell.env("XDG_RUNTIME_DIR") + "/omdroid-text-focus"
    printErrors: false
    watchChanges: root.keyboardlessLayers.length > 0
    onFileChanged: clearField()
    function clearField() {
      if (root.keyboardlessLayers.length === 0) return
      reload()
      waitForJob()
      if (!Model.recordHasField(text())) return
      console.log("omnihome-focus: " + root.keyboardlessLayers.join(",") + " open; its search field keeps the keyboard down")
      setText("0\n")
    }
  }

  Timer {
    id: focusGuard
    interval: 150
    onTriggered: {
      textFocusRecord.reload()
      textFocusRecord.waitForJob()
      if (!root.noWindowFocused) return
      if (Model.recordHasField(textFocusRecord.text())) {
        root.clearedFor = root.focusedAddress
        root.clearedRecord = textFocusRecord.text()
        console.log("omnihome-focus: no window has focus; text field record cleared")
        textFocusRecord.setText("0\n")
      }
    }
  }

  // Where a drop at an edge will put the window.
  PanelWindow {
    id: preview
    visible: root.dragging !== "" && root.snap !== ""
    anchors { top: true; bottom: true; left: true; right: true }
    exclusionMode: ExclusionMode.Ignore
    color: "transparent"
    mask: Region {}
    WlrLayershell.namespace: "omnihome-titlebar-preview"
    WlrLayershell.layer: WlrLayer.Top
    WlrLayershell.keyboardFocus: WlrKeyboardFocus.None

    Rectangle {
      readonly property var r: Model.snapRect(root.snap, root.area) || { x: 0, y: 0, w: 0, h: 0 }
      x: r.x; y: r.y; width: r.w; height: r.h
      radius: Style.cornerRadius
      color: Util.alpha(Commons.Color.accent, 0.22)
      border.width: 2
      border.color: Util.alpha(Commons.Color.accent, 0.8)
    }
  }

  Variants {
    model: root.addresses

    delegate: PanelWindow {
      id: bar

      required property var modelData
      readonly property string address: String(modelData)
      readonly property var win: root.windowAt(address)
      readonly property bool isDragged: root.dragging === address
      property bool expanded: false

      // Held still from the press to the release. A touch is reported
      // relative to where the compositor last put this surface; a surface
      // that followed the window during a drag counted each move twice (the
      // new margin on top of a point measured from the old one), and the
      // window ran away from the finger, faster and faster.
      property var frozen: null
      readonly property var rect: frozen ? frozen
        : win ? Model.handleRect(win, root.stripH, root.handleW, root.barH, expanded)
        : ({ x: 0, y: 0, w: 1, h: 1 })

      visible: !!win && !root.covered
      anchors { top: true; left: true }
      margins.left: rect.x
      margins.top: rect.y
      implicitWidth: rect.w
      implicitHeight: rect.h
      exclusionMode: ExclusionMode.Ignore
      color: "transparent"
      WlrLayershell.namespace: "omnihome-titlebar"
      WlrLayershell.layer: WlrLayer.Top
      WlrLayershell.keyboardFocus: WlrKeyboardFocus.None

      Timer {
        id: collapse
        interval: root.collapseMs
        onTriggered: if (!bar.isDragged) bar.expanded = false
      }
      function touched() { if (expanded) collapse.restart() }

      Rectangle {
        anchors.fill: parent
        radius: bar.expanded ? Style.cornerRadius : height / 2
        color: bar.expanded ? root.barColor : "transparent"
        border.width: bar.expanded ? 1 : 0
        border.color: Util.alpha(root.foreground, 0.25)

        // Collapsed: a pill to grab.
        Rectangle {
          visible: !bar.expanded
          anchors.centerIn: parent
          width: Math.min(parent.width - 16, 56)
          height: 6
          radius: 3
          color: Util.alpha(root.foreground, bar.isDragged ? 0.95 : 0.6)
        }

        // Expanded: icon, name, controls.
        Row {
          visible: bar.expanded
          anchors.fill: parent
          anchors.leftMargin: Style.space(10)
          spacing: Style.space(6)

          Image {
            anchors.verticalCenter: parent.verticalCenter
            width: Math.round(root.barH * 0.55)
            height: width
            sourceSize.width: width
            sourceSize.height: height
            asynchronous: true
            source: {
              if (!bar.win) return ""
              var entry = DesktopEntries.heuristicLookup(bar.win.appId)
              return entry && entry.icon ? Quickshell.iconPath(entry.icon, true) : ""
            }
          }

          Text {
            anchors.verticalCenter: parent.verticalCenter
            width: Math.max(0, bar.width - Style.space(10) - Math.round(root.barH * 0.55) - Style.space(6) * 2 - buttons.width - Style.space(4))
            textFormat: Text.PlainText
            text: bar.win ? (bar.win.title || bar.win.appId) : ""
            elide: Text.ElideRight
            color: root.foreground
            font.family: Style.font.family
            font.pixelSize: Style.font.body
          }

          Row {
            id: buttons
            anchors.verticalCenter: parent.verticalCenter
            Repeater {
              model: [
                { icon: bar.win && bar.win.floating ? "󰕮" : "󰖲", action: "float" },
                { icon: "󰊓", action: "fullscreen" },
                { icon: "󰋜", action: "home" },
                { icon: "󰖭", action: "close" }
              ]
              delegate: Rectangle {
                id: btn
                required property var modelData
                width: root.button
                height: root.barH
                color: btnArea.pressed ? Util.alpha(root.foreground, 0.15) : "transparent"
                radius: Style.cornerRadius
                Text {
                  anchors.centerIn: parent
                  textFormat: Text.PlainText
                  text: btn.modelData.icon
                  color: btn.modelData.action === "close" ? Commons.Color.urgent : root.foreground
                  font.family: Style.font.family
                  font.pixelSize: Math.round(root.barH * 0.42)
                }
                MouseArea {
                  id: btnArea
                  anchors.fill: parent
                  onClicked: {
                    var a = bar.address
                    bar.expanded = false
                    if (btn.modelData.action === "float") root.toggleFloating(a)
                    else if (btn.modelData.action === "fullscreen") root.fullscreen(a)
                    else if (btn.modelData.action === "home") root.goHome()
                    else root.closeWindow(a)
                  }
                }
              }
            }
          }
        }
      }

      // Tap to open or fold the bar; drag to move the window. Touch arrives
      // as a pointer here, held by this surface for the whole drag, so the
      // finger's place on screen is this surface's margin plus the point.
      MouseArea {
        id: grab
        // Under the buttons when open: they take their own taps.
        z: -1
        anchors.fill: parent
        preventStealing: true
        property real pressX: 0
        property real pressY: 0
        property var start: null
        property bool moved: false

        onPressed: function(mouse) {
          bar.frozen = { x: bar.rect.x, y: bar.rect.y, w: bar.rect.w, h: bar.rect.h }
          pressX = bar.margins.left + mouse.x
          pressY = bar.margins.top + mouse.y
          moved = false
          start = null
          bar.touched()
        }
        onPositionChanged: function(mouse) {
          var gx = bar.margins.left + mouse.x
          var gy = bar.margins.top + mouse.y
          if (!moved && Math.hypot(gx - pressX, gy - pressY) < 12) return
          if (!moved) {
            moved = true
            var wasTiled = !!bar.win && !bar.win.floating
            start = root.dragStart(bar.address, gx, gy)
            if (!start) return
            // A tiled window just jumped to sit under the finger: measure from
            // here. A floating one keeps the press point, so it moves 1:1.
            if (wasTiled) {
              pressX = gx
              pressY = gy
            }
          }
          if (start) root.dragMove(start, gx - pressX, gy - pressY, gx, gy)
        }
        onReleased: {
          bar.frozen = null
          if (moved) {
            root.dragEnd()
            bar.expanded = false
          } else {
            root.focusWindow(bar.address)
            bar.expanded = !bar.expanded
            if (bar.expanded) collapse.restart()
          }
          start = null
          moved = false
        }
        onCanceled: {
          bar.frozen = null
          if (moved) root.dragEnd()
          moved = false
          start = null
        }
      }
    }
  }
}
