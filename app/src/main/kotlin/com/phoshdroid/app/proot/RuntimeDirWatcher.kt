package com.phoshdroid.app.proot

import android.os.FileObserver
import java.io.File

/**
 * The one watch on the guest's runtime dir (its XDG_RUNTIME_DIR) for the whole session. Android
 * keeps one inotify watch per path in a process, so a second [FileObserver] on the same directory
 * takes the first one's events away: everything the app waits for there goes through this one.
 *
 * [onFile] gets the name of each file written there (closed after writing, or moved in by rename),
 * on the observer's thread. inotify, so an idle session costs nothing.
 */
class RuntimeDirWatcher(
    private val dir: File,
    private val onFile: (String) -> Unit,
) {
    private var observer: FileObserver? = null

    fun start() {
        stop()
        dir.mkdirs() // FileObserver refuses a path that does not exist
        observer =
            object : FileObserver(dir, CREATE or MOVED_TO or CLOSE_WRITE) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    if (path != null) onFile(path)
                }
            }.also { it.startWatching() }
    }

    fun stop() {
        observer?.stopWatching()
        observer = null
    }
}
