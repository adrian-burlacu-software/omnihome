#!/usr/bin/env python3
"""Feed Android's current Wi-Fi link into the bundled Omarchy network panel."""
from pathlib import Path
import shutil
import sys


# Extend the existing widget's grid with its own label/value components. No
# replacement panel or detail component: fonts, copy actions and hover stay native.
ANDROID_DETAILS = '''
          InfoLabel {
            visible: root.prootMode && root.info.rssi !== undefined
            text: qsTr("Signal")
            Layout.row: 3
            Layout.column: 0
          }
          DetailValue {
            visible: root.prootMode && root.info.rssi !== undefined
            text: root.info.rssi === undefined ? "" : qsTr("%1 dBm").arg(root.info.rssi)
            Layout.row: 3
            Layout.column: 1
          }
          InfoLabel {
            visible: root.prootMode && root.info.bitrate !== undefined
            text: qsTr("Link speed")
            Layout.row: 3
            Layout.column: 2
          }
          DetailValue {
            visible: root.prootMode && root.info.bitrate !== undefined
            text: root.info.bitrate === undefined ? "" : qsTr("%1 Mbps").arg(root.info.bitrate)
            Layout.row: 3
            Layout.column: 3
          }
          Repeater {
            model: root.prootMode ? android.wifiAddressRows : []
            InfoLabel {
              required property var modelData
              required property int index
              text: root.addressLabel(modelData.kind)
              Layout.row: index + 4
              Layout.column: 0
            }
          }
          Repeater {
            model: root.prootMode ? android.wifiAddressRows : []
            DetailValue {
              required property var modelData
              required property int index
              text: modelData.value
              copyable: true
              tooltipText: qsTr("Copy address")
              Layout.row: index + 4
              Layout.column: 1
              Layout.columnSpan: 3
            }
          }
'''

ANDROID_PROPERTIES = '''
  function addressLabel(kind) {
    return ({ipv4: qsTr("IPv4"), ipv6: qsTr("IPv6"), ip: qsTr("IP Address"),
             gateway: qsTr("Gateway"), dns: qsTr("DNS servers")})[kind] || ""
  }
  FontMetrics {
    id: addressMetrics
    font.family: root.bar.fontFamily
    font.pixelSize: Style.font.bodySmall
  }
  readonly property real androidDetailWidth: {
    var labels = 0, values = 0
    android.wifiAddressRows.forEach(function(row) {
      labels = Math.max(labels, addressMetrics.advanceWidth(root.addressLabel(row.kind)))
      values = Math.max(values, addressMetrics.advanceWidth(row.value))
    })
    return labels + Style.space(20) + values
  }
  readonly property bool canRequestWifiName: root.prootMode
    && (android.value("wifiNamePermission") === false || android.value("wifiLocationEnabled") === false)
  readonly property int nameHeaderIndex: canRequestWifiName ? headerActionCount - 1 : -1
'''

NAME_ACTION = '''
          Button {
            visible: root.canRequestWifiName
            iconText: "󰌾"
            tooltipText: root.info.namePermission === false
              ? qsTr("Show Wi-Fi networks: Android requires precise location access")
              : qsTr("Show Wi-Fi networks: turn on Android Location")
            foreground: root.bar.foreground
            fontFamily: root.bar.fontFamily
            iconSize: Style.font.subtitle * 1.5
            horizontalPadding: Style.space(5)
            verticalPadding: Style.space(2)
            hasCursor: root.cursorActive && root.focusSection === "header" && root.headerIndex === root.nameHeaderIndex
            Layout.alignment: Qt.AlignVCenter
            onHovered: function(on) { if (on) root.setHeaderCursor(root.nameHeaderIndex) }
            onClicked: android.open("wifi-name")
          }
'''


# Adapt only the known bundled panel, all at once. Keep its own popup, touch,
# keyboard and IPC handling; the original NetworkManager path is left intact.
REPLACEMENTS = (
    ('    contentWidth: panel.fittedContentWidth(Style.space(380))',
     '    contentWidth: panel.fittedContentWidth(root.prootMode\n'
     '      ? Math.max(Style.space(380), root.androidDetailWidth) : Style.space(380))'),
    ('import "Model.js" as Model',
     'import "Model.js" as Model\nimport "Android" as Android'),
    ('  readonly property bool prootMode: Quickshell.env("OMARCHY_PROOT") === "1"',
     '  readonly property bool prootMode: Quickshell.env("OMARCHY_PROOT") === "1"\n'
     '  Android.AndroidState {\n'
     '    id: android\n'
     '    onWifiDetailsChanged: if (root.prootMode) root.updateAndroidDetails()\n'
     '  }\n' + ANDROID_PROPERTIES),
    ('    if (root.prootMode) return "ethernet"',
     '    if (root.prootMode) return android.wifiKind'),
    ('  readonly property int signalStrength: connectedWifiNetwork\n'
     '    ? Math.round((connectedWifiNetwork.signalStrength || 0) * 100)\n'
     '    : -1',
     '  readonly property int signalStrength: root.prootMode\n'
     '    ? (android.wifiDetails.signal === undefined ? -1 : android.wifiDetails.signal)\n'
     '    : connectedWifiNetwork ? Math.round((connectedWifiNetwork.signalStrength || 0) * 100) : -1'),
    ('  readonly property string icon: Model.connectionIcon(kind, signalStrength)',
     '  readonly property string icon: root.prootMode && kind === "unknown" ? "?"\n'
     '    : root.prootMode && kind === "wifi" && signalStrength < 0 ? "󰤨"\n'
     '    : Model.connectionIcon(kind, signalStrength)'),
    ('  function toggleNetwork() {\n',
     '  function toggleNetwork() {\n    if (root.prootMode) { root.close(); android.open("wifi"); return }\n'),
    ('      root.info = ({ iface: "Android", type: "ethernet" })',
     '      root.updateAndroidDetails()\n'
     '      if (scanWifi && root.opened) androidNetworks.scan()'),
    ('  readonly property bool canRunSpeedTest: !!info.iface',
     '  readonly property bool canRunSpeedTest: root.prootMode ? root.kind === "wifi" : !!info.iface'),
    ('  readonly property bool canToggleWifi: networkManagerAvailable && wifiStationAvailable',
     '  readonly property bool canToggleWifi: root.prootMode ? android.known("wifiEnabled") : networkManagerAvailable && wifiStationAvailable'),
    ('  readonly property int headerActionCount: (canShareWifi ? 1 : 0) + (canRunSpeedTest ? 1 : 0) + (canToggleWifi ? 1 : 0)',
     '  readonly property int headerActionCount: (canShareWifi ? 1 : 0) + (canRunSpeedTest ? 1 : 0) + (canToggleWifi ? 1 : 0) + (canRequestWifiName ? 1 : 0)'),
    ('  function activateHeader() {\n',
     '  function activateHeader() {\n'
     '    if (canRequestWifiName && headerIndex === nameHeaderIndex) { android.open("wifi-name"); return }\n'),
    ('          ToggleSwitch {\n            id: powerSwitch',
     NAME_ACTION + '\n          ToggleSwitch {\n            id: powerSwitch'),
    ('  function setDns(provider) {\n',
     '  function setDns(provider) {\n    if (root.prootMode) return\n'),
    ('  function setBand(band) {\n',
     '  function setBand(band) {\n    if (root.prootMode) return\n'),
    ('  function headerDetail() {\n    return Model.headerDetail(info)',
     '  function headerDetail() {\n'
     '    if (root.prootMode) return Model.formatHeaderFreq(info.freq)\n'
     '    return Model.headerDetail(info)'),
    ('          opacity: root.networkManagerAvailable ? 1.0 : 0.5',
     '          opacity: root.prootMode ? (root.kind === "unknown" ? 0.5 : 1.0)\n'
     '            : root.networkManagerAvailable ? 1.0 : 0.5'),
    ('            id: heroSsid\n', '            id: heroSsid\n            textFormat: Text.PlainText\n'),
    ('            readonly property string title: {\n',
     '            readonly property string title: {\n'
     '              if (root.prootMode) return root.info.networkName || qsTr("Wi-Fi")\n'),
    ('            text: {\n              if (root.info.type === "wifi") {',
     '            text: {\n'
     '              if (root.prootMode) {\n'
     '                if (root.kind === "wifi") return qsTr("Connected").toUpperCase()\n'
     '                if (root.kind === "off") return qsTr("Wi-Fi off").toUpperCase()\n'
     '                if (root.kind === "disconnected") return qsTr("Not connected").toUpperCase()\n'
     '                return qsTr("Status unavailable").toUpperCase()\n'
     '              }\n'
     '              if (root.info.type === "wifi") {'),
    ('      Column {\n        visible: !!root.info.iface',
     '      Column {\n        visible: root.prootMode ? root.kind === "wifi" : !!root.info.iface'),
    ('  component InfoValue: Text {\n',
     '  component InfoValue: Text {\n    textFormat: Text.PlainText\n'),
    ('      // DNS provider selection.\n      PanelSeparator {',
     '      // DNS provider selection.\n      PanelSeparator {\n        visible: !root.prootMode'),
    ('      Column {\n        width: parent.width\n        spacing: Style.space(10)\n\n'
     '        PanelSectionHeader {\n          text: "DNS PROVIDER"',
     '      Column {\n        visible: !root.prootMode\n        width: parent.width\n'
     '        spacing: Style.space(10)\n\n'
     '        PanelSectionHeader {\n          text: "DNS PROVIDER"'),
)


ANDROID_BACKEND = r'''
  Android.AndroidNetworks {
    id: androidNetworks
    active: root.prootMode && root.opened
    onChanged: { root.syncWifiNetworks(); root.updateAndroidDetails() }
    onCompleted: function(status) { root.finishAndroidJoin(status) }
  }
  readonly property var androidSecurityTypes: ({open: WifiSecurityType.Open, owe: WifiSecurityType.Owe,
    wpa2: WifiSecurityType.Wpa2Psk, wpa3: WifiSecurityType.Sae, unsupported: WifiSecurityType.Unknown})
  property double lastAndroidMetricsStamp: 0
  function updateAndroidDetails() {
    var next = android.wifiDetails
    if (android.wifiKind === "wifi") {
      next.iface = "Android"
      next.ssid = next.networkName || ""
      var sample = androidNetworks.snapshot
      if (sample && Date.now() - sample.timestamp >= 0 && Date.now() - sample.timestamp < 10000) {
        if (sample.rx_bytes !== undefined) next.rx_bytes = sample.rx_bytes
        if (sample.tx_bytes !== undefined) next.tx_bytes = sample.tx_bytes
        if (sample.internet_ping_ms !== undefined) next.internet_ping_ms = sample.internet_ping_ms
      }
    }
    root.info = next
    var stamp = androidNetworks.snapshot.timestamp || 0
    if (root.opened && (root.prevSampleTime === 0 || stamp !== lastAndroidMetricsStamp)) {
      lastAndroidMetricsStamp = stamp
      root.updateThroughput(next)
      root.updatePingLatency(next)
    }
  }
  function androidJoin(ssid, password) {
    var network = networkForSsid(ssid)
    if (!network || root.busy) return
    if (network.androidSecurity === "unsupported") { root.close(); android.open("wifi"); return }
    actionSsid = ssid
    actionKind = "connect"
    failureSsid = ""
    failureReason = ""
    androidNetworks.connectNetwork(ssid, network.androidSecurity, password)
    passwordText = ""
    actionTimeout.restart()
  }
  function finishAndroidJoin(status) {
    actionTimeout.stop()
    actionSsid = ""
    actionKind = ""
    if (status === "saved" || status === "exists") cancelPasswordPrompt()
    else {
      failureSsid = androidNetworks.lastSsid
      failureReason = status === "cancelled" ? qsTr("Cancelled")
        : status === "invalid" ? qsTr("Check the network password") : qsTr("Android could not add the network")
    }
    root.refresh()
  }
'''

EXTRA_REPLACEMENTS = (
    ('    wifiNetworks = Model.sortWifiRows(nets)',
     '    var sorted = Model.sortWifiRows(nets)\n'
     '    if (!root.prootMode || JSON.stringify(wifiNetworks) !== JSON.stringify(sorted)) wifiNetworks = sorted'),
    ('    interval: 30000', '    interval: root.prootMode ? 120000 : 30000'),
    ('  readonly property var wifiNetworkObjects: wifiDevice && wifiDevice.networks ? wifiDevice.networks.values : []',
     '  readonly property var wifiNetworkObjects: root.prootMode\n'
     '    ? Android.Model.networkObjects(androidNetworks.snapshot, android.wifiDetails, android.wifiKind, androidNetworks.now, androidSecurityTypes, android.value("wifiNamePermission") === true && android.value("wifiLocationEnabled") === true)\n'
     '    : wifiDevice && wifiDevice.networks ? wifiDevice.networks.values : []'),
    ('  readonly property bool canShareWifi: info.type === "wifi" && canShareNetwork(connectedWifiNetwork)',
     '  readonly property bool canShareWifi: !root.prootMode && info.type === "wifi" && canShareNetwork(connectedWifiNetwork)'),
    ('  readonly property string toggleHint: Networking.wifiEnabled ? "Turn Wi-Fi off" : "Turn Wi-Fi on"',
     '  readonly property string toggleHint: root.prootMode ? qsTr("Open Wi-Fi controls") : Networking.wifiEnabled ? "Turn Wi-Fi off" : "Turn Wi-Fi on"'),
    ('            checked: Networking.wifiEnabled', '            checked: root.prootMode ? android.value("wifiEnabled") === true : Networking.wifiEnabled'),
    ('  function canForgetNetwork(net) {\n', '  function canForgetNetwork(net) {\n    if (root.prootMode) return false\n'),
    ('  function setScannerEnabled(enabled) {\n', '  function setScannerEnabled(enabled) {\n    if (root.prootMode) return\n'),
    ('    wifiStationAvailable = !!wifiDevice\n    scanning = false',
     '    wifiStationAvailable = root.prootMode ? android.value("wifiEnabled") === true : !!wifiDevice\n'
     '    scanning = root.prootMode ? androidNetworks.snapshot.scanning === true : false'),
    ('  function connectDirectly(ssid) {\n', '  function connectDirectly(ssid) {\n    if (root.prootMode) { androidJoin(ssid, ""); return }\n'),
    ('  function connectWithPassphrase(ssid, passphrase) {\n', '  function connectWithPassphrase(ssid, passphrase) {\n    if (root.prootMode) { androidJoin(ssid, passphrase); return }\n'),
    ('  function openPasswordPrompt(ssid) {\n',
     '  function openPasswordPrompt(ssid) {\n'
     '    if (root.prootMode && networkForSsid(ssid) && networkForSsid(ssid).androidSecurity === "unsupported") { root.close(); android.open("wifi"); return }\n'),
    ('  function disconnect(network) {\n', '  function disconnect(network) {\n    if (root.prootMode) { root.close(); android.open("wifi"); return }\n'),
    ('      target: row.net ? root.networkForSsid(row.net.ssid) : null', '      target: !root.prootMode && row.net ? root.networkForSsid(row.net.ssid) : null'),
    ('          text: row.net ? (row.net.ssid || "Hidden") : ""', '          textFormat: Text.PlainText\n          text: row.net ? (row.net.ssid || "Hidden") : ""'),
    ('      if (isBusy && root.actionKind === "connect") return "Connecting…"',
     '      if (isBusy && root.actionKind === "connect") return root.prootMode ? qsTr("Confirm in Android…") : "Connecting…"'),
    ('      if (isConnected) return "Connected"',
     '      if (isConnected) return "Connected"\n'
     '      if (root.prootMode && net.ssid === androidNetworks.lastSsid && (androidNetworks.result === "saved" || androidNetworks.result === "exists")) return qsTr("Saved in Android")'),
    ('    if (info.type === "wifi") connection = info.ssid || "Wi-Fi"',
     '    if (info.type === "wifi") connection = root.prootMode ? (info.networkName || "Wi-Fi").replace(/</g, "‹").replace(/>/g, "›") : info.ssid || "Wi-Fi"'),
    ('text: "Downloaded"', 'text: root.prootMode ? qsTr("App downloaded") : "Downloaded"'),
    ('text: "Uploaded"', 'text: root.prootMode ? qsTr("App uploaded") : "Uploaded"'),
)
# The JS module has no visible elements. Explicit import avoids constructing any new widget.
EXTRA_REPLACEMENTS += (('import "Android" as Android', 'import "Android" as Android\nimport "Android/AndroidModel.js" as AndroidModel'),)
EXTRA_REPLACEMENTS = tuple((old, new.replace('Android.Model.', 'AndroidModel.')) for old, new in EXTRA_REPLACEMENTS)


def prepare(source, target):
    if source.name == "speedtest":
        panel = (source / "Panel.qml").read_text()
        old = 'speedTestProc.command = ["omarchy-network-speedtest", nextPhase]'
        new = 'speedTestProc.command = ["python3", "/etc/phoshdroid/complete/bin/omarchy-network-speedtest", nextPhase]'
        if panel.count(old) != 1:
            return source / "manifest.json"
        shutil.copytree(source, target, dirs_exist_ok=True)
        (target / "Panel.qml").write_text(panel.replace(old, new, 1))
        return target / "manifest.json"
    panel = (source / "Panel.qml").read_text()
    if any(panel.count(old) != 1 for old, _ in REPLACEMENTS):
        return source / "manifest.json"
    start = '      // Connection details: transfer metrics first, then IP/Gateway.\n'
    end = '      // Wi-Fi band selection.'
    if panel.count(start) != 1 or panel.count(end) != 1:
        return source / "manifest.json"
    begin, finish = panel.index(start), panel.index(end)
    details = panel[begin:finish]
    spacing = '          rowSpacing: Style.spacing.labelGap\n'
    if (details.count('          InfoLabel {') != 8 or
            details.count('          DetailValue {') != 8 or details.count(spacing) != 1):
        return source / "manifest.json"
    # The existing Linux measurements remain intact for non-proot sessions.
    # Keep the first six native label/value pairs (ping, loss, rates, totals).
    # Only the single-address pair is replaced by the same components repeated for dual stack.
    label = value = 0
    lines = []
    for line in details.splitlines(keepends=True):
        if '          InfoLabel {' in line:
            label += 1
            index = (label - 1) * 2
            props = f'Layout.row: {index // 4}; Layout.column: {index % 4};'
            if label > 6: props += ' visible: !root.prootMode;'
            line = line.replace('InfoLabel {', 'InfoLabel { ' + props)
        if '          DetailValue {' in line:
            value += 1
            index = (value - 1) * 2 + 1
            props = f'Layout.row: {index // 4}; Layout.column: {index % 4};'
            if value > 6: props += ' visible: !root.prootMode;'
            line = line.replace('DetailValue {', 'DetailValue { ' + props)
        lines.append(line)
    details = ''.join(lines)
    details = details.replace(spacing, spacing + ANDROID_DETAILS, 1)
    panel = panel[:begin] + details + panel[finish:]
    for old, new in REPLACEMENTS:
        panel = panel.replace(old, new, 1)
    if any(panel.count(old) != 1 for old, _ in EXTRA_REPLACEMENTS):
        return source / "manifest.json"
    for old, new in EXTRA_REPLACEMENTS:
        panel = panel.replace(old, new, 1)
    panel = panel.replace('  id: root\n', '  id: root\n' + ANDROID_BACKEND, 1)
    directory = Path(__file__).resolve().parent
    bridge = directory.parent / "omamobile/plugins/omdroid.android"
    shutil.copytree(source, target, dirs_exist_ok=True)
    shutil.copytree(bridge, target / "Android", dirs_exist_ok=True,
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    # Remove the previous adapter's standalone details component on a reused runtime path.
    (target / "AndroidNetworkDetails.qml").unlink(missing_ok=True)
    (target / "Panel.qml").write_text(panel)
    return target / "manifest.json"


if __name__ == "__main__":
    try:
        print(prepare(Path(sys.argv[1]), Path(sys.argv[2])))
    except (OSError, UnicodeError, IndexError) as error:
        print(f"network panel override unavailable: {error}", file=sys.stderr)
        sys.exit(1)
