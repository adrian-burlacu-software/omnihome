#!/usr/bin/env python3
"""Adapt the bundled Bluetooth widget's data/actions, retaining its native UI."""
from pathlib import Path
import os
import re
import shutil
import sys
import tempfile


def replace(source, old, new):
    if source.count(old) != 1:
        raise ValueError('Unsupported Bluetooth widget')
    return source.replace(old, new, 1)


def function(source, name, body):
    pattern = r'^  function ' + name + r'\([^\n]*\) \{.*?^  \}'
    found = list(re.finditer(pattern, source, re.M | re.S))
    if len(found) != 1:
        raise ValueError('Unsupported Bluetooth action')
    old = found[0].group()
    return source.replace(old, old.split('\n', 1)[0] + '\n' + body + '\n  }', 1)


def adapt(panel):
    panel = replace(panel, 'import "Model.js" as Model', 'import "Model.js" as Model\nimport "Android" as Android')
    panel = replace(panel, '  id: root\n', '''  id: root
  Android.AndroidState { id: android }
  Android.AndroidBluetooth { id: bt; active: root.opened }
''')
    panel = replace(panel, '  readonly property var adapter: Bluetooth.defaultAdapter', '''  readonly property var adapter: bt.available === false ? null : ({
    enabled: bt.radioEnabled === null ? android.value("bluetoothEnabled") === true : bt.radioEnabled,
    discovering: bt.scanning
  })''')
    panel = replace(panel, 'Bluetooth.devices ? Bluetooth.devices.values : []', 'bt.devices')
    panel = replace(panel, 'Pipewire.nodes ? Pipewire.nodes.values : []', '[]')
    panel = replace(panel, 'readonly property bool rotatingPhrases: adapter && adapter.enabled', 'readonly property bool rotatingPhrases: false')
    start = panel.index('  readonly property string heroStatusText: {')
    end = panel.index('\n  }', start) + 4
    panel = panel[:start] + '  readonly property string heroStatusText: bt.status' + panel[end:]
    panel = replace(panel, 'if (section === "discovered") return adapter && adapter.discovering && discoveredDevices.length > 0',
                    'if (section === "discovered") return adapter && adapter.enabled && discoveredDevices.length > 0')
    panel = replace(panel, 'Model.visibleSections(deviceGroups, adapter && adapter.discovering)', 'Model.visibleSections(deviceGroups, adapter && adapter.enabled)')
    panel = function(panel, 'runDeviceAction', '''    if (!device) return
    if (action === "pair") bt.send("pair", device.address)
    else bt.send("manage")''')
    panel = function(panel, 'disconnectDevice', '    if (device) bt.send("manage")')
    panel = function(panel, 'scheduleAudioOutputSwitch', '    // Android owns output routing; no PipeWire sink change is attempted.')
    panel = function(panel, 'toggleBluetooth', '    bt.send(bt.permitted === true ? "power" : "access")')
    panel = replace(panel, 'readonly property string toggleHint: root.adapter && root.adapter.enabled ? "Turn Bluetooth off" : "Turn Bluetooth on"',
                    'readonly property string toggleHint: bt.permitted !== true ? "Allow nearby devices access" : root.adapter && root.adapter.enabled ? "Manage Bluetooth in Android" : "Turn Bluetooth on"')
    # Discovery runs once per request, with a host lease and a hard scan deadline.
    start = panel.index('  // BlueZ rejects StartDiscovery')
    end = panel.index('  Timer {\n    id: pendingTimeout', start)
    panel = panel[:start] + panel[end:]
    panel = replace(panel, '      if (isConnected) return "Disconnect"\n      if (isDiscovered) return "Pair"\n      return "Connect"',
                    '      if (isDiscovered) return "Pair"\n      return "Manage in Android"')
    panel = replace(panel, '      if (action === "connecting" || devState === 3 || dev.pairing === true) return "Connecting…"',
                    '      if (dev.pairing === true) return "Pairing…"\n      if (!isDiscovered) return "Paired · manage in Android"')
    panel = replace(panel, 'return sectionName === "connected" ? "" : "Connected"', 'return "Connected"')
    panel = replace(panel, '        iconText: "󰅙"\n        tooltipText: "Forget"', '        iconText: "󰒓"\n        tooltipText: "Manage in Android"')
    panel = replace(panel, '          text: !root.adapter ? "No Bluetooth adapter"\n              : !root.adapter.enabled ? "Turn Bluetooth on to scan"\n              : "Scanning for devices…"', '          text: bt.status')
    # Add one existing native action component for bounded, explicit rescans.
    panel = replace(panel, '          Column {\n            id: heroLabels', '''          PanelActionButton {
            id: scanButton
            anchors.right: powerSwitch.left
            anchors.rightMargin: Style.space(10)
            anchors.verticalCenter: parent.verticalCenter
            iconText: "󰑐"
            tooltipText: bt.permitted === true ? "Scan for devices" : "Allow nearby devices access"
            foreground: root.bar.foreground
            fontFamily: root.bar.fontFamily
            enabled: !bt.scanning
            onClicked: bt.scan()
          }
          Column {
            id: heroLabels''')
    panel = replace(panel, 'anchors.rightMargin: powerSwitch.visible ? powerSwitch.width + Style.space(12) : 0',
                    'anchors.rightMargin: powerSwitch.width + scanButton.width + Style.space(24)')
    panel = replace(panel, 'if (t === "b" || t === "B") root.toggleBluetooth()',
                    'if (t === "b" || t === "B") root.toggleBluetooth()\n        if (t === "r" || t === "R") bt.scan()')
    return panel


def prepare(source, target):
    original = source / 'manifest.json'
    try:
        panel = adapt((source / 'Panel.qml').read_text())
    except (ValueError, OSError, UnicodeError):
        return original
    bridge = Path(__file__).resolve().parent.parent / 'omamobile/plugins/omdroid.android'
    # Never truncate the live panel while refreshing the supporting files.
    shutil.copytree(source, target, dirs_exist_ok=True,
                    ignore=lambda directory, names: {'Panel.qml'} if Path(directory) == source else set())
    shutil.copytree(bridge, target / 'Android', dirs_exist_ok=True, ignore=shutil.ignore_patterns('__pycache__', '*.pyc'))
    fd, temporary = tempfile.mkstemp(prefix='.omdroid-bluetooth-', dir=target)
    try:
        with os.fdopen(fd, 'w') as output:
            output.write(panel)
        shutil.copymode(source / 'Panel.qml', temporary)
        os.replace(temporary, target / 'Panel.qml')
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    return target / 'manifest.json'


if __name__ == '__main__':
    try:
        print(prepare(Path(sys.argv[1]), Path(sys.argv[2])))
    except (OSError, ValueError, IndexError) as error:
        print('Bluetooth widget adaptation unavailable', file=sys.stderr)
        sys.exit(1)
