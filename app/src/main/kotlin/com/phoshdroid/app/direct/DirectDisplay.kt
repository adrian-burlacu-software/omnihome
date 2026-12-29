package com.phoshdroid.app.direct

import android.view.Surface
import java.io.File

/**
 * Omnihome: direct display's native side (direct-display/src/main/cpp/direct_display.c). It lends
 * Android's display buffers to Hyprland's direct display backend in the guest and shows what it
 * draws; touches and keys go back over the same socket. One at a time: each desktop session starts
 * a new one (the runtime dir, and with it the socket, is wiped before every session).
 */
object DirectDisplay {
    // Short on purpose: the app's side of the path already uses most of a Unix socket's 107
    // characters (a longer one is bound through its directory, see listen_at in the native side).
    const val SOCKET_NAME = "direct-display.sock"

    /** The same socket as the guest sees it (the runtime dir is its /run/user/1000). */
    const val GUEST_SOCKET = "/run/user/1000/$SOCKET_NAME"

    private val loaded by lazy { runCatching { System.loadLibrary("omnihome_direct_display") }.isSuccess }

    /** Starts lending buffers of [width] x [height] in the desktop's runtime dir; null, or why not. */
    @Synchronized
    fun start(runtimeDir: File, width: Int, height: Int): String? {
        if (!loaded) return "this build has no direct display library"
        stop()
        return nativeStart(width, height, File(runtimeDir, SOCKET_NAME).path)
    }

    private var attached: Surface? = null

    @Synchronized
    fun attach(surface: Surface) {
        if (!loaded) return
        attached = surface
        nativeAttach(surface)
    }

    /** Only the surface attached last: an older screen going away must not take the new one down. */
    @Synchronized
    fun detach(surface: Surface) {
        if (!loaded || attached !== surface) return
        attached = null
        nativeDetach()
    }

    @Synchronized
    fun stop() {
        if (!loaded) return
        attached = null
        nativeStop()
    }

    /** One touch: action 0 down, 1 move, 2 up, 3 cancel, 4 end of a set; x and y from 0 to 1. */
    fun touch(id: Int, action: Int, x: Float, y: Float) {
        if (loaded) nativeTouch(id, action, x, y)
    }

    /** A Linux input key code (KEY_*), pressed or released. */
    fun key(code: Int, down: Boolean) {
        if (loaded) nativeKey(code, down)
    }

    /** Frames the compositor has drawn since the session started. */
    fun frames(): Long = if (loaded) nativeFrames() else 0

    fun fps(): Double = if (loaded) nativeFps() else 0.0

    fun connected(): Boolean = loaded && nativeConnected()

    fun status(): String = if (loaded) nativeStatus() else ""

    @JvmStatic private external fun nativeStart(width: Int, height: Int, path: String): String?

    @JvmStatic private external fun nativeAttach(surface: Surface)

    @JvmStatic private external fun nativeDetach()

    @JvmStatic private external fun nativeStop()

    @JvmStatic private external fun nativeTouch(id: Int, action: Int, x: Float, y: Float)

    @JvmStatic private external fun nativeKey(code: Int, down: Boolean)

    @JvmStatic private external fun nativeFrames(): Long

    @JvmStatic private external fun nativeFps(): Double

    @JvmStatic private external fun nativeConnected(): Boolean

    @JvmStatic private external fun nativeStatus(): String
}
