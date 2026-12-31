package com.phoshdroid.app

import java.io.Closeable
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel

/** Desktop can outlive several Steam clients. Keep one writer, but route input
 * only while the current client reports a successful attachment. */
internal class DesktopSteamPad(
    private val directory: File,
    private val route: (SteamPad?) -> Unit,
) : Closeable {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val pad = SteamPad.forDesktop()
    private var closed = false

    init {
        pad.prepare(directory, scope)
        refresh()
    }

    fun refresh(removed: Boolean = false) {
        if (closed) return
        // A rapid restart can recreate the marker before the delete callback runs.
        if (!removed) pad.refresh(directory)
        route(pad.takeIf { !removed && it.ready && it.steamAttached })
    }

    override fun close() {
        if (closed) return
        closed = true
        route(null)
        pad.close()
        scope.cancel()
    }
}
