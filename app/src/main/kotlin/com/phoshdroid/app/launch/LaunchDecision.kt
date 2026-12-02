package com.phoshdroid.app.launch

/** What a launcher entry point does with a launch request. */
enum class LaunchAction {
    /** A bootstrap is already running in this process: show the splash and wait. */
    WAIT,

    /** The desktop is up: bring the display activity forward. */
    FORWARD,

    /** Nothing is up: start a session. */
    START,
}

/**
 * The one launch rule, shared by `onCreate`, `onNewIntent` and `onResume`.
 *
 * Handing over to the X11 display activity is only valid when a [SessionKind.DESKTOP]
 * session is live AND this process completed desktop bootstrap for it. Any other live
 * session kind (such as [SessionKind.AI]), a stopped or crashed desktop, or an earlier
 * failed bootstrap all take the [LaunchAction.START] path instead of forwarding onto a
 * blank X11 surface.
 */
object LaunchDecision {
    fun decide(
        bootstrapInProgress: Boolean,
        bootstrapCompleted: Boolean,
        activeKind: SessionKind?,
    ): LaunchAction =
        when {
            bootstrapInProgress -> LaunchAction.WAIT
            bootstrapCompleted && activeKind == SessionKind.DESKTOP -> LaunchAction.FORWARD
            // Everything else — a fresh process, a non-desktop session (e.g. AI),
            // a stopped session, a session that exited or crashed, an earlier bootstrap
            // that failed — starts a desktop session. A failed bootstrap never sets
            // bootstrapCompleted.
            else -> LaunchAction.START
        }
}
