package com.phoshdroid.app.launch

/** A panel swap, a charging dock or a keyboard on the cover is not a desktop request. */
object WorkspacePolicy {
    // Prefer the hardware capability. Some older Fold builds omit the public
    // hinge sensor. A convertible PC can have a hinge and a built-in keyboard.
    fun fold(model: String, hasHinge: Boolean = false, pc: Boolean = false) =
        !pc && (hasHinge || model.startsWith("SM-F9", ignoreCase = true))

    // Foldables may expose a built-in pointer even on the cover. Tablets can
    // instead report a physical keyboard case and touchpad as internal.
    fun dockInput(fold: Boolean, virtual: Boolean, external: Boolean) = !virtual && (!fold || external)

    fun phoneLayout(fold: Boolean, smallestWidthDp: Int) = fold || smallestWidthDp < 600

    fun innerPanel(panel: DisplayInfo?): Boolean {
        if (panel == null || panel.densityDpi <= 0) return false
        val short = minOf(panel.width, panel.height)
        val long = maxOf(panel.width, panel.height)
        return short * 160L >= 600L * panel.densityDpi && long < short * 1.65
    }

    fun target(status: DockStatus, fold: Boolean, windowDp: Int): Int? {
        status.launchDisplayId?.let { return it }
        return if (fold && innerPanel(status.builtin) && windowDp >= 600 &&
            status.keyboard && status.mouse) DockState.DEFAULT_DISPLAY else null
    }

    /** A monitor being present does not mean X has moved to it. */
    fun onDisplay(status: DockStatus, displayId: Int): DockStatus =
        if (status.launchDisplayId == displayId || !status.docked) status
        else status.copy(docked = false, displayId = DockState.DEFAULT_DISPLAY, display = null, launchDisplayId = null)

    /** Reserve headroom for a new desktop alongside a live phone workload.
     * A running desktop can always be resumed without another allocation. */
    fun deferDesktop(live: Boolean, phoneRunning: Boolean, lowMemory: Boolean, available: Long, threshold: Long): Boolean =
        !live && (lowMemory || (phoneRunning && available in 1..threshold + 400_000_000L))

    fun screens(displays: List<DisplayInfo>, allowed: (Int) -> Boolean): List<DisplayInfo> {
        val eligible = displays.filter {
            !it.isDefault && !it.isInternal && it.isPresentation && !it.isPrivate &&
                it.width > 0 && it.height > 0 && allowed(it.id)
        }
        // Multiple ambiguous targets stay on the built-in screen until the user chooses.
        return displays.filter { it.isDefault } + listOfNotNull(eligible.singleOrNull())
    }
}

/** Suppress repeat launches after dismissal. Invalidate an in-flight handover
 * as soon as its target disappears, even when the shell is still starting. */
class DockActivation {
    enum class Action { KEEP, HIDE, OPEN, OFFER }
    private var handled: Int? = null
    private var offered: Int? = null
    private var automatic: Int? = null
    var cancelled = false
        private set
    val isAutomatic get() = automatic != null

    fun manual(target: Int?) {
        handled = target
        offered = null
        automatic = null
        cancelled = false
    }

    private fun cancelAutomatic() {
        if (automatic != null) cancelled = true
        automatic = null
        handled = null
        offered = null
    }

    /** Recheck on the handover path itself. A display can disappear during the
     * listener debounce, while the launcher is still preparing Linux. */
    fun allowHandover(target: Int?, enabled: Boolean, unlocked: Boolean): Boolean {
        if (isAutomatic && (!enabled || !unlocked || automatic != target)) cancelAutomatic()
        return !cancelled
    }

    fun decide(
        target: Int?,
        enabled: Boolean,
        visible: Boolean,
        unlocked: Boolean,
        visibleDesktop: Int? = null,
    ): Action {
        if (!enabled) {
            cancelAutomatic()
            return Action.KEEP
        }
        if (offered != target) offered = null
        if (handled == target) return Action.KEEP
        val leaving = isAutomatic
        if (leaving) cancelAutomatic()
        handled = null
        if (leaving && (target == null || !unlocked || !visible)) return Action.HIDE
        if (target == null || !unlocked) return Action.KEEP
        if (!leaving && target == visibleDesktop) {
            // Attaching input while manually using X must not transfer ownership.
            handled = target
            return Action.KEEP
        }
        if (visible) {
            automatic = target
            handled = target
            cancelled = false
            return Action.OPEN
        }
        if (offered != target) {
            offered = target
            return Action.OFFER
        }
        return Action.KEEP
    }
}
