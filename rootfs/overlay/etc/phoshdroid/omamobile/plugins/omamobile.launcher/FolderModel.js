// SPDX-License-Identifier: MIT
// Omnihome: folders in the app drawer. Pure logic; Launcher.qml draws it and
// node tests it (docs/omarchy/tools/test-drawer-folders.cjs).
//
// Saved in ~/.config/omamobile/drawer-folders.json, beside the home screen's
// home.json:
//
//   { "version": 1, "nextId": 3,
//     "folders": [ { "id": "f1", "name": "Android", "apps": ["omnihome-android-…", "foot"] } ] }
//
// `apps` are desktop entry ids in the folder's own order. An app is in at
// most one folder. The drawer lists the folders first, in their order, then
// every app in no folder. A search ignores folders and finds every app.

var VERSION = 1
var MAX_NAME = 40

function empty() { return { version: VERSION, nextId: 1, folders: [] } }

function cleanName(name) {
  var s = String(name === undefined || name === null ? "" : name).replace(/[\u0000-\u001f\u007f]/g, " ").trim()
  return s.slice(0, MAX_NAME) || "Folder"
}

// File text -> a clean state; anything unreadable is an empty one.
function parse(text) {
  var data
  try { data = JSON.parse(text) } catch (e) { return empty() }
  if (!data || data.version !== VERSION || !Array.isArray(data.folders)) return empty()
  var seenApp = {}, seenId = {}, folders = [], maxId = 0
  for (var i = 0; i < data.folders.length; i++) {
    var f = data.folders[i] || {}
    var id = String(f.id || "")
    if (!/^f[0-9]+$/.test(id) || seenId[id]) continue
    seenId[id] = true
    maxId = Math.max(maxId, Number(id.slice(1)))
    var apps = []
    var list = Array.isArray(f.apps) ? f.apps : []
    for (var j = 0; j < list.length; j++) {
      var a = String(list[j] || "")
      if (!a || seenApp[a]) continue
      seenApp[a] = true
      apps.push(a)
    }
    folders.push({ id: id, name: cleanName(f.name), apps: apps })
  }
  var next = Number(data.nextId)
  return { version: VERSION, nextId: Math.max(isFinite(next) ? next : 1, maxId + 1), folders: folders }
}

function serialize(state) { return JSON.stringify(state, null, 2) + "\n" }

function folderOf(state, appId) {
  for (var i = 0; i < state.folders.length; i++)
    if (state.folders[i].apps.indexOf(appId) >= 0) return state.folders[i].id
  return ""
}

function find(state, folderId) {
  for (var i = 0; i < state.folders.length; i++) if (state.folders[i].id === folderId) return state.folders[i]
  return null
}

// The drawer's list: folders (with their installed apps) and then the apps
// in no folder, both as rows { kind, … }. idOf(entry) is the entry's id.
function arrange(state, entries, idOf) {
  var byId = {}
  for (var i = 0; i < entries.length; i++) byId[idOf(entries[i])] = entries[i]
  var rows = [], inFolder = {}
  for (var f = 0; f < state.folders.length; f++) {
    var folder = state.folders[f], apps = []
    for (var a = 0; a < folder.apps.length; a++) {
      var e = byId[folder.apps[a]]
      if (e) { apps.push(e); inFolder[folder.apps[a]] = true }
    }
    rows.push({ kind: "folder", id: folder.id, name: folder.name, apps: apps })
  }
  for (var k = 0; k < entries.length; k++)
    if (!inFolder[idOf(entries[k])]) rows.push({ kind: "app", entry: entries[k] })
  return rows
}

function copy(state) { return JSON.parse(JSON.stringify(state)) }

// Take apps out of every folder.
function without(state, appIds) {
  var s = copy(state)
  for (var i = 0; i < s.folders.length; i++)
    s.folders[i].apps = s.folders[i].apps.filter(function(a) { return appIds.indexOf(a) < 0 })
  return s
}

// A new folder holding appIds (moved out of any other). -> { state, id }
function create(state, name, appIds) {
  var s = without(state, appIds || [])
  var id = "f" + s.nextId
  s.nextId += 1
  s.folders.push({ id: id, name: cleanName(name), apps: (appIds || []).slice() })
  return { state: s, id: id }
}

// Put apps into a folder, at its end, moving them out of any other.
function add(state, folderId, appIds) {
  if (!find(state, folderId)) return state
  var s = without(state, appIds)
  var f = find(s, folderId)
  for (var i = 0; i < appIds.length; i++) if (f.apps.indexOf(appIds[i]) < 0) f.apps.push(appIds[i])
  return s
}

// The folder holds exactly appIds afterwards (the picker's Done), in the
// folder's old order for apps it kept and then the new ones.
function setApps(state, folderId, appIds) {
  var old = find(state, folderId)
  if (!old) return state
  var kept = old.apps.filter(function(a) { return appIds.indexOf(a) >= 0 })
  var added = appIds.filter(function(a) { return kept.indexOf(a) < 0 })
  var s = without(state, appIds)
  var f = find(s, folderId)
  f.apps = kept.concat(added)
  return s
}

function remove(state, folderId, appId) {
  var s = copy(state)
  var f = find(s, folderId)
  if (f) f.apps = f.apps.filter(function(a) { return a !== appId })
  return s
}

function rename(state, folderId, name) {
  var s = copy(state)
  var f = find(s, folderId)
  if (f) f.name = cleanName(name)
  return s
}

// The folder goes; its apps go back to the drawer.
function drop(state, folderId) {
  var s = copy(state)
  s.folders = s.folders.filter(function(f) { return f.id !== folderId })
  return s
}

// Android apps are the ones Omnihome's host exported (their ids start
// omnihome-android-); everything else is the desktop's own.
function isAndroid(appId) { return String(appId).indexOf("omnihome-android-") === 0 }

if (typeof module !== "undefined") {
  module.exports = { VERSION: VERSION, empty: empty, parse: parse, serialize: serialize, folderOf: folderOf, find: find,
                     arrange: arrange, create: create, add: add, setApps: setApps, remove: remove, rename: rename,
                     drop: drop, isAndroid: isAndroid, cleanName: cleanName }
}
