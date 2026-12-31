package com.phoshdroid.app.launch

import kotlin.math.hypot

/**
 * One display, as the dock decision sees it (a1).
 *
 * [xdpi]/[ydpi] are the display's own physical densities from `DisplayMetrics`
 * (not the logical [densityDpi], which a density override can rewrite); the UI
 * mode rule measures the built-in panel's diagonal from them. Zero or nonsense
 * values are expected on some devices and handled by [DockState.diagonalInches].
 */
data class DisplayInfo(
    val id: Int,
    val isDefault: Boolean,
    val isPrivate: Boolean,
    val isPresentation: Boolean,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val xdpi: Float = 0f,
    val ydpi: Float = 0f,
    val refreshHz: Float = 0f,
    val isInternal: Boolean = false,
    val canHostTasks: Boolean = true,
)

/** The input devices Android reports, for the dock log line and the UI mode rule. */
data class InputPresence(
    val keyboard: Boolean = false,
    val mouse: Boolean = false,
)

/**
 * One input device, as the dock decision sees it — a pure mirror of the
 * `android.view.InputDevice` fields `DockStatusReader` extracts so unit tests
 * run on the JVM without Android classes.
 */
data class InputDeviceInfo(
    val isVirtual: Boolean,
    val sources: Int,
    val keyboardType: Int,
)

/**
 * The dock state at one moment.
 *
 * [docked] stays strictly display-only: true only when an external (non-default)
 * display is present. [displayId] is where the desktop should be drawn (the
 * external display when docked, else [DockState.DEFAULT_DISPLAY]), and
 * [launchDisplayId] is the value to hand `ActivityOptions.setLaunchDisplayId`
 * (null when the target is private or there is no external display).
 *
 * [keyboard] and [builtinDiagonalInches] are what the guest UI mode rule
 * ([UiModePolicy]) reads; docking no longer decides the UI mode at all, so a
 * monitor with no keyboard stays mobile and a foldable's cover panel can never
 * flip to desktop just because Android reports a second display.
 *
 * [deskMode] is Android's `Configuration.UI_MODE_TYPE_DESK`. It is reported for
 * the log and for the report only; it never decides anything on its own,
 * because a plain charging dock sets it too and flipping the phone's UI to the
 * desktop layout with no monitor or keyboard attached would be a regression
 * (see the round report).
 */
data class DockStatus(
    val docked: Boolean,
    val displayId: Int,
    val display: DisplayInfo?,
    val launchDisplayId: Int?,
    val keyboard: Boolean,
    val mouse: Boolean,
    val deskMode: Boolean,
    /** The built-in (default) display, for the UI scale when undocked (F6); null if unreadable. */
    val builtin: DisplayInfo? = null,
) {
    /**
     * The built-in panel's diagonal in inches, measured from its real pixels
     * and its own xdpi/ydpi; null when no density is usable (an unknown size
     * keeps the mobile layout).
     */
    val builtinDiagonalInches: Double?
        get() = DockState.diagonalInches(builtin)
}

/**
 * The dock decision and the built-in panel measurement (a1/r13), pure: displays
 * and inputs in, docked state, the target display and the panel diagonal out.
 * The Android edge that feeds it lives in `DockStatusReader`; the unit tests
 * drive this object with dummy displays and input devices.
 *
 * A display counts as external when it is not [DockStatus.displayId]'s default
 * display. Public presentation displays win over private ones, then the lowest
 * id, so a simulated secondary display, a USB-C monitor and a DeX desktop all
 * resolve to one id deterministically.
 */
object DockState {
    /** `Display.DEFAULT_DISPLAY`; mirrors the platform constant without depending on it. */
    const val DEFAULT_DISPLAY = 0

    /** `InputDevice.SOURCE_KEYBOARD`; mirrors the platform constant without depending on it. */
    const val SOURCE_KEYBOARD = 0x00000101

    /** `InputDevice.SOURCE_MOUSE`; mirrors the platform constant without depending on it. */
    const val SOURCE_MOUSE = 0x00002002

    /** `InputDevice.SOURCE_TOUCHPAD`; mirrors the platform constant without depending on it. */
    const val SOURCE_TOUCHPAD = 0x00100008

    /** `InputDevice.KEYBOARD_TYPE_ALPHABETIC`; mirrors the platform constant without depending on it. */
    const val KEYBOARD_TYPE_ALPHABETIC = 2

    /**
     * The built-in panel's diagonal in inches, or null when it cannot be
     * measured: no display, a zero dimension, or no usable density.
     *
     * Uses the display's own [DisplayInfo.xdpi]/[DisplayInfo.ydpi] when both are
     * sane (a physical density can be zero, or nonsense like 1.0, on some
     * devices), else the logical [DisplayInfo.densityDpi] for both axes. If
     * neither is usable the size is unknown, and the UI mode rule keeps mobile.
     */
    fun diagonalInches(display: DisplayInfo?): Double? {
        if (display == null) return null
        if (display.width <= 0 || display.height <= 0) return null
        val ownX = display.xdpi.toDouble().takeIf { usableDpi(it) }
        val ownY = display.ydpi.toDouble().takeIf { usableDpi(it) }
        val own = if (ownX != null && ownY != null) ownX to ownY else null
        val fallback = display.densityDpi.toDouble().takeIf { usableDpi(it) }
        val x = own?.first ?: fallback ?: return null
        val y = own?.second ?: fallback ?: return null
        return hypot(display.width / x, display.height / y)
    }

    /**
     * A density that can measure a screen. Real panels sit around 150-650 dpi;
     * the window is wide enough for a 4K desktop monitor and narrow enough to
     * reject the zero and 1.0 values some devices report.
     */
    private fun usableDpi(dpi: Double): Boolean = dpi.isFinite() && dpi in MIN_USABLE_DPI..MAX_USABLE_DPI

    private const val MIN_USABLE_DPI = 50.0
    private const val MAX_USABLE_DPI = 1200.0

    /**
     * Classifies connected input devices into [InputPresence].
     *
     * Non-virtual devices only (`!isVirtual`): virtual devices (including the
     * on-screen IME, `id=-1 Virtual`) never count, and button-only key devices
     * (`gpio-keys`, `pmic_pwrkey`, non-alphabetic) are excluded. A tablet
     * keyboard case is reported by Android as a built-in (non-external) device,
     * so `isExternal` is deliberately not consulted.
     *
     * - `keyboard`: `!isVirtual && SOURCE_KEYBOARD && KEYBOARD_TYPE_ALPHABETIC`.
     * - `mouse`: `!isVirtual && (SOURCE_MOUSE || SOURCE_TOUCHPAD)`, so a
     *   touchpad-only case counts as a pointer alongside a traditional mouse.
     */
    fun readInputs(devices: List<InputDeviceInfo>): InputPresence {
        var keyboard = false
        var mouse = false
        for (device in devices) {
            if (device.isVirtual) continue
            if (hasSource(device.sources, SOURCE_KEYBOARD) &&
                device.keyboardType == KEYBOARD_TYPE_ALPHABETIC
            ) {
                keyboard = true
            }
            if (hasSource(device.sources, SOURCE_MOUSE) ||
                hasSource(device.sources, SOURCE_TOUCHPAD)
            ) {
                mouse = true
            }
        }
        return InputPresence(keyboard = keyboard, mouse = mouse)
    }

    private fun hasSource(
        sources: Int,
        source: Int,
    ): Boolean = (sources and source) == source

    fun decide(
        displays: List<DisplayInfo>,
        inputs: InputPresence = InputPresence(),
        deskMode: Boolean = false,
    ): DockStatus {
        val external =
            displays
                .filter { !it.isDefault }
                .sortedWith(
                    compareByDescending<DisplayInfo> { it.isPresentation }
                        .thenByDescending { !it.isPrivate && it.canHostTasks }
                        .thenByDescending { !it.isPrivate }
                        .thenBy { it.id },
                ).firstOrNull()
        val builtin = displays.firstOrNull { it.isDefault }
        if (external == null) {
            return DockStatus(
                docked = false,
                displayId = DEFAULT_DISPLAY,
                display = null,
                launchDisplayId = null,
                keyboard = inputs.keyboard,
                mouse = inputs.mouse,
                deskMode = deskMode,
                builtin = builtin,
            )
        }
        return DockStatus(
            docked = true,
            displayId = external.id,
            display = external,
            launchDisplayId = if (external.isPrivate || !external.canHostTasks) null else external.id,
            keyboard = inputs.keyboard,
            mouse = inputs.mouse,
            deskMode = deskMode,
            builtin = builtin,
        )
    }

    /**
     * The one line the device round greps: `dock: docked display=2 1920x1080@213
     * kbd=1 mouse=1`, or `dock: undocked`. A private target adds ` private` so a
     * refusal to launch on it is visible next to the id.
     */
    fun logLine(status: DockStatus): String {
        val display = status.display ?: return "dock: undocked"
        val access =
            when {
                display.isPrivate -> " private"
                !display.canHostTasks -> " mirror"
                else -> ""
            }
        val kbd = if (status.keyboard) 1 else 0
        val mouse = if (status.mouse) 1 else 0
        return "dock: docked display=${display.id} ${display.width}x${display.height}" +
            "@${display.densityDpi}$access kbd=$kbd mouse=$mouse"
    }
}
