package com.phoshdroid.app.launch

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display

/**
 * The Android edge of the dock decision (a1): reads the displays, the input
 * devices and the UI mode Android reports, and hands them to the pure
 * [DockState.decide]. No decision lives here.
 *
 * Displays: every display, with `isDefault`, `FLAG_PRIVATE` and whether it came
 * from `DISPLAY_CATEGORY_PRESENTATION`, its real pixel size, its own density
 * (`createDisplayContext` so a DeX density override is what the desktop sees)
 * and its own physical xdpi/ydpi, which [DockState.diagonalInches] needs to
 * measure the built-in panel for the UI mode rule.
 *
 * Inputs: extracted as pure [InputDeviceInfo] snapshots and classified by
 * [DockState.readInputs] — non-virtual devices only (`!isVirtual`), an
 * alphabetic keyboard for `keyboard`, `SOURCE_MOUSE` or `SOURCE_TOUCHPAD` for
 * `mouse`. A tablet keyboard case is reported as a built-in device rather than
 * external, while gpio-keys/pmic_pwrkey are non-alphabetic and the on-screen
 * IME is virtual. Only a foldable requires external hardware for docking.
 */
object DockStatusReader {
    private const val TAG = "Phoshdroid"

    // Cache the physical device capability, never the current posture or panel.
    // No sensor listener or permission is needed to check for a static hinge.
    @Volatile private var foldableHardware: Boolean? = null

    internal fun foldable(context: Context): Boolean {
        foldableHardware?.let { return it }
        val app = context.applicationContext
        val pc = runCatching { app.packageManager.hasSystemFeature(PackageManager.FEATURE_PC) }.getOrDefault(false)
        val hasHinge = !pc && (
            runCatching { app.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE) }
                .getOrDefault(false) ||
                runCatching {
                    app.getSystemService(SensorManager::class.java)?.getSensorList(Sensor.TYPE_HINGE_ANGLE)
                        ?.isNotEmpty() == true
                }.getOrDefault(false)
            )
        return WorkspacePolicy.fold(Build.MODEL, hasHinge, pc).also { foldableHardware = it }
    }

    private fun canHostActivities(context: Context, displayId: Int): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS) &&
            runCatching {
                checkNotNull(context.getSystemService(android.app.ActivityManager::class.java))
                    .isActivityStartAllowedOnDisplay(
                        context,
                        displayId,
                        android.content.Intent(context, com.termux.x11.MainActivity::class.java),
                    )
            }.getOrDefault(false)

    fun read(context: Context): DockStatus {
        val allDisplays = readDisplays(context)
        return DockState.decide(
            displays = if (!com.phoshdroid.app.WorkspaceRouting.phone(context)) {
                allDisplays
            } else {
                WorkspacePolicy.screens(allDisplays) { id ->
                    allDisplays.firstOrNull { it.id == id }?.canHostTasks ?: canHostActivities(context, id)
                }
            },
            inputs = readInputs(context),
            deskMode = deskMode(context),
        )
    }

    fun readDisplays(context: Context): List<DisplayInfo> {
        val manager =
            try {
                context.getSystemService(DisplayManager::class.java)
            } catch (e: Exception) {
                null
            } ?: return emptyList()
        val presentation =
            try {
                manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                    .map { it.displayId }
                    .toSet()
            } catch (e: Exception) {
                emptySet()
            }
        return manager.displays.mapNotNull { display ->
            try {
                val real = DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(real)
                val densityDpi =
                    runCatching {
                        context.createDisplayContext(display).resources.displayMetrics.densityDpi
                    }.getOrNull() ?: real.densityDpi
                DisplayInfo(
                    id = display.displayId,
                    isDefault = display.displayId == Display.DEFAULT_DISPLAY,
                    isPrivate = (display.flags and Display.FLAG_PRIVATE) != 0,
                    isPresentation = display.displayId in presentation,
                    width = real.widthPixels,
                    height = real.heightPixels,
                    densityDpi = densityDpi,
                    // The display's own physical density, which the UI mode rule
                    // measures the panel with. May be zero or nonsense; DockState
                    // falls back to densityDpi and then to "unknown".
                    xdpi = real.xdpi,
                    ydpi = real.ydpi,
                    refreshHz = display.refreshRate,
                    // One UI also advertises the other built-in Fold panel for presentation.
                    isInternal = Build.VERSION.SDK_INT >= 36 &&
                        Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 && display.isInternal,
                    canHostTasks = display.displayId == Display.DEFAULT_DISPLAY || canHostActivities(context, display.displayId),
                )
            } catch (e: Exception) {
                Log.w(TAG, "dock: skipped display ${display.displayId}: ${e.message}")
                null
            }
        }
    }

    fun readInputs(context: Context): InputPresence {
        val devices = mutableListOf<InputDeviceInfo>()
        val fold = foldable(context)
        try {
            val manager = context.getSystemService(InputManager::class.java) ?: return InputPresence()
            for (id in manager.inputDeviceIds) {
                val device =
                    try {
                        manager.getInputDevice(id)
                    } catch (e: Exception) {
                        null
                    } ?: continue
                if (!WorkspacePolicy.dockInput(fold, device.isVirtual, device.isExternal)) continue
                devices +=
                    InputDeviceInfo(
                        isVirtual = device.isVirtual,
                        sources = device.sources,
                        keyboardType = device.keyboardType,
                    )
            }
        } catch (e: Exception) {
            Log.w(TAG, "dock: input devices unreadable: ${e.message}")
        }
        return DockState.readInputs(devices)
    }

    /**
     * Temporary diagnostic: lists every `InputDevice` reported by `InputManager`
     * as `id=<n> name=<name> src=0x<hex> virtual=<bool> external=<bool> kbdType=<int>`,
     * comma-separated, so device logs show why a keyboard or pointer was rejected.
     */
    fun describeInputs(context: Context): String {
        val parts = mutableListOf<String>()
        try {
            val manager = context.getSystemService(InputManager::class.java) ?: return "none"
            for (id in manager.inputDeviceIds) {
                val device =
                    try {
                        manager.getInputDevice(id)
                    } catch (e: Exception) {
                        null
                    } ?: continue
                parts +=
                    "id=${device.id} name=${device.name} " +
                        "src=0x${Integer.toHexString(device.sources)} " +
                        "virtual=${device.isVirtual} external=${device.isExternal} " +
                        "kbdType=${device.keyboardType}"
            }
        } catch (e: Exception) {
            return "unreadable: ${e.message}"
        }
        return if (parts.isEmpty()) "none" else parts.joinToString(", ")
    }

    /**
     * `UI_MODE_TYPE_DESK`. Reported, never acted on by itself (a charging stand
     * sets it too; see [DockStatus]).
     */
    fun deskMode(context: Context): Boolean =
        try {
            context.getSystemService(UiModeManager::class.java)
                ?.currentModeType == Configuration.UI_MODE_TYPE_DESK
        } catch (e: Exception) {
            false
        }
}
