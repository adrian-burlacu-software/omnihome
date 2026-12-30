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
 * Handing over to the display activity is only valid when the desktop session is live
 * AND this process completed desktop bootstrap for it. A stopped or crashed desktop, or
 * an earlier failed bootstrap, takes the [LaunchAction.START] path instead.
 */
object LaunchDecision {
    fun decide(
        bootstrapInProgress: Boolean,
        bootstrapCompleted: Boolean,
        desktopRunning: Boolean,
    ): LaunchAction =
        when {
            bootstrapInProgress -> LaunchAction.WAIT
            bootstrapCompleted && desktopRunning -> LaunchAction.FORWARD
            // Everything else — a fresh process, a stopped session, a session that exited
            // or crashed, an earlier bootstrap that failed — starts a desktop session. A
            // failed bootstrap never sets bootstrapCompleted.
            else -> LaunchAction.START
        }
}
