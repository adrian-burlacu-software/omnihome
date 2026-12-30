package com.phoshdroid.app.launch

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import java.io.File

/**
 * The device side of the GPU decision: reads Android's GL renderer string, the SoC id and the
 * device nodes, and hands them to the pure [GpuProfiles.select].
 *
 * The renderer comes from a throwaway 1x1 pbuffer context on Android's own GLES driver; the
 * answer is cached per OS build, so it costs a few milliseconds once.
 */
object GpuDetector {
    private const val PREFS = "gpu_detector"
    private const val KEY_FINGERPRINT = "fingerprint"
    private const val KEY_RENDERER = "renderer"

    @Volatile private var last: GpuSelection? = null

    /** The last selection made in this process, for the Settings summary. */
    fun lastSelection(): GpuSelection? = last

    fun probe(
        context: Context,
        rootfs: File?,
    ): GpuProbe =
        GpuProbe(
            renderer = renderer(context),
            socManufacturer = Build.SOC_MANUFACTURER,
            socModel = Build.SOC_MODEL,
            usableNodes =
                listOf(GpuModeRule.KGSL_DEVICE, GpuModeRule.MALI_DEVICE)
                    .filter { GpuModeRule.isNodeUsable(File(it)) }
                    .toSet() +
                    // Samsung's sgpu render node is not always renderD128: any usable one counts.
                    listOfNotNull(
                        GpuModeRule.DRI_RENDER_DEVICE.takeIf {
                            File("/dev/dri").listFiles { f -> f.name.startsWith("renderD") }
                                ?.any { GpuModeRule.isNodeUsable(it) } == true
                        },
                    ),
            installed = installedModes(rootfs),
        )

    /** The hardware modes whose Vulkan ICD manifest exists in [rootfs]. KGSL is assumed when the root is unknown. */
    fun installedModes(rootfs: File?): Set<GpuMode> {
        if (rootfs == null) return setOf(GpuMode.KGSL)
        return GpuMode.entries
            .filter { mode -> mode.icd?.let { File(rootfs, it.removePrefix("/")).isFile } == true }
            .toSet()
    }

    /**
     * Omnihome: why this app process gave up on the GPU, or null. Set when a session on the GPU
     * drew nothing on the direct display (the launcher then starts it again in software); it stays
     * until the process ends, so this run does not try the GPU again.
     */
    @Volatile var softwareFallbackReason: String? = null

    /** One decision for the session: the stored preference over the detected best path. */
    fun forSession(
        context: Context,
        preference: String?,
        rootfs: File?,
    ): Pair<GpuMode, GpuSelection> {
        val selection = GpuProfiles.select(probe(context, rootfs))
        last = selection
        if (softwareFallbackReason != null) return GpuMode.SOFTWARE to selection
        return GpuModeRule.resolve(preference, selection.mode) to selection
    }

    fun renderer(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_FINGERPRINT, null) == Build.FINGERPRINT) {
            prefs.getString(KEY_RENDERER, null)?.let { return it }
        }
        val renderer = runCatching { queryRenderer() }.getOrNull()
        if (renderer != null) {
            prefs.edit().putString(KEY_FINGERPRINT, Build.FINGERPRINT).putString(KEY_RENDERER, renderer).apply()
        }
        return renderer
    }

    private fun queryRenderer(): String? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        // No eglTerminate: Termux:X11 shares this process and the default display, and terminating
        // it would destroy the X server's own EGL state. Only this probe's objects are released.
        run {
            val attribs =
                intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_NONE,
                )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) return null
            val config = configs[0]
            val context =
                EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            val surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            try {
                if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
                return GLES20.glGetString(GLES20.GL_RENDERER)
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
        }
    }
}
