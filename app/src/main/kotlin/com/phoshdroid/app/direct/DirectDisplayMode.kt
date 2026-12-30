package com.phoshdroid.app.direct

import android.content.Context
import android.view.WindowManager
import java.io.File

/**
 * Omnihome: the desktop session's display. [begin] starts lending buffers before the session
 * starts (the compositor has to draw for the desktop to come up at all), and the session runs
 * Hyprland on the direct display aquamarine (rootfs/overlay/etc/phoshdroid/lib-direct/README.md).
 */
object DirectDisplayMode {
    /** How long the compositor has to draw its first frame before the session is given up. */
    const val FIRST_FRAME_TIMEOUT_MS = 45_000L

    /** "WxH" while this session runs, else null. */
    @Volatile var sessionSize: String? = null
        private set

    val active: Boolean get() = sessionSize != null

    /**
     * Starts the display for this session; null when it is up, else why not. [halfResolution]:
     * the desktop is drawn on the CPU at half each axis (SoftwareResolution) and shown scaled up.
     */
    fun begin(
        context: Context,
        prefixDir: File,
        halfResolution: Boolean = false,
    ): String? {
        sessionSize = null
        DirectDisplay.stop() // a previous session's, if any
        // The whole display, portrait to begin with; the desktop screen resizes when it is turned.
        val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val width = minOf(bounds.width(), bounds.height())
        val height = maxOf(bounds.width(), bounds.height())
        val runtime = File(prefixDir, "tmp/omarchy-runtime").apply { mkdirs() }
        DirectDisplay.divisor = if (halfResolution) 2 else 1
        DirectDisplay.start(runtime, width, height)?.let { return it }
        val (bw, bh) = DirectDisplay.bufferSize(width, height)
        sessionSize = "${bw}x$bh"
        return null
    }

    fun end() {
        sessionSize = null
    }
}
