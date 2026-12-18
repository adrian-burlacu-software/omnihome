// SPDX-License-Identifier: MIT
.pragma library

// Pure state, filtering, ranking, validation, and streaming-progress logic for
// the Omdroid App Store (omdroid.store). No QML imports so Node.js CI tests
// exercise the exact same code.

var TABS = [
  { id: "discover", label: "Discover", glyph: "󰓎" },
  { id: "browse", label: "Browse", glyph: "󰀻" },
  { id: "webapps", label: "Web Apps", glyph: "󰖟" },
  { id: "installed", label: "Installed", glyph: "󰄬" },
  { id: "updates", label: "Updates", glyph: "󰚰" },
  { id: "aur", label: "AUR", glyph: "󰣇" }
]

// Core runtime & graphics packages that must never be uninstalled with a
// single touch tap inside the GUI store.
var PROTECTED_PACKAGES = {
  "omdroid-graphics-runtime": true,
  "hyprland": true,
  "aquamarine": true,
  "quickshell": true,
  "cage": true,
  "mesa": true,
  "glibc": true,
  "bash": true,
  "coreutils": true,
  "pacman": true,
  "pacman-contrib": true,
  "python": true,
  "dbus": true,
  "systemd-libs": true,
  "filesystem": true,
  "base": true,
  "omarchy-keyring": true,
  "archlinux-keyring": true,
  "archlinuxarm-keyring": true
}

function isProtectedPackage(pkgName) {
  return !!PROTECTED_PACKAGES[String(pkgName || "").toLowerCase()]
}

function formatBytes(bytes) {
  var n = Number(bytes)
  if (!isFinite(n) || n <= 0) return ""
  var units = ["B", "KB", "MB", "GB"]
  var idx = 0
  while (n >= 1024 && idx < units.length - 1) {
    n /= 1024
    idx++
  }
  return (idx === 0 ? Math.round(n) : n.toFixed(n >= 10 ? 0 : 1)) + " " + units[idx]
}

function sourceLabel(item) {
  if (!item) return ""
  if (item.kind === "webapp") return "Web App"
  var repo = String(item.repo || item.source || "").toLowerCase()
  if (repo === "aur") return "AUR (Build)"
  if (repo === "omarchy") return "Omarchy"
  if (repo === "extra") return "Arch ARM"
  if (repo === "core") return "Arch Core"
  return repo ? repo.toUpperCase() : "Package"
}

function ctaState(item, activeTask) {
  if (!item) return { action: "none", label: "", busy: false }
  if (activeTask && activeTask.running && activeTask.targetId === item.id) {
    return { action: "busy", label: activeTask.verbLabel || "Working…", busy: true }
  }
  if (item.hasUpdate) {
    return { action: "update", label: "Update", busy: false }
  }
  if (item.installed) {
    if (item.desktopId) return { action: "open", label: "Open", busy: false }
    return { action: "installed", label: "Installed", busy: false }
  }
  if (item.kind === "webapp") {
    return { action: "webapp-install", label: "Add", busy: false }
  }
  return { action: "install", label: "Install", busy: false }
}

function scoreItem(item, queryLower) {
  if (!queryLower) return (item.featured ? 100 : 0) + (item.installed ? 20 : 0)
  var id = String(item.id || "").toLowerCase()
  var name = String(item.name || "").toLowerCase()
  var summary = String(item.summary || item.description || "").toLowerCase()
  var cat = String(item.category || "").toLowerCase()
  if (id === queryLower || name === queryLower) return 1000 + (item.featured ? 50 : 0)
  if (name.indexOf(queryLower) === 0 || id.indexOf(queryLower) === 0) return 700 + (item.featured ? 50 : 0)
  if (name.indexOf(queryLower) >= 0 || id.indexOf(queryLower) >= 0) return 450 + (item.featured ? 50 : 0)
  if (cat.indexOf(queryLower) >= 0) return 260 + (item.featured ? 40 : 0)
  if (summary.indexOf(queryLower) >= 0) return 150 + (item.featured ? 30 : 0)
  return -1
}

function filterItems(items, options) {
  var list = Array.isArray(items) ? items : []
  var opts = options || {}
  var q = String(opts.query || "").trim().toLowerCase()
  var category = String(opts.category || "all").toLowerCase()
  var limit = opts.limit > 0 ? opts.limit : 120
  var scored = []

  for (var i = 0; i < list.length; i++) {
    var item = list[i]
    if (!item) continue
    if (category !== "all" && String(item.category || "").toLowerCase() !== category) continue
    var score = scoreItem(item, q)
    if (score < 0) continue
    scored.push({ item: item, score: score, idx: i })
  }

  scored.sort(function(a, b) {
    if (b.score !== a.score) return b.score - a.score
    if (q) return String(a.item.name || a.item.id).localeCompare(String(b.item.name || b.item.id))
    return a.idx - b.idx
  })

  var out = []
  var max = Math.min(limit, scored.length)
  for (var j = 0; j < max; j++) out.push(scored[j].item)
  return out
}

function validateWebApp(name, url, icon) {
  var cleanName = String(name || "").trim()
  var cleanUrl = String(url || "").trim()
  var cleanIcon = String(icon || "").trim()
  if (!cleanName) return { ok: false, error: "Enter a name for the web app." }
  if (cleanName.length > 80) return { ok: false, error: "App name must be 80 characters or shorter." }
  if (cleanName.indexOf("/") >= 0 || cleanName.indexOf("..") >= 0 || /[\u0000-\u001f\u007f]/.test(cleanName)) {
    return { ok: false, error: "App name cannot contain '/', '..', or control characters." }
  }
  if (!cleanUrl) return { ok: false, error: "Enter a website URL." }
  if (!/^https?:\/\//i.test(cleanUrl)) cleanUrl = "https://" + cleanUrl
  if (!/^https?:\/\/[^\s\u0000-\u001f\u007f]+$/i.test(cleanUrl)) {
    return { ok: false, error: "URL must start with http:// or https:// and contain no spaces." }
  }
  if (cleanIcon && /[\s\u0000-\u001f\u007f]/.test(cleanIcon)) {
    return { ok: false, error: "Icon name or URL cannot contain spaces." }
  }
  return { ok: true, name: cleanName, url: cleanUrl, icon: cleanIcon }
}

function emptyTask() {
  return {
    running: false,
    targetId: "",
    targetName: "",
    action: "",
    verbLabel: "",
    phase: "",
    progress: -1,
    logs: [],
    ok: null,
    error: "",
    desktopId: ""
  }
}

function startTask(action, targetId, targetName) {
  var verbs = {
    "install": "Installing…",
    "remove": "Removing…",
    "update": "Updating…",
    "upgrade-all": "Updating…",
    "webapp-install": "Adding…",
    "webapp-remove": "Removing…"
  }
  return {
    running: true,
    targetId: String(targetId || ""),
    targetName: String(targetName || targetId || ""),
    action: String(action || ""),
    verbLabel: verbs[action] || "Working…",
    phase: "Starting…",
    progress: 0,
    logs: [],
    ok: null,
    error: "",
    desktopId: ""
  }
}

var MAX_LOG_LINES = 200

function applyStreamEvent(task, event) {
  var next = Object.assign({}, task || emptyTask())
  var logs = Array.isArray(next.logs) ? next.logs.slice() : []
  if (!event || typeof event !== "object") return next

  if (event.type === "phase") {
    if (event.phase) next.phase = String(event.phase)
    if (typeof event.progress === "number" && isFinite(event.progress)) {
      next.progress = Math.max(0, Math.min(100, Math.round(event.progress)))
    }
  } else if (event.type === "progress") {
    if (typeof event.progress === "number" && isFinite(event.progress)) {
      next.progress = Math.max(0, Math.min(100, Math.round(event.progress)))
    }
    if (event.message) next.phase = String(event.message)
  } else if (event.type === "log") {
    var line = String(event.line || "")
    if (line) {
      logs.push(line)
      if (logs.length > MAX_LOG_LINES) logs = logs.slice(logs.length - MAX_LOG_LINES)
    }
  } else if (event.type === "done") {
    next.running = false
    next.ok = true
    next.progress = 100
    next.phase = String(event.message || "Done")
    if (event.desktopId) next.desktopId = String(event.desktopId)
  } else if (event.type === "error") {
    next.running = false
    next.ok = false
    next.error = String(event.message || "Operation failed")
    next.phase = next.error
  }
  next.logs = logs
  return next
}

function parseNdjsonLine(raw) {
  var text = String(raw || "").trim()
  if (!text) return null
  try {
    var obj = JSON.parse(text)
    if (obj && typeof obj === "object" && obj.type) return obj
  } catch (e) {}
  return { type: "log", line: text }
}

function gridColumns(width) {
  var w = Number(width) || 0
  if (w >= 1060) return 3
  if (w >= 620) return 2
  return 1
}

if (typeof module !== "undefined" && module.exports) {
  module.exports = {
    TABS: TABS,
    PROTECTED_PACKAGES: PROTECTED_PACKAGES,
    isProtectedPackage: isProtectedPackage,
    formatBytes: formatBytes,
    sourceLabel: sourceLabel,
    ctaState: ctaState,
    scoreItem: scoreItem,
    filterItems: filterItems,
    validateWebApp: validateWebApp,
    emptyTask: emptyTask,
    startTask: startTask,
    applyStreamEvent: applyStreamEvent,
    parseNdjsonLine: parseNdjsonLine,
    gridColumns: gridColumns
  }
}
