package com.phoshdroid.app.launch

/** A panel swap, a charging dock or a keyboard on the cover is not a desktop request. */
object WorkspacePolicy {
    fun fold(model: String) = model.startsWith("SM-F9", ignoreCase = true)

    fun phoneFirst(fold: Boolean, smallestWidthDp: Int) = fold || smallestWidthDp < 600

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

    fun screens(displays: List<DisplayInfo>, allowed: (Int) -> Boolean): List<DisplayInfo> {
        val eligible = displays.filter {
            !it.isDefault && it.isPresentation && !it.isPrivate &&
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

    fun decide(target: Int?, enabled: Boolean, visible: Boolean, unlocked: Boolean): Action {
        if (!enabled) {
            manual(null)
            return Action.KEEP
        }
        if (offered != target) offered = null
        if (handled == target) return Action.KEEP
        val leaving = automatic != null
        if (leaving) cancelled = true
        automatic = null
        handled = null
        if (target == null || !unlocked) return if (leaving) Action.HIDE else Action.KEEP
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
