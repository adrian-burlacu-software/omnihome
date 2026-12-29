package com.phoshdroid.app.experiments

import android.view.Surface
import java.io.File

/**
 * Omnihome: direct display, stage 1 (Settings > Experiments). The native side
 * (direct-display/src/main/cpp/direct_display.c) lends Android display buffers to the desktop's
 * `omnihome-display-demo`, which draws into them with its own GPU driver, and shows each finished
 * frame: no X server, no copy. See docs/experiments/display-test.
 */
object DirectDisplay {
    // Short on purpose: the app's side of the path already uses most of a Unix socket's 107
    // characters (a longer one is bound through its directory, see listen_at in the native side).
    const val SOCKET_NAME = "direct-display.sock"

    private val loaded by lazy { runCatching { System.loadLibrary("omnihome_direct_display") }.isSuccess }

    /** The desktop's runtime directory (its /run/user/1000), or null before the first start. */
    fun runtimeDir(filesDir: File): File? = File(filesDir, "usr/tmp/omarchy-runtime").takeIf { it.isDirectory }

    /** Starts serving [surface]; returns null, or why it could not start. */
    fun start(surface: Surface, width: Int, height: Int, runtimeDir: File): String? =
        if (!loaded) "The direct display library is missing from this build."
        else nativeStart(surface, width, height, File(runtimeDir, SOCKET_NAME).path)

    fun stop() {
        if (loaded) nativeStop()
    }

    fun status(): String = if (loaded) nativeStatus() else ""

    @JvmStatic private external fun nativeStart(surface: Surface, width: Int, height: Int, path: String): String?

    @JvmStatic private external fun nativeStop()

    @JvmStatic private external fun nativeStatus(): String
}
