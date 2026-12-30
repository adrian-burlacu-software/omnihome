# Dragging apps in Omdroid Home

## Add or move an app

Open **All apps**. Hold an app until you feel the long press, keep your finger down and move it. When Home appears, drop the icon in a free outlined cell. You can also start from an app in search results or from the Games shelf. Release without moving to open the existing app menu.

- To move between pages, pause at the left or right edge, then move back onto the grid. A new page is saved only on a valid drop.
- Drop onto the centre of another app to make a folder, or onto a folder to add the app. A full folder cannot take more apps.
- Each app has one pin per layout. Dragging the same app out of the list again moves its current pin, including one in the dock or a folder.
- To put an app back on the dock, drag it from **All apps**, search or the Home grid. Release at the **+** where you want it. An empty dock shows **Drop here to pin** during the drag. You can also hold the app in **All apps** and select **Move to dock**.
- Drag a dock icon left or right to reorder it. The dock holds six apps. When full, move or remove an icon before adding another. A dock hidden in settings stays hidden during drags.
- A red outline means the drop is blocked. Releasing there or on **Cancel** restores the drawer. Back or Escape cancels the drag.

## Remove or uninstall

Hold a Home or dock icon and start dragging. The header changes to show the available actions. Move over an action until it highlights, then lift your finger.

- **Remove** clears just this shortcut in the active layout. The app stays installed and remains available in All apps.
- **Uninstall** opens Android’s confirmation screen for an eligible app in the current Android user profile. Cancel keeps the app and pin. After Android confirms removal, Home clears that package’s shortcuts from the cover and wide layouts for that user. The same package in another profile is unaffected.
- Linux entries, system apps, built-in shortcuts and other Android profiles only show **Remove**. Device policy can also restrict uninstalls.

To use the menus instead, long-press a drawer app without moving, or hold a Home app, release it and tap **Options**. Android handles the uninstall request through the system package installer. The Home preview declares [REQUEST_DELETE_PACKAGES](https://developer.android.com/reference/android/Manifest.permission#REQUEST_DELETE_PACKAGES). It does not have permission to uninstall silently.

The drag stays in the launcher window. It accepts no external drag data. The package is resolved from Android’s launcher record for the selected icon. Guest files and commands cannot supply a package name.
