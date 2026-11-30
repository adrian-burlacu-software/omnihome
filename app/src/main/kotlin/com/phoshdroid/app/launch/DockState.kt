package com.phoshdroid.app.launch

/** One display, as the dock decision sees it (a1). */
data class DisplayInfo(
    val id: Int,
    val isDefault: Boolean,
    val isPrivate: Boolean,
    val isPresentation: Boolean,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
)

/** The input devices Android reports, for the dock log line and desk UI decision. */
data class InputPresence(
    val keyboard: Boolean = false,
    val mouse: Boolean = false,
)

/**
 * One input device, as the dock/desk decision sees it — a pure mirror of the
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
 * [desk] is separate from [docked] and drives the guest UI mode (`UiModeFile`)
 * only: true when [docked] OR when both a physical [keyboard] and a physical
 * pointing device ([mouse] or touchpad) are attached. Keeping [docked]
 * display-only ensures a keyboard case never alters display selection or
 * scaling, and that a plain charging dock (which sets [deskMode]) never flips
 * a handheld phone into desktop layout.
 *
 * [deskMode] is Android's `Configuration.UI_MODE_TYPE_DESK`. It is reported for
 * the log and for the report only; it never decides [docked] or [desk] on its
 * own, because a plain charging dock sets it too and flipping the phone's UI to
 * the desktop layout with no monitor or keyboard+pointer attached would be a
 * regression (see the round report).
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
     * Whether the guest should show the desktop UI (for `UiModeFile` only):
     * docked to an external monitor, OR sitting at a physical keyboard and pointer.
     */
    val desk: Boolean
        get() = DockState.desk(docked = docked, keyboard = keyboard, mouse = mouse)
}

/**
 * The dock and desk decisions (a1), pure: displays and inputs in, docked/desk
 * state and the target display out. The Android edge that feeds it lives in
 * `DockStatusReader`; the unit tests drive this object with dummy displays and
 * input devices.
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
     * Whether the guest UI mode should be `desktop`: docked (an external monitor
     * is present) OR the owner is sitting at a physical keyboard and pointer
     * (mouse or touchpad).
     *
     * Separate from [DockStatus.docked], which stays strictly display-only so
     * display selection (`displayId`, `launchDisplayId`), scaling and session
     * relocation never change without an external monitor, and a charging dock
     * setting `UI_MODE_TYPE_DESK` cannot flip a handheld device to desktop mode.
     */
    fun desk(
        docked: Boolean,
        keyboard: Boolean,
        mouse: Boolean,
    ): Boolean = docked || (keyboard && mouse)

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
            launchDisplayId = if (external.isPrivate) null else external.id,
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
        val private = if (display.isPrivate) " private" else ""
        val kbd = if (status.keyboard) 1 else 0
        val mouse = if (status.mouse) 1 else 0
        return "dock: docked display=${display.id} ${display.width}x${display.height}" +
            "@${display.densityDpi}$private kbd=$kbd mouse=$mouse"
    }
}
