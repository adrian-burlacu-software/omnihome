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
    const val LEGACY_SWITCH = "omnihome-direct-legacy"

    /** The same socket as the guest sees it (the runtime dir is its /run/user/1000). */
    const val GUEST_SOCKET = "/run/user/1000/$SOCKET_NAME"

    private val loaded by lazy { runCatching { System.loadLibrary("omnihome_direct_display") }.isSuccess }

    /** Starts lending buffers of [width] x [height] in the desktop's runtime dir; null, or why not. */
    private var runtimeDir: File? = null

    /** The size of the surface shown now (portrait or landscape), or null when nothing runs. */
    @Volatile var size: Pair<Int, Int>? = null
        private set

    /**
     * Buffers are the surface's size over this, each axis, and Android's compositor scales them
     * up to the surface: 2 for a desktop drawn on the CPU, which then draws a quarter of the
     * pixels (SoftwareResolution's half path). Kept for a resize.
     */
    @Volatile var divisor = 1

    /** The buffers' size, which is the compositor's output: the surface's over [divisor]. */
    fun bufferSize(width: Int, height: Int): Pair<Int, Int> =
        divisor.coerceAtLeast(1).let { d -> (width + d - 1) / d to (height + d - 1) / d }

    @Synchronized
    fun start(runtimeDir: File, width: Int, height: Int): String? {
        if (!loaded) return "this build has no direct display library"
        stop()
        // A file the desktop can make (touch /tmp/omnihome-direct-legacy, beside the runtime dir,
        // which every launch empties) runs this session the way Android 12 to 15 must: buffers
        // handed back when the next frame replaces them, not by Android 16's release call. For
        // testing that path on a newer phone.
        val legacy = File(runtimeDir.parentFile, LEGACY_SWITCH).exists()
        if (legacy) android.util.Log.i("Phoshdroid", "direct display: the pre-Android 16 buffer release, by request")
        val error = nativeStart(width, height, divisor.coerceAtLeast(1), legacy, File(runtimeDir, SOCKET_NAME).path)
        if (error == null) {
            this.runtimeDir = runtimeDir
            size = width to height
            // The session's size for the guest's watcher (omarchy-watch.py direct_display_size):
            // the compositor's, the buffers'.
            runCatching {
                val (bw, bh) = bufferSize(width, height)
                val tmp = File(runtimeDir, ".omnihome-direct-size.tmp")
                tmp.writeText("${bw}x$bh\n")
                tmp.renameTo(File(runtimeDir, "omnihome-direct-size"))
            }
        }
        return error
    }

    /**
     * The screen turned: new buffers of [width] x [height] in place of the old. The compositor
     * loses its connection, reconnects within half a second and takes the new size as a new mode
     * of the same output, so windows are laid out again rather than the desktop restarting.
     */
    @Synchronized
    fun resize(width: Int, height: Int): String? {
        val dir = runtimeDir ?: return "not running"
        if (size == (width to height)) return null
        android.util.Log.i("Phoshdroid", "direct display: ${size?.first}x${size?.second} -> ${width}x$height")
        return start(dir, width, height)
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
        size = null
        nativeStop()
    }

    /**
     * One touch: action 0 down, 1 move, 2 up, 3 cancel, 4 end of a set; x and y from 0 to 1;
     * [timeNs] when it happened (MotionEvent's time), 0 for now.
     */
    fun touch(id: Int, action: Int, x: Float, y: Float, timeNs: Long = 0) {
        if (loaded) nativeTouch(id, action, x, y, timeNs)
    }

    /** A Linux input key code (KEY_*), pressed or released. */
    fun key(code: Int, down: Boolean) {
        if (loaded) nativeKey(code, down)
    }

    /** Frames the compositor has drawn since the session started. */
    fun frames(): Long = if (loaded) nativeFrames() else 0

    fun fps(): Double = if (loaded) nativeFps() else 0.0

    fun connected(): Boolean = loaded && nativeConnected()

    /** How many times the compositor connected since the session started. */
    fun connections(): Long = if (loaded) nativeConnections() else 0

    fun status(): String = if (loaded) nativeStatus() else ""

    @JvmStatic private external fun nativeStart(width: Int, height: Int, divisor: Int, legacy: Boolean, path: String): String?

    @JvmStatic private external fun nativeAttach(surface: Surface)

    @JvmStatic private external fun nativeDetach()

    @JvmStatic private external fun nativeStop()

    @JvmStatic private external fun nativeTouch(id: Int, action: Int, x: Float, y: Float, timeNs: Long)

    @JvmStatic private external fun nativeKey(code: Int, down: Boolean)

    @JvmStatic private external fun nativeFrames(): Long

    @JvmStatic private external fun nativeFps(): Double

    @JvmStatic private external fun nativeConnected(): Boolean

    @JvmStatic private external fun nativeConnections(): Long

    @JvmStatic private external fun nativeStatus(): String
}
