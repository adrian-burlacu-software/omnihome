// SPDX-License-Identifier: MIT
import QtQuick
import QtQuick.Layouts
import Quickshell
import Quickshell.Io
import "StoreModel.js" as Model

// Shared touch-friendly Omdroid App Store view and backend orchestration.
// Hosted inside Store.qml's shell overlay in Omarchy Desktop/Mobile shells and
// inside StoreWindow.qml's FloatingWindow when launched standalone from Home.
Item {
  id: root

  property bool opened: false
  property bool standalone: false

  // Theme & typography tokens injected by Store.qml (qs.Commons) or StoreWindow.qml.
  property color bg: "#1a1b26"
  property color surfaceBg: "#1a1b26"
  property color fg: "#c0caf5"
  property color accent: "#7aa2f7"
  property color urgent: "#f7768e"
  property string fontFamily: "monospace"
  property int fontBody: 14
  property int fontBodySmall: 12
  property int fontTitle: 16
  property int fontHeading: 18
  property int cornerRadius: 12
  property int spaceXs: 4
  property int spaceSm: 6
  property int spaceMd: 8
  property int spaceLg: 12
  property int spaceXl: 14
  property int spaceXxl: 18
  property int touchSize: 46
  property int animMs: 160

  signal dismissRequested()
  signal catalogMutated()

  readonly property string backendScript: String(Qt.resolvedUrl("store-backend.py")).replace(/^file:\/\//, "")

  function alpha(c, a) {
    return Qt.rgba(c.r, c.g, c.b, a)
  }

  readonly property color dimFg: alpha(fg, 0.68)
  readonly property color cardBg: alpha(fg, 0.06)
  readonly property color cardBorder: alpha(fg, 0.14)
  readonly property int pad: spaceLg
  readonly property int columns: Model.gridColumns(width - pad * 2)

  property string activeTab: "discover"
  property string activeCategory: "all"
  property string searchQuery: ""
  property bool loadingCatalog: false
  property bool loadingSearch: false
  property bool loadingUpdates: false
  property bool showLogs: false
  property bool showWebAppForm: false

  property var categories: []
  property var featuredItems: []
  property var webAppItems: []
  property var installedItems: []
  property var searchItems: []
  property var updateItems: []
  property int repoCount: 0
  property int installedCount: 0
  property bool graphicsGuard: true
  property bool aurAvailable: true
  property string searchWarning: ""
  property string updatesWarning: ""
  property string toastText: ""

  property var selectedItem: null
  property bool confirmRemove: false
  property var activeTask: Model.emptyTask()

  // Custom Web App form fields.
  property string webAppName: ""
  property string webAppUrl: ""
  property string webAppIcon: ""
  property string webAppFormError: ""

  // ---------------------------------------------------------------- lifecycle

  function open(payloadJson) {
    var payload = {}
    try { payload = JSON.parse(payloadJson || "{}") || {} } catch (e) {}
    if (payload.tab) activeTab = String(payload.tab)
    if (payload.query !== undefined) searchQuery = String(payload.query)
    selectedItem = null
    confirmRemove = false
    opened = true
    refreshCatalog(false)
    if (activeTab === "updates") checkUpdates()
    else if (activeTab === "browse" || activeTab === "aur") runSearch()
  }

  function close() {
    opened = false
    selectedItem = null
    confirmRemove = false
  }

  function dismiss() {
    close()
    dismissRequested()
  }

  function handleBack() {
    if (!opened) return false
    if (selectedItem) { selectedItem = null; confirmRemove = false; return true }
    if (showWebAppForm) { showWebAppForm = false; webAppFormError = ""; return true }
    if (searchQuery.length > 0) { searchQuery = ""; return true }
    dismiss()
    return true
  }

  function statusObject() {
    return {
      opened: root.opened,
      tab: root.activeTab,
      repoCount: root.repoCount,
      installedCount: root.installedCount,
      updates: root.updateItems.length,
      running: root.activeTask.running
    }
  }

  function flash(msg) {
    toastText = String(msg || "")
    if (toastText) toastTimer.restart()
  }

  Timer { id: toastTimer; interval: 3200; onTriggered: root.toastText = "" }

  // ---------------------------------------------------------------- backend IPC

  function refreshCatalog(forceRefresh) {
    if (catalogProc.running) return
    loadingCatalog = true
    var argv = ["python3", backendScript, "catalog"]
    if (forceRefresh) argv.push("--refresh")
    catalogProc.command = argv
    catalogProc.running = true
  }

  Process {
    id: catalogProc
    stdout: StdioCollector {
      waitForEnd: true
      onStreamFinished: {
        root.loadingCatalog = false
        try {
          var data = JSON.parse(text || "{}")
          root.categories = data.categories || []
          root.featuredItems = data.featured || []
          root.webAppItems = data.webapps || []
          root.installedItems = data.installed || []
          root.repoCount = Number(data.repoCount || 0)
          root.installedCount = Number(data.installedCount || 0)
          root.graphicsGuard = data.graphicsGuard !== false
          root.aurAvailable = data.aurAvailable !== false
          root.syncSelectedItem()
        } catch (e) {
          root.flash("Could not load catalog")
        }
      }
    }
    onExited: root.loadingCatalog = false
  }

  function syncSelectedItem() {
    if (!selectedItem) return
    var id = selectedItem.id
    var pools = [featuredItems, webAppItems, installedItems, searchItems, updateItems]
    for (var p = 0; p < pools.length; p++) {
      var list = pools[p] || []
      for (var i = 0; i < list.length; i++) {
        if (list[i] && list[i].id === id) {
          selectedItem = list[i]
          return
        }
      }
    }
  }

  function scheduleSearch() {
    if (activeTab === "browse" || activeTab === "aur") searchDebounce.restart()
  }

  Timer { id: searchDebounce; interval: 220; onTriggered: root.runSearch() }

  function runSearch() {
    if (activeTab !== "browse" && activeTab !== "aur") return
    var q = searchQuery.trim()
    if (activeTab === "aur" && q.length < 2) {
      searchItems = []
      searchWarning = "Type at least 2 characters to search the AUR."
      return
    }
    searchProc.running = false
    loadingSearch = true
    searchWarning = ""
    searchProc.command = [
      "python3", backendScript, "search",
      "--source", activeTab === "aur" ? "aur" : "repo",
      "--limit", "80",
      "--", q
    ]
    searchProc.running = true
  }

  Process {
    id: searchProc
    stdout: StdioCollector {
      waitForEnd: true
      onStreamFinished: {
        root.loadingSearch = false
        try {
          var data = JSON.parse(text || "{}")
          root.searchItems = data.results || []
          root.searchWarning = data.warning || ""
          root.syncSelectedItem()
        } catch (e) {
          root.searchWarning = "Search failed"
        }
      }
    }
    onExited: root.loadingSearch = false
  }

  function checkUpdates() {
    if (updatesProc.running) return
    loadingUpdates = true
    updatesWarning = ""
    updatesProc.command = ["python3", backendScript, "updates"]
    updatesProc.running = true
  }

  Process {
    id: updatesProc
    stdout: StdioCollector {
      waitForEnd: true
      onStreamFinished: {
        root.loadingUpdates = false
        try {
          var data = JSON.parse(text || "{}")
          root.updateItems = data.updates || []
          root.graphicsGuard = data.graphicsGuard !== false
          root.updatesWarning = data.warning || ""
        } catch (e) {
          root.updatesWarning = "Could not check updates"
        }
      }
    }
    onExited: root.loadingUpdates = false
  }

  // ---------------------------------------------------------------- actions

  function startBackendTask(action, targetId, targetName, argv) {
    if (taskProc.running) {
      flash("Wait for the current task to finish or cancel it first.")
      return
    }
    showLogs = false
    activeTask = Model.startTask(action, targetId, targetName)
    taskProc.command = argv
    taskProc.running = true
  }

  function cancelActiveTask() {
    if (!taskProc.running) return
    taskProc.running = false
    activeTask = Model.applyStreamEvent(activeTask, { type: "error", message: "Cancelled" })
    flash("Operation cancelled")
  }

  Process {
    id: taskProc
    stdout: SplitParser {
      onRead: function(line) {
        var ev = Model.parseNdjsonLine(line)
        if (!ev) return
        root.activeTask = Model.applyStreamEvent(root.activeTask, ev)
      }
    }
    onExited: function(code) {
      if (root.activeTask.running) {
        if (code === 0) root.activeTask = Model.applyStreamEvent(root.activeTask, { type: "done", message: "Done" })
        else root.activeTask = Model.applyStreamEvent(root.activeTask, { type: "error", message: "Exited with code " + code })
      }
      if (root.activeTask.ok) {
        var doneMsg = root.activeTask.phase || "Done"
        if (root.standalone && (root.activeTask.action === "install" || root.activeTask.action === "webapp-install")) {
          doneMsg = doneMsg + " — open from Omdroid Home"
        }
        root.flash(doneMsg)
        root.catalogMutated()
        root.refreshCatalog(true)
        if (root.activeTab === "updates") root.checkUpdates()
        else if (root.activeTab === "browse" || root.activeTab === "aur") root.runSearch()
      } else if (root.activeTask.error) {
        root.flash(root.activeTask.error)
      }
    }
  }

  Process {
    id: launchProc
    running: false
  }

  function launchDesktopApp(desktopId, itemName) {
    if (!desktopId) return
    if (standalone) {
      flash((itemName || desktopId) + " is installed — open it from Omdroid Home.")
      return
    }
    launchProc.running = false
    launchProc.command = ["python3", backendScript, "launch", "--", String(desktopId)]
    launchProc.running = true
    dismiss()
  }

  function itemCta(item) {
    var state = Model.ctaState(item, activeTask)
    if (standalone && state.action === "open") {
      return { action: "installed", label: "Installed", busy: false }
    }
    return state
  }

  function performPrimaryAction(item) {
    if (!item) return
    var state = itemCta(item)
    if (state.action === "open") {
      launchDesktopApp(item.desktopId, item.name || item.id)
    } else if (state.action === "install") {
      var src = (item.repo === "aur" || item.source === "aur") ? "aur" : "repo"
      startBackendTask("install", item.id, item.name, ["python3", backendScript, "install", "--source", src, "--", item.id])
    } else if (state.action === "update") {
      startBackendTask("update", item.id, item.name, ["python3", backendScript, "upgrade", "--", item.id])
    } else if (state.action === "webapp-install") {
      var argv = ["python3", backendScript, "webapp-install", "--", item.name, item.url]
      if (item.icon) argv.push(item.icon)
      startBackendTask("webapp-install", item.id, item.name, argv)
    }
  }

  function performRemove(item) {
    if (!item) return
    confirmRemove = false
    if (item.kind === "webapp") {
      startBackendTask("webapp-remove", item.id, item.name, ["python3", backendScript, "webapp-remove", "--", item.name])
    } else {
      if (Model.isProtectedPackage(item.id)) {
        flash(item.id + " is a protected system package.")
        return
      }
      startBackendTask("remove", item.id, item.name, ["python3", backendScript, "remove", "--", item.id])
    }
  }

  function submitCustomWebApp() {
    var v = Model.validateWebApp(webAppName, webAppUrl, webAppIcon)
    if (!v.ok) {
      webAppFormError = v.error
      return
    }
    webAppFormError = ""
    showWebAppForm = false
    var argv = ["python3", backendScript, "webapp-install", "--", v.name, v.url]
    if (v.icon) argv.push(v.icon)
    startBackendTask("webapp-install", "webapp:" + v.name.toLowerCase(), v.name, argv)
    webAppName = ""
    webAppUrl = ""
    webAppIcon = ""
  }

  // Computed list for current tab & query.
  readonly property var visibleItems: {
    if (activeTab === "discover") {
      return Model.filterItems(featuredItems, { query: searchQuery, category: activeCategory, limit: 80 })
    }
    if (activeTab === "webapps") {
      return Model.filterItems(webAppItems, { query: searchQuery, category: activeCategory, limit: 80 })
    }
    if (activeTab === "installed") {
      return Model.filterItems(installedItems, { query: searchQuery, category: "all", limit: 200 })
    }
    if (activeTab === "updates") {
      return Model.filterItems(updateItems, { query: searchQuery, category: "all", limit: 200 })
    }
    if (activeTab === "browse" || activeTab === "aur") {
      return searchItems
    }
    return []
  }

  onActiveTabChanged: {
    confirmRemove = false
    if (activeTab === "updates") checkUpdates()
    else if (activeTab === "browse" || activeTab === "aur") runSearch()
  }

  onSearchQueryChanged: scheduleSearch()

  // ---------------------------------------------------------------- UI surface

  Item {
    id: container
    anchors.fill: parent
    focus: root.opened
    Keys.onEscapePressed: root.handleBack()

    ColumnLayout {
      anchors.fill: parent
      anchors.margins: root.pad
      spacing: root.spaceMd

      // ---- Top bar: title, refresh, close ----
      RowLayout {
        Layout.fillWidth: true
        spacing: root.spaceSm

        Text {
          textFormat: Text.PlainText
          text: "󰏖"
          color: root.accent
          font.family: root.fontFamily
          font.pixelSize: root.fontHeading + 4
        }
        ColumnLayout {
          Layout.fillWidth: true
          spacing: 0
          Text {
            textFormat: Text.PlainText
            text: "App Store"
            color: root.fg
            font.family: root.fontFamily
            font.pixelSize: root.fontHeading
            font.bold: true
          }
          Text {
            textFormat: Text.PlainText
            text: root.repoCount > 0
              ? (root.repoCount + " ARM64 packages · " + root.installedCount + " installed")
              : "ARM64 packages & Web Apps"
            color: root.dimFg
            font.family: root.fontFamily
            font.pixelSize: root.fontBodySmall
            elide: Text.ElideRight
            Layout.fillWidth: true
          }
        }

        // Refresh button
        Rectangle {
          Layout.preferredWidth: root.touchSize
          Layout.preferredHeight: root.touchSize
          radius: Math.min(root.cornerRadius, width / 2)
          color: refreshArea.pressed ? root.alpha(root.accent, 0.25) : root.cardBg
          border.width: 1
          border.color: root.cardBorder
          Text {
            anchors.centerIn: parent
            textFormat: Text.PlainText
            text: "󰑐"
            color: root.fg
            font.family: root.fontFamily
            font.pixelSize: root.fontTitle
          }
          MouseArea {
            id: refreshArea
            anchors.fill: parent
            onClicked: {
              root.refreshCatalog(true)
              if (root.activeTab === "updates") root.checkUpdates()
              else if (root.activeTab === "browse" || root.activeTab === "aur") root.runSearch()
            }
          }
        }

        // Close button
        Rectangle {
          Layout.preferredWidth: root.touchSize
          Layout.preferredHeight: root.touchSize
          radius: Math.min(root.cornerRadius, width / 2)
          color: closeArea.pressed ? root.alpha(root.urgent, 0.28) : root.cardBg
          border.width: 1
          border.color: root.cardBorder
          Text {
            anchors.centerIn: parent
            textFormat: Text.PlainText
            text: "󰅖"
            color: root.fg
            font.family: root.fontFamily
            font.pixelSize: root.fontTitle
          }
          MouseArea {
            id: closeArea
            anchors.fill: parent
            onClicked: root.dismiss()
          }
        }
      }

      // ---- Search bar ----
      Rectangle {
        Layout.fillWidth: true
        Layout.preferredHeight: Math.max(46, root.touchSize)
        radius: Math.min(root.cornerRadius, 12)
        color: root.cardBg
        border.width: searchInput.activeFocus ? 2 : 1
        border.color: searchInput.activeFocus ? root.accent : root.cardBorder

        RowLayout {
          anchors.fill: parent
          anchors.leftMargin: root.spaceMd
          anchors.rightMargin: root.spaceXs
          spacing: root.spaceSm

          Text {
            textFormat: Text.PlainText
            text: "󰍉"
            color: root.dimFg
            font.family: root.fontFamily
            font.pixelSize: root.fontTitle
          }
          Item {
            Layout.fillWidth: true
            Layout.fillHeight: true
            Text {
              anchors.verticalCenter: parent.verticalCenter
              anchors.left: parent.left
              anchors.right: parent.right
              visible: searchInput.text.length === 0
              textFormat: Text.PlainText
              text: root.activeTab === "aur"
                ? "Search AUR packages (builds via yay)…"
                : root.activeTab === "webapps"
                  ? "Search web apps…"
                  : "Search apps & Arch ARM packages…"
              color: root.dimFg
              font.family: root.fontFamily
              font.pixelSize: root.fontBody
              elide: Text.ElideRight
            }
            TextInput {
              id: searchInput
              anchors.fill: parent
              verticalAlignment: TextInput.AlignVCenter
              color: root.fg
              selectionColor: root.alpha(root.accent, 0.35)
              selectedTextColor: root.fg
              font.family: root.fontFamily
              font.pixelSize: root.fontBody
              clip: true
              text: root.searchQuery
              onTextEdited: root.searchQuery = text
              onAccepted: root.runSearch()
            }
          }
          Rectangle {
            visible: root.searchQuery.length > 0
            Layout.preferredWidth: 36
            Layout.preferredHeight: 36
            radius: 18
            color: clearArea.pressed ? root.alpha(root.fg, 0.2) : "transparent"
            Text {
              anchors.centerIn: parent
              textFormat: Text.PlainText
              text: "󰅖"
              color: root.dimFg
              font.family: root.fontFamily
              font.pixelSize: root.fontBody
            }
            MouseArea {
              id: clearArea
              anchors.fill: parent
              onClicked: { root.searchQuery = ""; searchInput.text = "" }
            }
          }
        }
      }

      // ---- Navigation tabs (horizontally scrollable for phones) ----
      Flickable {
        Layout.fillWidth: true
        Layout.preferredHeight: root.touchSize
        contentWidth: tabRow.implicitWidth
        contentHeight: height
        clip: true
        flickableDirection: Flickable.HorizontalFlick

        Row {
          id: tabRow
          height: parent.height
          spacing: root.spaceSm

          Repeater {
            model: Model.TABS
            delegate: Rectangle {
              required property var modelData
              readonly property bool current: root.activeTab === modelData.id
              readonly property int badgeCount: modelData.id === "updates" ? root.updateItems.length : 0
              height: root.touchSize
              width: tabContent.implicitWidth + root.spaceXl
              radius: Math.min(root.cornerRadius, height / 2)
              color: current ? root.accent : (tabArea.pressed ? root.alpha(root.fg, 0.14) : root.cardBg)
              border.width: current ? 0 : 1
              border.color: root.cardBorder

              Row {
                id: tabContent
                anchors.centerIn: parent
                spacing: root.spaceXs
                Text {
                  textFormat: Text.PlainText
                  text: modelData.glyph
                  color: current ? root.bg : root.fg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontBody
                }
                Text {
                  textFormat: Text.PlainText
                  text: badgeCount > 0 ? (modelData.label + " (" + badgeCount + ")") : modelData.label
                  color: current ? root.bg : root.fg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontBody
                  font.bold: current
                }
              }
              MouseArea {
                id: tabArea
                anchors.fill: parent
                onClicked: root.activeTab = modelData.id
              }
            }
          }
        }
      }

      // ---- Category chips (Discover & Web Apps) ----
      Flickable {
        visible: (root.activeTab === "discover" || root.activeTab === "webapps") && root.categories.length > 0
        Layout.fillWidth: true
        Layout.preferredHeight: 38
        contentWidth: catRow.implicitWidth
        contentHeight: height
        clip: true
        flickableDirection: Flickable.HorizontalFlick

        Row {
          id: catRow
          height: parent.height
          spacing: root.spaceXs

          Repeater {
            model: root.categories
            delegate: Rectangle {
              required property var modelData
              readonly property bool selected: root.activeCategory === modelData.id
              height: 36
              width: catLabel.implicitWidth + root.spaceLg
              radius: 18
              color: selected ? root.alpha(root.accent, 0.22) : "transparent"
              border.width: 1
              border.color: selected ? root.accent : root.cardBorder
              Text {
                id: catLabel
                anchors.centerIn: parent
                textFormat: Text.PlainText
                text: (modelData.glyph ? modelData.glyph + " " : "") + modelData.label
                color: selected ? root.accent : root.dimFg
                font.family: root.fontFamily
                font.pixelSize: root.fontBodySmall
                font.bold: selected
              }
              MouseArea {
                anchors.fill: parent
                onClicked: root.activeCategory = modelData.id
              }
            }
          }
        }
      }

      // ---- Active transaction status banner ----
      Rectangle {
        visible: root.activeTask.running || (root.activeTask.ok === false && root.activeTask.error !== "")
        Layout.fillWidth: true
        implicitHeight: taskBannerCol.implicitHeight + root.spaceMd * 2
        radius: Math.min(root.cornerRadius, 12)
        color: root.activeTask.ok === false ? root.alpha(root.urgent, 0.14) : root.alpha(root.accent, 0.14)
        border.width: 1
        border.color: root.activeTask.ok === false ? root.urgent : root.accent

        ColumnLayout {
          id: taskBannerCol
          anchors.fill: parent
          anchors.margins: root.spaceMd
          spacing: root.spaceXs

          RowLayout {
            Layout.fillWidth: true
            spacing: root.spaceSm
            Text {
              Layout.fillWidth: true
              textFormat: Text.PlainText
              text: (root.activeTask.targetName ? root.activeTask.targetName + ": " : "") + (root.activeTask.phase || "")
              color: root.fg
              font.family: root.fontFamily
              font.pixelSize: root.fontBody
              font.bold: true
              elide: Text.ElideRight
            }
            Rectangle {
              height: 34
              width: logBtnTxt.implicitWidth + root.spaceMd
              radius: 8
              color: root.cardBg
              Text {
                id: logBtnTxt
                anchors.centerIn: parent
                textFormat: Text.PlainText
                text: root.showLogs ? "Hide log" : "Log"
                color: root.fg
                font.family: root.fontFamily
                font.pixelSize: root.fontBodySmall
              }
              MouseArea { anchors.fill: parent; onClicked: root.showLogs = !root.showLogs }
            }
            Rectangle {
              visible: root.activeTask.running
              height: 34
              width: cancelTxt.implicitWidth + root.spaceMd
              radius: 8
              color: root.alpha(root.urgent, 0.25)
              Text {
                id: cancelTxt
                anchors.centerIn: parent
                textFormat: Text.PlainText
                text: "Cancel"
                color: root.fg
                font.family: root.fontFamily
                font.pixelSize: root.fontBodySmall
              }
              MouseArea { anchors.fill: parent; onClicked: root.cancelActiveTask() }
            }
          }

          Rectangle {
            visible: root.activeTask.running
            Layout.fillWidth: true
            height: 6
            radius: 3
            color: root.alpha(root.fg, 0.15)
            Rectangle {
              width: parent.width * Math.max(0.05, Math.min(1, (root.activeTask.progress || 0) / 100))
              height: parent.height
              radius: 3
              color: root.accent
              Behavior on width { NumberAnimation { duration: root.animMs } }
            }
          }

          Rectangle {
            visible: root.showLogs && root.activeTask.logs.length > 0
            Layout.fillWidth: true
            Layout.preferredHeight: Math.min(180, logView.contentHeight + 16)
            radius: 8
            color: root.alpha(root.bg, 0.85)
            Flickable {
              id: logView
              anchors.fill: parent
              anchors.margins: 8
              contentWidth: width
              contentHeight: logText.implicitHeight
              clip: true
              Text {
                id: logText
                width: parent.width
                textFormat: Text.PlainText
                text: root.activeTask.logs.slice(-40).join("\n")
                color: root.dimFg
                font.family: root.fontFamily
                font.pixelSize: Math.max(11, root.fontBodySmall - 1)
                wrapMode: Text.WrapAnywhere
              }
            }
          }
        }
      }

      // ---- Web Apps tab: Create Custom Web App card ----
      Rectangle {
        visible: root.activeTab === "webapps"
        Layout.fillWidth: true
        implicitHeight: webFormCol.implicitHeight + root.spaceMd * 2
        radius: Math.min(root.cornerRadius, 12)
        color: root.cardBg
        border.width: 1
        border.color: root.showWebAppForm ? root.accent : root.cardBorder

        ColumnLayout {
          id: webFormCol
          anchors.fill: parent
          anchors.margins: root.spaceMd
          spacing: root.spaceSm

          RowLayout {
            Layout.fillWidth: true
            Text {
              Layout.fillWidth: true
              textFormat: Text.PlainText
              text: "󰐕  Create Custom Web App"
              color: root.fg
              font.family: root.fontFamily
              font.pixelSize: root.fontBody
              font.bold: true
            }
            Rectangle {
              height: 36
              width: toggleWebTxt.implicitWidth + root.spaceLg
              radius: 18
              color: root.showWebAppForm ? root.alpha(root.fg, 0.14) : root.accent
              Text {
                id: toggleWebTxt
                anchors.centerIn: parent
                textFormat: Text.PlainText
                text: root.showWebAppForm ? "Close" : "New Web App"
                color: root.showWebAppForm ? root.fg : root.bg
                font.family: root.fontFamily
                font.pixelSize: root.fontBodySmall
                font.bold: true
              }
              MouseArea {
                anchors.fill: parent
                onClicked: { root.showWebAppForm = !root.showWebAppForm; root.webAppFormError = "" }
              }
            }
          }

          ColumnLayout {
            visible: root.showWebAppForm
            Layout.fillWidth: true
            spacing: root.spaceSm

            Rectangle {
              Layout.fillWidth: true; Layout.preferredHeight: 44; radius: 8
              color: root.bg; border.width: 1; border.color: root.cardBorder
              Text {
                anchors.verticalCenter: parent.verticalCenter; anchors.left: parent.left; anchors.leftMargin: 12
                visible: waNameInput.text.length === 0; textFormat: Text.PlainText
                text: "App name (e.g. Fastmail)"; color: root.dimFg
                font.family: root.fontFamily; font.pixelSize: root.fontBody
              }
              TextInput {
                id: waNameInput
                anchors.fill: parent; anchors.leftMargin: 12; anchors.rightMargin: 12
                verticalAlignment: TextInput.AlignVCenter; color: root.fg; clip: true
                font.family: root.fontFamily; font.pixelSize: root.fontBody
                text: root.webAppName; onTextEdited: root.webAppName = text
              }
            }

            Rectangle {
              Layout.fillWidth: true; Layout.preferredHeight: 44; radius: 8
              color: root.bg; border.width: 1; border.color: root.cardBorder
              Text {
                anchors.verticalCenter: parent.verticalCenter; anchors.left: parent.left; anchors.leftMargin: 12
                visible: waUrlInput.text.length === 0; textFormat: Text.PlainText
                text: "Website URL (e.g. https://app.fastmail.com)"; color: root.dimFg
                font.family: root.fontFamily; font.pixelSize: root.fontBody
              }
              TextInput {
                id: waUrlInput
                anchors.fill: parent; anchors.leftMargin: 12; anchors.rightMargin: 12
                verticalAlignment: TextInput.AlignVCenter; color: root.fg; clip: true
                font.family: root.fontFamily; font.pixelSize: root.fontBody
                text: root.webAppUrl; onTextEdited: root.webAppUrl = text
              }
            }

            Rectangle {
              Layout.fillWidth: true; Layout.preferredHeight: 44; radius: 8
              color: root.bg; border.width: 1; border.color: root.cardBorder
              Text {
                anchors.verticalCenter: parent.verticalCenter; anchors.left: parent.left; anchors.leftMargin: 12
                visible: waIconInput.text.length === 0; textFormat: Text.PlainText
                text: "Icon URL or theme icon name (optional)"; color: root.dimFg
                font.family: root.fontFamily; font.pixelSize: root.fontBody
              }
              TextInput {
                id: waIconInput
                anchors.fill: parent; anchors.leftMargin: 12; anchors.rightMargin: 12
                verticalAlignment: TextInput.AlignVCenter; color: root.fg; clip: true
                font.family: root.fontFamily; font.pixelSize: root.fontBody
                text: root.webAppIcon; onTextEdited: root.webAppIcon = text
              }
            }

            Text {
              visible: root.webAppFormError !== ""
              textFormat: Text.PlainText
              text: root.webAppFormError
              color: root.urgent
              font.family: root.fontFamily
              font.pixelSize: root.fontBodySmall
            }

            Rectangle {
              Layout.fillWidth: true
              Layout.preferredHeight: root.touchSize
              radius: Math.min(root.cornerRadius, 10)
              color: root.accent
              Text {
                anchors.centerIn: parent
                textFormat: Text.PlainText
                text: "Add Web App"
                color: root.bg
                font.family: root.fontFamily
                font.pixelSize: root.fontBody
                font.bold: true
              }
              MouseArea { anchors.fill: parent; onClicked: root.submitCustomWebApp() }
            }
          }
        }
      }

      // ---- Updates tab: header actions & ABI guard banner ----
      RowLayout {
        visible: root.activeTab === "updates"
        Layout.fillWidth: true
        spacing: root.spaceSm

        Text {
          Layout.fillWidth: true
          textFormat: Text.PlainText
          text: root.loadingUpdates
            ? "Checking Arch ARM & Omarchy repositories…"
            : root.updatesWarning
              ? root.updatesWarning
              : root.updateItems.length === 0
                ? "Everything is up to date."
                : (root.updateItems.length + " update" + (root.updateItems.length === 1 ? "" : "s") + " available" + (root.graphicsGuard ? "" : " (graphics ABI guard inactive)"))
          color: root.updatesWarning ? root.urgent : root.dimFg
          font.family: root.fontFamily
          font.pixelSize: root.fontBody
          wrapMode: Text.Wrap
        }

        Rectangle {
          visible: root.updateItems.length > 0 && !root.loadingUpdates && root.graphicsGuard
          Layout.preferredHeight: root.touchSize
          Layout.preferredWidth: updAllTxt.implicitWidth + root.spaceXl
          radius: Math.min(root.cornerRadius, 10)
          color: root.accent
          Text {
            id: updAllTxt
            anchors.centerIn: parent
            textFormat: Text.PlainText
            text: "Update All"
            color: root.bg
            font.family: root.fontFamily
            font.pixelSize: root.fontBody
            font.bold: true
          }
          MouseArea {
            anchors.fill: parent
            onClicked: root.startBackendTask("upgrade-all", "*", "System updates", ["python3", root.backendScript, "upgrade"])
          }
        }
      }

      // ---- AUR notice banner ----
      Rectangle {
        visible: root.activeTab === "aur"
        Layout.fillWidth: true
        implicitHeight: aurNoticeTxt.implicitHeight + root.spaceMd
        radius: Math.min(root.cornerRadius, 10)
        color: root.alpha(root.accent, 0.10)
        border.width: 1
        border.color: root.alpha(root.accent, 0.35)
        Text {
          id: aurNoticeTxt
          anchors.fill: parent
          anchors.margins: root.spaceSm
          textFormat: Text.PlainText
          text: root.searchWarning || "Community AUR packages build locally via yay. Check ARM64 (aarch64) support before installing large builds."
          color: root.dimFg
          font.family: root.fontFamily
          font.pixelSize: root.fontBodySmall
          wrapMode: Text.Wrap
        }
      }

      // ---- Main responsive app card grid ----
      Item {
        Layout.fillWidth: true
        Layout.fillHeight: true

        Text {
          anchors.centerIn: parent
          width: parent.width - root.spaceXxl * 2
          horizontalAlignment: Text.AlignHCenter
          visible: root.visibleItems.length === 0
          textFormat: Text.PlainText
          text: root.loadingCatalog || root.loadingSearch || root.loadingUpdates
            ? "Loading…"
            : root.activeTab === "aur" && root.searchQuery.trim().length < 2
              ? "Search above to browse AUR packages."
              : root.activeTab === "updates"
                ? "All packages are up to date."
                : "No matching apps found."
          color: root.dimFg
          font.family: root.fontFamily
          font.pixelSize: root.fontTitle
          wrapMode: Text.Wrap
        }

        GridView {
          id: appGrid
          anchors.fill: parent
          clip: true
          model: root.visibleItems
          readonly property int cols: Math.max(1, root.columns)
          cellWidth: Math.floor(width / cols)
          cellHeight: 132

          delegate: Item {
            required property var modelData
            width: appGrid.cellWidth
            height: appGrid.cellHeight

            readonly property var cta: root.itemCta(modelData)

            Rectangle {
              anchors.fill: parent
              anchors.margins: root.spaceXs
              radius: Math.min(root.cornerRadius, 14)
              color: cardTap.pressed ? root.alpha(root.fg, 0.11) : root.cardBg
              border.width: 1
              border.color: modelData.installed ? root.alpha(root.accent, 0.35) : root.cardBorder

              MouseArea {
                id: cardTap
                anchors.fill: parent
                onClicked: {
                  root.confirmRemove = false
                  root.selectedItem = modelData
                }
              }

              ColumnLayout {
                anchors.fill: parent
                anchors.margins: root.spaceMd
                spacing: root.spaceXs

                RowLayout {
                  Layout.fillWidth: true
                  spacing: root.spaceSm

                  // App glyph badge
                  Rectangle {
                    Layout.preferredWidth: 44
                    Layout.preferredHeight: 44
                    radius: Math.min(root.cornerRadius, 12)
                    color: root.alpha(root.accent, 0.16)
                    Text {
                      anchors.centerIn: parent
                      textFormat: Text.PlainText
                      text: modelData.glyph || (modelData.kind === "webapp" ? "󰖟" : "󰏖")
                      color: root.accent
                      font.family: root.fontFamily
                      font.pixelSize: root.fontHeading
                    }
                  }

                  ColumnLayout {
                    Layout.fillWidth: true
                    spacing: 2
                    Text {
                      Layout.fillWidth: true
                      textFormat: Text.PlainText
                      text: modelData.name || modelData.id
                      color: root.fg
                      font.family: root.fontFamily
                      font.pixelSize: root.fontBody
                      font.bold: true
                      elide: Text.ElideRight
                    }
                    Text {
                      Layout.fillWidth: true
                      textFormat: Text.PlainText
                      text: Model.sourceLabel(modelData) + (modelData.version ? " · " + modelData.version : "")
                      color: root.dimFg
                      font.family: root.fontFamily
                      font.pixelSize: Math.max(11, root.fontBodySmall - 1)
                      elide: Text.ElideRight
                    }
                  }

                  // Primary 1-tap CTA button
                  Rectangle {
                    visible: cta.label !== ""
                    Layout.preferredHeight: 38
                    Layout.preferredWidth: Math.max(72, ctaTxt.implicitWidth + root.spaceLg)
                    radius: 19
                    color: cta.action === "install" || cta.action === "update" || cta.action === "webapp-install"
                      ? root.accent
                      : cta.action === "open"
                        ? root.alpha(root.accent, 0.22)
                        : root.alpha(root.fg, 0.10)
                    Text {
                      id: ctaTxt
                      anchors.centerIn: parent
                      textFormat: Text.PlainText
                      text: cta.label
                      color: (cta.action === "install" || cta.action === "update" || cta.action === "webapp-install")
                        ? root.bg
                        : (cta.action === "open" ? root.accent : root.dimFg)
                      font.family: root.fontFamily
                      font.pixelSize: root.fontBodySmall
                      font.bold: true
                    }
                    MouseArea {
                      anchors.fill: parent
                      enabled: !cta.busy && cta.action !== "installed"
                      onClicked: function(mouse) {
                        mouse.accepted = true
                        root.performPrimaryAction(modelData)
                      }
                    }
                  }
                }

                Text {
                  Layout.fillWidth: true
                  Layout.fillHeight: true
                  textFormat: Text.PlainText
                  text: modelData.summary || modelData.description || ""
                  color: root.dimFg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontBodySmall
                  wrapMode: Text.Wrap
                  maximumLineCount: 2
                  elide: Text.ElideRight
                }
              }
            }
          }
        }
      }
    }

    // ---- Toast feedback pill ----
    Rectangle {
      visible: root.toastText !== ""
      anchors.horizontalCenter: parent.horizontalCenter
      anchors.bottom: parent.bottom
      anchors.bottomMargin: root.spaceXl
      height: 40
      width: Math.min(parent.width - root.spaceXxl * 2, toastLabel.implicitWidth + root.spaceXxl)
      radius: 20
      color: root.fg
      Text {
        id: toastLabel
        anchors.centerIn: parent
        width: parent.width - root.spaceLg
        horizontalAlignment: Text.AlignHCenter
        textFormat: Text.PlainText
        text: root.toastText
        color: root.bg
        font.family: root.fontFamily
        font.pixelSize: root.fontBodySmall
        font.bold: true
        elide: Text.ElideRight
      }
    }

    // ---- Detail sheet overlay ----
    Rectangle {
      id: detailScrim
      visible: root.selectedItem !== null
      anchors.fill: parent
      color: root.alpha(root.bg, 0.72)

      MouseArea {
        anchors.fill: parent
        onClicked: { root.selectedItem = null; root.confirmRemove = false }
      }

      Rectangle {
        id: detailSheet
        anchors.centerIn: parent
        width: Math.min(parent.width - root.spaceXl * 2, 560)
        height: Math.min(parent.height - root.spaceXl * 2, detailCol.implicitHeight + root.spaceXl * 2)
        radius: Math.min(root.cornerRadius, 18)
        color: root.surfaceBg
        border.width: 1
        border.color: root.cardBorder

        // Stop clicks inside the sheet from dismissing the scrim.
        MouseArea { anchors.fill: parent }

        readonly property var item: root.selectedItem || ({})
        readonly property var cta: root.itemCta(item)
        readonly property bool isProtected: item.kind !== "webapp" && Model.isProtectedPackage(item.id)

        Flickable {
          anchors.fill: parent
          anchors.margins: root.spaceXl
          contentWidth: width
          contentHeight: detailCol.implicitHeight
          clip: true

          ColumnLayout {
            id: detailCol
            width: parent.width
            spacing: root.spaceMd

            RowLayout {
              Layout.fillWidth: true
              spacing: root.spaceMd

              Rectangle {
                Layout.preferredWidth: 56
                Layout.preferredHeight: 56
                radius: Math.min(root.cornerRadius, 14)
                color: root.alpha(root.accent, 0.18)
                Text {
                  anchors.centerIn: parent
                  textFormat: Text.PlainText
                  text: detailSheet.item.glyph || (detailSheet.item.kind === "webapp" ? "󰖟" : "󰏖")
                  color: root.accent
                  font.family: root.fontFamily
                  font.pixelSize: root.fontHeading + 8
                }
              }

              ColumnLayout {
                Layout.fillWidth: true
                spacing: 2
                Text {
                  Layout.fillWidth: true
                  textFormat: Text.PlainText
                  text: detailSheet.item.name || detailSheet.item.id || ""
                  color: root.fg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontHeading
                  font.bold: true
                  wrapMode: Text.Wrap
                }
                Text {
                  Layout.fillWidth: true
                  textFormat: Text.PlainText
                  text: Model.sourceLabel(detailSheet.item)
                    + (detailSheet.item.version ? " · " + detailSheet.item.version : "")
                    + (detailSheet.item.installedSize ? " · " + Model.formatBytes(detailSheet.item.installedSize) : "")
                  color: root.dimFg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontBodySmall
                  wrapMode: Text.Wrap
                }
              }

              Rectangle {
                Layout.preferredWidth: root.touchSize
                Layout.preferredHeight: root.touchSize
                radius: width / 2
                color: root.cardBg
                Text {
                  anchors.centerIn: parent
                  textFormat: Text.PlainText
                  text: "󰅖"
                  color: root.fg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontTitle
                }
                MouseArea {
                  anchors.fill: parent
                  onClicked: { root.selectedItem = null; root.confirmRemove = false }
                }
              }
            }

            Text {
              Layout.fillWidth: true
              textFormat: Text.PlainText
              text: detailSheet.item.description || detailSheet.item.summary || ""
              color: root.fg
              font.family: root.fontFamily
              font.pixelSize: root.fontBody
              wrapMode: Text.Wrap
            }

            Text {
              visible: !!detailSheet.item.url
              Layout.fillWidth: true
              textFormat: Text.PlainText
              text: String(detailSheet.item.url || "")
              color: root.dimFg
              font.family: root.fontFamily
              font.pixelSize: root.fontBodySmall
              elide: Text.ElideMiddle
            }

            // Metadata row (package id, download size, votes)
            Text {
              Layout.fillWidth: true
              textFormat: Text.PlainText
              text: {
                var parts = []
                if (detailSheet.item.kind !== "webapp" && detailSheet.item.id) parts.push("Package: " + detailSheet.item.id)
                if (detailSheet.item.downloadSize > 0) parts.push("Download: " + Model.formatBytes(detailSheet.item.downloadSize))
                if (detailSheet.item.votes > 0) parts.push("AUR votes: " + detailSheet.item.votes)
                return parts.join("   ·   ")
              }
              visible: text.length > 0
              color: root.dimFg
              font.family: root.fontFamily
              font.pixelSize: root.fontBodySmall
              wrapMode: Text.Wrap
            }

            // Safety banner for AUR or protected packages
            Rectangle {
              visible: detailSheet.item.aurWarning === true || detailSheet.isProtected
              Layout.fillWidth: true
              implicitHeight: warnTxt.implicitHeight + root.spaceMd
              radius: 10
              color: root.alpha(root.urgent, 0.12)
              border.width: 1
              border.color: root.alpha(root.urgent, 0.35)
              Text {
                id: warnTxt
                anchors.fill: parent
                anchors.margins: root.spaceSm
                textFormat: Text.PlainText
                text: detailSheet.isProtected
                  ? "Core Omdroid runtime package: removal is disabled in App Store to protect the desktop."
                  : "Community AUR package: compiled locally via yay; build time and ARM64 compatibility vary."
                color: root.fg
                font.family: root.fontFamily
                font.pixelSize: root.fontBodySmall
                wrapMode: Text.Wrap
              }
            }

            // Primary + secondary action buttons
            RowLayout {
              Layout.fillWidth: true
              spacing: root.spaceSm

              Rectangle {
                visible: detailSheet.cta.label !== "" && detailSheet.cta.action !== "installed"
                Layout.fillWidth: true
                Layout.preferredHeight: root.touchSize + 4
                radius: Math.min(root.cornerRadius, 12)
                color: detailSheet.cta.busy ? root.alpha(root.accent, 0.45) : root.accent
                Text {
                  anchors.centerIn: parent
                  textFormat: Text.PlainText
                  text: detailSheet.cta.label
                  color: root.bg
                  font.family: root.fontFamily
                  font.pixelSize: root.fontBody
                  font.bold: true
                }
                MouseArea {
                  anchors.fill: parent
                  enabled: !detailSheet.cta.busy
                  onClicked: root.performPrimaryAction(detailSheet.item)
                }
              }

              Rectangle {
                visible: detailSheet.item.installed === true && !detailSheet.isProtected
                Layout.fillWidth: detailSheet.cta.action === "installed"
                Layout.preferredWidth: detailSheet.cta.action === "installed" ? -1 : Math.max(112, remTxt.implicitWidth + root.spaceXl)
                Layout.preferredHeight: root.touchSize + 4
                radius: Math.min(root.cornerRadius, 12)
                color: root.confirmRemove ? root.urgent : root.alpha(root.urgent, 0.16)
                border.width: root.confirmRemove ? 0 : 1
                border.color: root.alpha(root.urgent, 0.45)
                Text {
                  id: remTxt
                  anchors.centerIn: parent
                  textFormat: Text.PlainText
                  text: root.confirmRemove ? "Confirm Remove" : "Remove"
                  color: root.confirmRemove ? "white" : root.urgent
                  font.family: root.fontFamily
                  font.pixelSize: root.fontBody
                  font.bold: true
                }
                MouseArea {
                  anchors.fill: parent
                  enabled: !root.activeTask.running
                  onClicked: {
                    if (!root.confirmRemove) root.confirmRemove = true
                    else root.performRemove(detailSheet.item)
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
