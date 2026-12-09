// SPDX-License-Identifier: MIT
// Pure logic for omnihome.windows (Titlebars.qml): which windows get a
// titlebar, where a handle or bar goes, and where a dragged window lands.
// Every rectangle is {x, y, w, h} in the monitor's logical pixels, the units
// of `hyprctl clients -j` (at, size). Node tests it through module.exports
// (docs/omarchy/tools/test-titlebars.cjs).

// Hyprland events after which the window list is read again.
var WATCH = ["openwindow", "closewindow", "movewindow", "movewindowv2", "changefloatingmode",
             "fullscreen", "workspace", "workspacev2", "activewindow", "activewindowv2",
             "windowtitle", "windowtitlev2", "focusedmon", "focusedmonv2", "monitoradded",
             "monitorremoved", "configreloaded", "minimized", "openlayer", "closelayer"]

// Shell surfaces that cover the windows: titlebars step aside while one is open.
var COVERS = ["omamobile-launcher", "omamobile-switcher", "omamobile-quicksettings"]

// The windows on a workspace that get a titlebar, from Hyprland's client
// records (lastIpcObject or `hyprctl clients -j`): mapped, shown, not full
// screen, with a size.
function windowsOn(clients, workspaceId) {
  var out = []
  for (var i = 0; i < clients.length; i++) {
    var c = clients[i] || {}
    if (!c.address || !c.at || !c.size) continue
    if (c.mapped === false || c.hidden === true) continue
    if (c.fullscreen && c.fullscreen !== 0) continue
    if (!c.workspace || c.workspace.id !== workspaceId) continue
    if (c.size[0] <= 0 || c.size[1] <= 0) continue
    out.push({
      address: String(c.address),
      x: c.at[0], y: c.at[1], w: c.size[0], h: c.size[1],
      floating: !!c.floating,
      title: String(c.title || ""),
      appId: String(c["class"] || c.initialClass || "")
    })
  }
  return out
}

// The full-screen windows on a workspace: they get only a faint handle at
// the top, whose tap leaves full screen.
function fullscreenOn(clients, workspaceId) {
  var out = []
  for (var i = 0; i < clients.length; i++) {
    var c = clients[i] || {}
    if (!c.address || !c.workspace || c.workspace.id !== workspaceId) continue
    if (c.mapped === false || c.hidden === true) continue
    if (c.fullscreen && c.fullscreen !== 0) out.push(String(c.address))
  }
  return out
}

// Hyprland's activewindowv2 data when no window has the focus ("" or ",").
function noWindow(data) {
  var d = String(data === undefined || data === null ? "" : data).trim()
  return d === "" || d === ","
}

// Whether a text-focus sensor record ("1 <hint> <purpose>" or "0") holds a field.
function recordHasField(text) {
  return /^1(\s|$)/.test(String(text || "").trim())
}

// Where the work area is: what a window alone on its tiled workspace fills,
// which already leaves out the dock and the titlebar strip. Without one, the
// screen minus the strip and the reserved edges.
function workArea(clients, screen, stripH, reserved) {
  var perWs = {}
  for (var i = 0; i < clients.length; i++) {
    var c = clients[i] || {}
    if (!c.workspace || !c.at || !c.size || c.floating || (c.fullscreen && c.fullscreen !== 0) || c.hidden) continue
    var id = c.workspace.id
    perWs[id] = perWs[id] ? perWs[id].concat([c]) : [c]
  }
  for (var ws in perWs) {
    if (perWs[ws].length !== 1) continue
    var t = perWs[ws][0]
    if (t.at[1] >= stripH) return { x: t.at[0], y: t.at[1], w: t.size[0], h: t.size[1] }
  }
  var r = reserved || [0, 0, 0, 0]
  var top = Math.max(stripH, r[1])
  return { x: r[0], y: top, w: screen.w - r[0] - r[2], h: screen.h - top - r[3] }
}

// The handle (collapsed) or bar (expanded) for a window. A handle sits in the
// strip just above the window; a window at the very top gets it inside.
function handleRect(win, stripH, handleW, barH, expanded) {
  var above = win.y - stripH >= 0 ? win.y - stripH : win.y
  if (expanded) return { x: win.x, y: above, w: win.w, h: barH }
  var w = Math.min(handleW, win.w)
  return { x: Math.round(win.x + (win.w - w) / 2), y: above, w: w, h: stripH }
}

// A drag's window position: the start moved by the finger, kept on screen
// far enough that its handle can always be reached again.
function dragPos(start, dx, dy, screen, stripH, keep) {
  var k = keep || 64
  var x = Math.round(start.x + dx)
  var y = Math.round(start.y + dy)
  x = Math.max(k - start.w, Math.min(screen.w - k, x))
  y = Math.max(stripH, Math.min(screen.h - k, y))
  return { x: x, y: y }
}

// Where letting go puts the window: "top" (full screen again, tiled), "left"
// or "right" (that half), or "" (where it is).
function snapTarget(px, py, screen, edge) {
  var e = edge || 28
  if (py <= e) return "top"
  if (px <= e) return "left"
  if (px >= screen.w - e) return "right"
  return ""
}

// Layers whose search field must not raise the phone's keyboard as they open:
// the Omarchy menu and the image picker are made to be tapped on a phone.
var NO_KEYBOARD_LAYERS = ["omarchy-menu", "omarchy-image-selector"]

// The open keyboardless layers after one opened or closed (a new list each time,
// so a QML property bound to it updates).
function withLayer(open, ns, opened) {
  var next = (open || []).filter(function (n) { return n !== ns })
  if (opened) next.push(ns)
  return next
}

function snapRect(target, area) {
  var half = Math.floor(area.w / 2)
  if (target === "left") return { x: area.x, y: area.y, w: half, h: area.h }
  if (target === "right") return { x: area.x + half, y: area.y, w: area.w - half, h: area.h }
  if (target === "top") return { x: area.x, y: area.y, w: area.w, h: area.h }
  return null
}

// A tiled window that starts floating: most of the work area, centred on
// the finger's x and hanging just under it, on screen.
function floatRect(area, fingerX, fingerY, stripH) {
  var w = Math.round(area.w * 0.86)
  var h = Math.round(area.h * 0.7)
  var x = Math.round(Math.max(area.x, Math.min(area.x + area.w - w, fingerX - w / 2)))
  var y = Math.round(Math.max(area.y, Math.min(area.y + area.h - h, fingerY + stripH / 2)))
  return { x: x, y: y, w: w, h: h }
}

if (typeof module !== "undefined") {
  module.exports = { WATCH: WATCH, COVERS: COVERS, windowsOn: windowsOn, fullscreenOn: fullscreenOn, noWindow: noWindow, recordHasField: recordHasField, workArea: workArea, handleRect: handleRect,
                     NO_KEYBOARD_LAYERS: NO_KEYBOARD_LAYERS, withLayer: withLayer,
                     dragPos: dragPos, snapTarget: snapTarget, snapRect: snapRect, floatRect: floatRect }
}
