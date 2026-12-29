package com.phoshdroid.app.experiments

import android.hardware.HardwareBuffer
import java.io.File

/**
 * Omnihome: the GPU display test (Settings > Experiments).
 *
 * The question it answers: can the desktop's own GPU driver draw straight into a buffer from
 * Android's display allocator, so a future display path needs no X server and no copy? Android
 * allocates the buffer here and hands it to the desktop over a socket in the shared runtime
 * directory; the desktop's `omnihome-display-test` imports it with Vulkan, draws a test pattern
 * and answers; Settings then puts the buffer on screen.
 */
object DisplayTest {
    const val WIDTH = 512
    const val HEIGHT = 512
    const val TIMEOUT_MS = 120_000
    // Short on purpose: the app's side of the path (/data/user/0/<package>/files/usr/tmp/
    // omarchy-runtime/...) already uses most of a Unix socket path's 107 characters.
    const val SOCKET_NAME = "display-test.sock"

    // AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | GPU_COLOR_OUTPUT | COMPOSER_OVERLAY: what a
    // buffer the desktop draws and Android shows needs, and no CPU access (which can force a
    // simpler layout than real display buffers get).
    const val USAGE = (1L shl 8) or (1L shl 9) or (1L shl 11)

    class Result(val report: String, val buffer: HardwareBuffer?)

    private val loaded by lazy { runCatching { System.loadLibrary("omnihome_display_test") }.isSuccess }

    /** The desktop's runtime directory (its /run/user/1000), or null before the first start. */
    fun runtimeDir(filesDir: File): File? = File(filesDir, "usr/tmp/omarchy-runtime").takeIf { it.isDirectory }

    /** Blocks for up to [TIMEOUT_MS]: call off the main thread. */
    fun run(runtimeDir: File): Result {
        if (!loaded) return Result("The test library is missing from this build.\n", null)
        val out = arrayOfNulls<Any>(1)
        val report = serve(File(runtimeDir, SOCKET_NAME).path, WIDTH, HEIGHT, USAGE, TIMEOUT_MS, out)
        return Result(report, out[0] as? HardwareBuffer)
    }

    @JvmStatic
    private external fun serve(
        socketPath: String,
        width: Int,
        height: Int,
        usage: Long,
        timeoutMs: Int,
        out: Array<Any?>,
    ): String
}
