package com.phoshdroid.app.ime

import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Watches the guest's three text-focus state files and reports one settled answer at a time.
 *
 * inotify, so an idle session costs nothing: a [FileObserver] on the runtime dir listens for
 * any state file's `CREATE`, `MODIFY`, `MOVED_TO`, `DELETE` and `MOVED_FROM` (the guest replaces
 * a file by rename, so the event that carries a real change is usually `MOVED_TO`, and a deleted
 * stale file reports `DELETE`), and [start] reads all three files once for the case where they
 * were written before the observer existed.
 *
 * The three files are independent producers — [FILE] comes from the Wayland text-input sensor,
 * [A11Y_FILE] from the AT-SPI watcher and [CURSOR_FILE] from the Hyprland cursor-shape plugin —
 * and [TextFocusState] combines them: any one holding a field means text focus. A read therefore
 * always reads all three, so a `0` in one can never mask a `1` in another.
 *
 * Events arrive in bursts — one write fires `MODIFY` and then a close, an atomic replace fires
 * `CREATE` and `MOVED_TO` — so each event restarts a [debounceMs] timer and only the timer's
 * expiry reads the files. A focus bounce (a popup that takes focus for a frame while the field
 * the user is in still has it) therefore settles before the keyboard moves, and the keyboard
 * moves once per real change rather than once per inotify event.
 *
 * [onFocus] runs on the main thread: it ends in `InputMethodManager` calls and view focus,
 * which belong there. [stop] is safe to call twice and is what the session's end does.
 */
class TextFocusWatcher(
    private val dir: File,
    private val onFocus: (TextFocusState) -> Unit,
    private val debounceMs: Long = DEBOUNCE_MS,
    private val onReady: () -> Unit = {},
    private val onSteamPadChanged: (removed: Boolean) -> Unit = {},
) {
    private val handler = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null

    private val read =
        Runnable {
            onFocus(readState(dir))
        }

    fun start() {
        stop()
        // The guest wipes nothing here (SessionPrep does, before the session); the directory
        // exists by now, but FileObserver refuses a path that does not.
        dir.mkdirs()
        handler.post(read)
        val watching =
            object : FileObserver(dir, CREATE or MODIFY or MOVED_TO or DELETE or MOVED_FROM) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    // Share this directory watch: a second Android FileObserver can
                    // replace its native watch and break keyboard focus notifications.
                    if (path == "omarchy-ready") onReady()
                    if (path == "steam-pad-ready") handler.post {
                        if (observer === this) onSteamPadChanged(event and (DELETE or MOVED_FROM) != 0)
                    }
                    if (path in FILES) handler.post { schedule() }
                }
            }
        watching.startWatching()
        observer = watching
    }

    fun stop() {
        observer?.stopWatching()
        observer = null
        handler.removeCallbacks(read)
    }

    private fun schedule() {
        handler.removeCallbacks(read)
        handler.postDelayed(read, debounceMs)
    }

    companion object {
        /** The Wayland text-input sensor's state file inside the guest's runtime dir. */
        const val FILE = "omdroid-text-focus"

        /** The AT-SPI (accessibility bus) watcher's state file, same directory and format. */
        const val A11Y_FILE = "omdroid-text-focus-a11y"

        /** The Hyprland cursor-shape plugin's state file, same directory and format. */
        const val CURSOR_FILE = "omdroid-text-focus-cursor"

        private val FILES = setOf(FILE, A11Y_FILE, CURSOR_FILE)

        /** Long enough to swallow one burst of inotify events, short enough to feel instant. */
        const val DEBOUNCE_MS = 200L

        internal fun readState(dir: File): TextFocusState =
            TextFocusState(
                inputMethod = record(dir, FILE),
                accessibility = record(dir, A11Y_FILE),
                cursor = record(dir, CURSOR_FILE),
            )

        private fun record(
            dir: File,
            name: String,
        ): TextFocus =
            try {
                val file = File(dir, name)
                if (file.isFile) TextFocus.parse(file.readText()) else TextFocus.NONE
            } catch (e: Exception) {
                TextFocus.NONE
            }
    }
}
