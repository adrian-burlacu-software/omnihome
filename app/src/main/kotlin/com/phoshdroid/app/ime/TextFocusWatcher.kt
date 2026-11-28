package com.phoshdroid.app.ime

import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Watches the guest's two text-focus state files and reports one settled answer at a time.
 *
 * inotify, so an idle session costs nothing: a [FileObserver] on the runtime dir listens for
 * either state file's `CREATE`, `MODIFY` and `MOVED_TO` (the guest replaces a file by rename, so
 * the event that carries a real change is usually `MOVED_TO`), and [start] reads both files once
 * for the case where they were written before the observer existed.
 *
 * The two files are independent producers — [FILE] comes from the Wayland text-input sensor and
 * [A11Y_FILE] from the AT-SPI watcher — and [TextFocusState] combines them: either one holding a
 * field means text focus. A read therefore always reads both, so a change in one cannot hide the
 * other's answer.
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
) {
    private val handler = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null

    private val read =
        Runnable {
            onFocus(readState())
        }

    fun start() {
        stop()
        // The guest wipes nothing here (SessionPrep does, before the session); the directory
        // exists by now, but FileObserver refuses a path that does not.
        dir.mkdirs()
        handler.post(read)
        val watching =
            object : FileObserver(dir, CREATE or MODIFY or MOVED_TO) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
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

    private fun readState(): TextFocusState =
        TextFocusState(
            inputMethod = record(FILE),
            accessibility = record(A11Y_FILE),
        )

    private fun record(name: String): TextFocus =
        try {
            val file = File(dir, name)
            if (file.isFile) TextFocus.parse(file.readText()) else TextFocus.NONE
        } catch (e: Exception) {
            TextFocus.NONE
        }

    companion object {
        /** The Wayland text-input sensor's state file inside the guest's runtime dir. */
        const val FILE = "omdroid-text-focus"

        /** The AT-SPI (accessibility bus) watcher's state file, same directory and format. */
        const val A11Y_FILE = "omdroid-text-focus-a11y"

        private val FILES = setOf(FILE, A11Y_FILE)

        /** Long enough to swallow one burst of inotify events, short enough to feel instant. */
        const val DEBOUNCE_MS = 200L
    }
}
