package com.phoshdroid.app.direct

import android.content.Context
import android.os.Build
import android.view.WindowManager
import com.phoshdroid.app.settings.PhoshdroidPreferences
import java.io.File

/**
 * Omnihome: which display path this desktop session takes. With Settings > Direct display on,
 * [begin] starts lending buffers before the session starts (the compositor has to draw for the
 * desktop to come up at all) and the session is told to run Hyprland on the direct display
 * aquamarine, without cage and X11 (rootfs/overlay/etc/phoshdroid/lib-direct/README.md). When it
 * draws nothing, [fallBack] records why, and the launcher starts the session again on X11; the
 * reason stays until the app process ends, so this run does not try Direct again.
 */
object DirectDisplayMode {
    /** How long the compositor has to draw its first frame before the session goes back to X11. */
    const val FIRST_FRAME_TIMEOUT_MS = 45_000L

    /** "WxH" while this session runs on direct display, else null. */
    @Volatile var sessionSize: String? = null
        private set

    /** Why direct display was given up in this app process, or null. */
    @Volatile var fallbackReason: String? = null
        private set

    val active: Boolean get() = sessionSize != null

    /** Settings > Direct display is on, and nothing ruled it out in this process. */
    fun wanted(context: Context): Boolean = PhoshdroidPreferences(context).directDisplay && fallbackReason == null

    /**
     * Decides this session's path; true when it is direct display. [halfResolution]: the desktop
     * is drawn on the CPU at half each axis (SoftwareResolution) and shown scaled up.
     */
    fun begin(
        context: Context,
        prefixDir: File,
        halfResolution: Boolean = false,
    ): Boolean {
        sessionSize = null
        if (!wanted(context)) {
            DirectDisplay.stop() // a previous session's, if any
            return false
        }
        if (Build.VERSION.SDK_INT < 36) {
            fallBack("needs Android 16")
            return false
        }
        // The whole display, portrait to begin with; the desktop screen resizes when it is turned.
        val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val width = minOf(bounds.width(), bounds.height())
        val height = maxOf(bounds.width(), bounds.height())
        val runtime = File(prefixDir, "tmp/omarchy-runtime").apply { mkdirs() }
        DirectDisplay.divisor = if (halfResolution) 2 else 1
        val error = DirectDisplay.start(runtime, width, height)
        if (error != null) {
            fallBack(error)
            return false
        }
        val (bw, bh) = DirectDisplay.bufferSize(width, height)
        sessionSize = "${bw}x$bh"
        return true
    }

    fun fallBack(reason: String) {
        android.util.Log.w("Phoshdroid", "direct display: falling back to X11: $reason")
        fallbackReason = reason
        sessionSize = null
    }
}
