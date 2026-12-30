package com.phoshdroid.app

import androidx.lifecycle.ViewModel

/** One explicit Start Steam tap survives folding, never process death.
 * There is no download permission here. Only a new Android confirmation
 * on the current revision can issue an install. */
internal class SteamConnection : ViewModel() {
    enum class Step { START, WAIT, READY, CHANGED, STOPPED, TIMEOUT }

    class Attempt(
        val game: LibraryGame?,
        shelf: SteamShelf,
        desktopRunning: Boolean,
        private val start: Long,
    ) {
        val session = if (desktopRunning) null else HomeLibrary.Session()
        private val oldProfile = shelf.profile
        private val oldRevision = shelf.revision
        private var requested = false
        private var observed = false

        fun expired(now: Long) = now - start !in 0L until 120_000L

        /** Called only after a foreground refresh. The first scan must replace
         * the cached revision, even when Desktop was already running. */
        fun advance(now: Long, shelf: SteamShelf, games: List<LibraryGame>): Step {
            if (expired(now)) return Step.TIMEOUT
            if (session?.ready == false || !shelf.managed) return Step.CHANGED
            if (game != null && (oldProfile != shelf.profile || oldRevision == shelf.revision ||
                    game.name != shelf.titles[game.id] || !shelf.canInstall(game.id, games))) return Step.CHANGED
            if (shelf.running) {
                observed = true
                return if (shelf.controlReady) Step.READY else Step.WAIT
            }
            // Steam holds its lock across updater restarts. Losing it after
            // observing startup ends this attempt, even if no window appeared.
            if (observed) return Step.STOPPED
            if (requested) return Step.WAIT
            requested = true
            return Step.START
        }
    }

    var current: Attempt? = null
        private set

    fun begin(game: LibraryGame?, shelf: SteamShelf, desktopRunning: Boolean, now: Long): Attempt? {
        if (current != null || !shelf.managed) return null
        return Attempt(game, shelf, desktopRunning, now).also { current = it }
    }

    fun finish(attempt: Attempt) {
        if (current === attempt) current = null
    }
}
