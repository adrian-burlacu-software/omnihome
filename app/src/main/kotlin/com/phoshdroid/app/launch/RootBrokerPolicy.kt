package com.phoshdroid.app.launch

import android.content.ComponentCallbacks2
import java.io.File

/**
 * Lifecycle policy for the fake-root broker (`omdroid-rootd.py`).
 *
 * The broker runs in a second proot process (~15–20 MB RSS plus 2 extra process
 * slots toward Android's phantom-process limit). On 4–6 GB devices:
 * - Desktop sessions start the broker lazily on the first `sudo` / `fakeroot`
 *   request (the guest client touches `<prefix>/tmp/omdroid-root/wake`),
 *   avoiding boot CPU contention and idle memory overhead.
 * - Idle timeout (`LOW_MEM_IDLE_TIMEOUT_S`) lets an idle broker exit cleanly
 *   between infrequent `sudo` uses.
 * - On Android memory pressure (`onTrimMemory` / `onLowMemory`), the host writes
 *   `<prefix>/tmp/omdroid-root/reclaim`; the broker exits only once zero active
 *   requests remain, never interrupting an in-flight `pacman` or `makepkg` run.
 *
 * Headless AI sessions keep eager broker start unchanged.
 */
object RootBrokerPolicy {
    /** Directory under `<prefix>/tmp` shared with the guest's `/tmp/omdroid-root`. */
    const val DIR = "omdroid-root"

    /** Presence file written while ProotService is watching [WAKE_FILE] for on-demand start. */
    const val WATCHER_FILE = "watcher"

    /** Trigger written by `omdroid_root.py` when the broker socket is absent. */
    const val WAKE_FILE = "wake"

    /** Graceful reclaim request written by `ProotService` on memory pressure. */
    const val RECLAIM_FILE = "reclaim"

    /** Idle timeout (seconds) handed to `omdroid-rootd.py` in desktop sessions. */
    const val DESKTOP_IDLE_TIMEOUT_S = 300

    /** Retained alias for tests and callers expecting the original constant name. */
    const val LOW_MEM_IDLE_TIMEOUT_S = DESKTOP_IDLE_TIMEOUT_S

    fun startEagerly(
        sessionKind: SessionKind,
        @Suppress("UNUSED_PARAMETER") lowMemory: Boolean,
    ): Boolean =
        when (sessionKind) {
            SessionKind.AI -> true
            // Desktop sessions always wake the fake-root broker on demand via
            // <prefix>/tmp/omdroid-root/wake, avoiding boot CPU contention and
            // ~15-20 MB RSS + 2 phantom-process slots when sudo is never used.
            SessionKind.DESKTOP -> false
        }

    fun idleTimeoutSeconds(
        sessionKind: SessionKind,
        @Suppress("UNUSED_PARAMETER") lowMemory: Boolean,
    ): Int =
        if (sessionKind == SessionKind.DESKTOP) {
            DESKTOP_IDLE_TIMEOUT_S
        } else {
            0
        }

    @Suppress("DEPRECATION")
    fun shouldReclaimOnTrim(
        level: Int,
        sessionKind: SessionKind?,
        brokerRunning: Boolean,
    ): Boolean {
        if (sessionKind != SessionKind.DESKTOP || !brokerRunning) return false
        return level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
    }

    fun shouldReclaimOnLowMemory(
        sessionKind: SessionKind?,
        brokerRunning: Boolean,
    ): Boolean = sessionKind == SessionKind.DESKTOP && brokerRunning

    fun writeReclaimMarker(tmpDir: File): File {
        val dir = File(tmpDir, DIR)
        dir.mkdirs()
        val marker = File(dir, RECLAIM_FILE)
        marker.writeText("reclaim\n")
        return marker
    }
}
