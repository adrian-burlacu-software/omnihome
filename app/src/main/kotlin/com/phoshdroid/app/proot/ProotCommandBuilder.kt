package com.phoshdroid.app.proot

import com.phoshdroid.app.GameGraphics
import com.phoshdroid.app.GameRenderer
import com.phoshdroid.app.DirectGame
import com.phoshdroid.app.launch.GameRuntime
import com.phoshdroid.app.launch.GpuMode
import com.phoshdroid.app.launch.GpuModeRule
import com.phoshdroid.app.storage.AgentStorage
import com.phoshdroid.app.storage.AgentStorageLayout
import com.phoshdroid.app.storage.HeadlessStorageReport
import java.io.File

/**
 * Builds the proot command for the Omarchy guest.
 *
 * The guest session runs as uid/gid 1000 via proot's `-i` mapping instead of
 * fake root (`-0`) plus `su`: no PAM/password, and apps that treat
 * `geteuid() == 0` as unsupported get a normal user. The guest therefore needs
 * no root-side prep; the app prepares the runtime dir and fake /proc files
 * before launch.
 */
class ProotCommandBuilder(
    private val nativeLibDir: String,
    private val prefixDir: String,
    private val distroName: String,
    private val filesDir: String? = null,
    private val runtimeName: String = "omarchy-runtime",
    private val joining: Boolean = false,
    private val homeLauncher: Boolean = false,
    private val gameRuntime: GameRuntime = GameRuntime.PROOT,
) {
    private val prootPath = "$nativeLibDir/libproot.so"
    private val rootfsDir get() = "$prefixDir/var/lib/proot-distro/installed-rootfs/$distroName"
    private val fakeProc get() = "$rootfsDir/etc/phoshdroid/fake-proc"

    /** The guest's XDG_RUNTIME_DIR, bound below; the Wayland socket lives here. */
    val runtimeDir: String get() = "$prefixDir/tmp/$runtimeName"

    /** App-private agent storage outside the rootfs, bound only into headless agent sessions. */
    val agentStorage: AgentStorageLayout
        get() =
            filesDir?.let { AgentStorageLayout(File(it)) }
                ?: AgentStorageLayout.fromPrefixDir(File(prefixDir))

    fun buildLoginCommand(
        startupScript: String,
        bindSdcard: Boolean = false,
    ): List<String> =
        buildCommand(
            identityArgs = listOf("-i", "1000:1000"),
            workDir = "/home/omarchy",
            program = listOf("/bin/bash", startupScript),
            bindSdcard = bindSdcard,
        )

    internal fun buildWindowCommand(id: String, bindSdcard: Boolean = false): List<String> {
        require(WINDOW_ID.matches(id)) { "Invalid Linux app ID" }
        return buildCommand(
            identityArgs = listOf("-i", "1000:1000"),
            workDir = "/home/omarchy",
            program = listOf(
                "/usr/bin/dbus-run-session", "--", "/usr/bin/bash",
                "/etc/phoshdroid/complete/home-window.sh", id,
            ),
            bindSdcard = bindSdcard,
            // A private Wayland task has neither Desktop's portal backend nor a FUSE mount.
            // Avoid starting that service tree on every GTK launch. Keep dconf and AT-SPI.
            extraBinds = listOf("-b", "/dev/null:/usr/share/dbus-1/services/org.freedesktop.portal.Desktop.service"),
        )
    }

    /** Fixed argv and a task-private X socket directory. No Steam URL or Exec field crosses Android. */
    internal fun buildGameCommand(
        appId: String, graphics: DirectGame.Graphics, share: Boolean,
        mode: GameGraphics.Compatibility = GameGraphics.Compatibility.AUTO,
    ): List<String> {
        require(DirectGame.validAppId(appId))
        val args = listOf(appId, graphics.cap, if (graphics.hud) "hud" else "off")
        return privateDisplay(if (mode == GameGraphics.Compatibility.AUTO) args else args + mode.wire, share)
    }

    internal fun buildPowderCommand(renderer: GameRenderer, share: Boolean) =
        privateDisplay(listOf("powder", renderer.argument, "off"), share)

    private fun privateDisplay(arguments: List<String>, share: Boolean): List<String> {
        val program = listOf(
            "/usr/bin/dbus-run-session", "--", "/usr/bin/python3",
            "/etc/phoshdroid/complete/steam_contained.py",
        ) + arguments
        if (gameRuntime == GameRuntime.NATIVE) {
            return GameRuntime.nativeGameCommand(nativeLibDir, prefixDir, runtimeName, share, program)
        }
        return buildCommand(
            identityArgs = listOf("-i", "1000:1000"),
            workDir = "/home/omarchy",
            program = program,
            bindSdcard = share,
            tmp = "$runtimeDir/tmp",
            extraBinds = listOf("-b", "/dev/null:/usr/share/dbus-1/services/org.freedesktop.portal.Desktop.service"),
        )
    }

    internal fun buildGameEnvironment(
        share: Boolean, gpu: GpuMode, source: String, graphics: DirectGame.Graphics = DirectGame.Graphics(),
    ) = buildEnvironment(
        graphics.resolution.width, graphics.resolution.height, 1, graphics.fps * 1000, share, gpu, source,
        textFocusEnabled = false,
    ).toMutableMap().apply {
        remove("OMDROID_HOME")
        put("WAYLAND_DISPLAY", WINDOW_SOCKET)
        put("OMDROID_GAME_WINDOW", "1")
        put("PULSE_SERVER", "tcp:127.0.0.1:4715")
        put("LD_LIBRARY_PATH", "/etc/phoshdroid/lib:" + getValue("LD_LIBRARY_PATH"))
        if (gameRuntime == GameRuntime.NATIVE) {
            GameRuntime.stripProotEnvironment(this, nativeLibDir)
        }
    }

    /** Last storage report produced by [prepareHeadlessStorage] or [buildHeadlessCommand]. */
    @Volatile
    var lastHeadlessStorageReport: HeadlessStorageReport? = null
        private set

    /**
     * Ensures app-private agent storage directories exist, migrates legacy chats/prefs and legacy
     * in-rootfs models once (atomic same-filesystem rename), and locks `filesDir/models/agent`
     * read-only (`0555`/`0444`).
     */
    fun prepareHeadlessStorage(log: (String) -> Unit = {}): HeadlessStorageReport =
        AgentStorage.prepareForHeadlessSession(agentStorage, File(rootfsDir), log).also {
            lastHeadlessStorageReport = it
        }

    /**
     * Headless session command (e.g. TensorFold local inference): reuses the same
     * proot sandbox and uid 1000 identity as [buildLoginCommand], without starting cage,
     * Hyprland or Quickshell, and binds the app-private agent storage outside the rootfs:
     * - `filesDir/models/agent` -> `/home/omarchy/models` (locked read-only via POSIX DAC)
     * - `filesDir/agent-state`  -> `/home/omarchy/.local/share/tensorfold` (chats and UI prefs)
     *
     * Desktop sessions ([buildLoginCommand]) and the fake-root broker ([buildRootBrokerCommand])
     * do not receive these binds.
     */
    fun buildHeadlessCommand(
        startupScript: String = HEADLESS_AI_SCRIPT,
        bindSdcard: Boolean = false,
        prepareStorage: Boolean = true,
    ): List<String> {
        val storage = agentStorage
        if (prepareStorage && storage.filesDir.isDirectory) {
            prepareHeadlessStorage()
        }
        return buildCommand(
            identityArgs = listOf("-i", "1000:1000"),
            workDir = "/home/omarchy",
            program = listOf("/bin/bash", startupScript),
            bindSdcard = bindSdcard,
            extraBinds = storage.headlessBindArgs(),
        )
    }

    /**
     * The fake-root broker, started next to the session by [ProotService].
     *
     * Everything matches [buildLoginCommand] — same rootfs, same binds, same
     * `--kill-on-exit` — except the identity (`-0`, fake root, instead of the
     * session's `-i 1000:1000`), the working directory (`/root`, which the
     * session's uid 1000 cannot enter) and the program. The shared
     * `$prefix/tmp:/tmp` bind is what lets the guest's `sudo` client reach the
     * broker's socket at `/tmp/omdroid-root/sock` from the other proot.
     */
    fun buildRootBrokerCommand(bindSdcard: Boolean = false): List<String> =
        buildCommand(
            identityArgs = listOf("-0"),
            workDir = "/root",
            program = listOf("/usr/bin/python3", BROKER_SCRIPT),
            bindSdcard = bindSdcard,
        )

    private fun buildCommand(
        identityArgs: List<String>,
        workDir: String,
        program: List<String>,
        bindSdcard: Boolean,
        extraBinds: List<String> = emptyList(),
        tmp: String = "$prefixDir/tmp",
    ): List<String> {
        val cmd =
            mutableListOf(
                prootPath,
                "--kill-on-exit",
                "--link2symlink",
            )
        cmd.addAll(identityArgs)
        cmd.add("-w")
        cmd.add(workDir)
        cmd.add("-r")
        cmd.add(rootfsDir)
        cmd.addAll(
            listOf(
                "-b",
                "/dev",
                "-b",
                "/proc",
                "-b",
                "/sys",
                "-b",
                "$tmp:/tmp",
                "-b",
                "$tmp:/dev/shm",
                // XDG_RUNTIME_DIR: the guest's compositor and its clients must
                // see the same socket.
                "-b",
                "$runtimeDir:/run/user/1000",
                // Android denies /proc/bus/pci/devices to apps. Chromium and
                // some EGL/Vulkan probes treat the denial as fatal before they
                // reach GPU init; an empty file is a valid, accurate answer.
                "-b",
                "/dev/null:/proc/bus/pci/devices",
                // Android SELinux blocks /proc/stat, /proc/meminfo, /proc/loadavg,
                // /proc/uptime and /proc/cpuinfo for apps. Shadow them with the
                // static plausible values from the rootfs overlay so status
                // readers and system monitors do not bail out.
                "-b",
                "$fakeProc/stat:/proc/stat",
                "-b",
                "$fakeProc/meminfo:/proc/meminfo",
                "-b",
                "$fakeProc/loadavg:/proc/loadavg",
                "-b",
                "$fakeProc/uptime:/proc/uptime",
                "-b",
                "$fakeProc/cpuinfo:/proc/cpuinfo",
            ),
        )

        if (bindSdcard) {
            cmd.add("-b")
            cmd.add("/sdcard:/home/omarchy/Phone")
            cmd.add("-b")
            cmd.add("/sdcard:/sdcard")
        }

        if (extraBinds.isNotEmpty()) {
            cmd.addAll(extraBinds)
        }

        cmd.addAll(program)

        return cmd
    }

    fun buildEnvironment(
        width: Int,
        height: Int,
        scale: Int,
        refreshMhz: Int,
        bindSdcard: Boolean = false,
        gpu: GpuMode = GpuMode.KGSL,
        gpuSource: String = GpuModeRule.SOURCE_SETTING,
        lowMemory: Boolean = false,
        textFocusEnabled: Boolean = true,
    ): Map<String, String> {
        val hyprlandStage = "/opt/omarchy-android/hyprland"
        val mesa = "/opt/omarchy-android/mesa"
        val env =
            mutableMapOf(
                "HOME" to "/home/omarchy",
                "USER" to "omarchy",
                "LOGNAME" to "omarchy",
                "XDG_RUNTIME_DIR" to "/run/user/1000",
                "WAYLAND_DISPLAY" to "wayland-omarchy",
                "XDG_SESSION_TYPE" to "wayland",
                "XDG_CURRENT_DESKTOP" to "Hyprland",
                "XDG_SESSION_DESKTOP" to "Hyprland",
                "LANG" to "C.UTF-8",
                "LC_ALL" to "C.UTF-8",
                "TERM" to "xterm-256color",
                "OMARCHY_PATH" to "/usr/share/omarchy",
                "OMARCHY_PROOT" to "1",
                "OMARCHY_SCALE" to scale.toString(),
                "OMARCHY_REFRESH_MHZ" to refreshMhz.toString(),
                "PATH" to "$hyprlandStage/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "XDG_DATA_DIRS" to "$hyprlandStage/share:/usr/local/share:/usr/share",
                // The /opt copies are the Android-patched builds (KGSL + the
                // Android DMA-BUF allocator); the /usr copies are stock Arch
                // builds without them, so they must never win.
                // The host binary itself (libproot.so) needs its own bionic
                // dependencies from nativeLibraryDir; the /opt entries are for
                // the guest's compositor and are ignored by host binaries.
                "LD_LIBRARY_PATH" to "$nativeLibDir:$mesa/root/usr/lib:/opt/omarchy-android/aquamarine/lib",
                "LIBGL_DRIVERS_PATH" to "$mesa/root/usr/lib/dri",
                "GBM_BACKENDS_PATH" to "$mesa/root/usr/lib/gbm",
                "AQ_NO_KMS_REQUIREMENT" to "1",
                "AQ_NO_MODIFIERS" to "1",
                "AQ_WAYLAND_REFRESH_MHZ" to refreshMhz.toString(),
                "HYPRLAND_SHM_DAMAGE" to "1",
                "HYPRLAND_EGL_NO_MODIFIERS" to "1",
                "HYPRLAND_EGL_SURFACELESS" to "1",
                "HYPRLAND_NO_SD_NOTIFY" to "1",
                "HYPRLAND_NO_SD_VARS" to "1",
                "HYPRLAND_NO_RT" to "1",
                "QT_QPA_PLATFORM" to "wayland",
                "GDK_BACKEND" to "wayland",
                "SDL_VIDEODRIVER" to "wayland",
                "XWAYLAND_NO_GLAMOR" to "1",
                // Accessibility is the OS-wide text-focus source: the AT-SPI bus carries
                // focus events from GTK3/GTK4, Qt and Chromium whatever their display
                // backend, so the switches that used to disable the bridge are gone
                // (docs/omarchy/ime-text-focus-host.md).
                "QT_LINUX_ACCESSIBILITY_ALWAYS_ON" to "1",
                "ACCESSIBILITY_ENABLED" to "1",
                // proot needs a writable temp dir; the guest sees the prefix tmp.
                "PROOT_TMP_DIR" to "$prefixDir/tmp",
                // Keep link backing files out of application directories so
                // recursive removal cannot delete PRoot's intermediate names.
                "PROOT_L2S_DIR" to ProotLinkStorage.directory(File(rootfsDir)).path,
                "TMPDIR" to "/tmp",
                // proot's ELF loader — must be executable (in nativeLibDir)
                "PROOT_LOADER" to "$nativeLibDir/libproot-loader.so",
            )
        if (homeLauncher) env["OMDROID_HOME"] = "1"
        if (joining) env["OMDROID_ATTACH"] = "1"
        env.putAll(gpuEnvironment(gpu, mesa))
        env["OMDROID_GPU"] = gpu.value
        env["OMDROID_GPU_SOURCE"] = gpuSource
        // A hint only means something when both dimensions are known; the guest
        // falls back to the X root otherwise (contract section 1). In Lua 0 is
        // truthy, so exporting a zero here would force a 0x0 mode.
        if (width > 0 && height > 0) {
            env["OMARCHY_OUTPUT_WIDTH"] = width.toString()
            env["OMARCHY_OUTPUT_HEIGHT"] = height.toString()
        }
        if (bindSdcard) {
            env["OMARCHY_SHARE"] = "storage"
        }
        if (lowMemory) {
            env["OMDROID_LOW_MEM"] = "1"
        }
        if (!textFocusEnabled) {
            env.remove("QT_LINUX_ACCESSIBILITY_ALWAYS_ON")
            env.remove("ACCESSIBILITY_ENABLED")
            env["OMDROID_TEXT_FOCUS"] = "0"
        }
        return env
    }

    /**
     * Environment for a headless guest session (no Wayland/Hyprland/X11 display stack).
     *
     * Carries the proot loader, guest identity, Vulkan/Mesa library paths and GPU mode
     * selection so `/etc/phoshdroid/ai/omdroid-ai.sh` and `vulkan_tf` can initialize Adreno
     * KGSL without dragging in compositor or toolkit variables.
     */
    fun buildHeadlessEnvironment(
        bindSdcard: Boolean = false,
        gpu: GpuMode = GpuMode.KGSL,
        gpuSource: String = GpuModeRule.SOURCE_SETTING,
    ): Map<String, String> = buildClientEnvironment(bindSdcard, gpu, gpuSource).apply {
        val endpoints = com.phoshdroid.app.ai.TensorFoldEndpoints
        put("OMDROID_PROXY_PORT", endpoints.proxyPort.toString())
        put("OMDROID_ENGINE_PORT", endpoints.enginePort.toString())
    }

    /** The Android compositor consumes shared memory buffers, with one private socket per app. */
    internal fun buildWindowEnvironment(bindSdcard: Boolean = false): Map<String, String> =
        buildClientEnvironment(bindSdcard, GpuMode.SOFTWARE, GpuModeRule.SOURCE_SETTING).apply {
            put("WAYLAND_DISPLAY", WINDOW_SOCKET)
            put("XDG_SESSION_TYPE", "wayland")
        }

    private fun buildClientEnvironment(
        bindSdcard: Boolean,
        gpu: GpuMode,
        gpuSource: String,
    ): MutableMap<String, String> {
        val mesa = "/opt/omarchy-android/mesa"
        val env =
            mutableMapOf(
                "HOME" to "/home/omarchy",
                "USER" to "omarchy",
                "LOGNAME" to "omarchy",
                "XDG_RUNTIME_DIR" to "/run/user/1000",
                "LANG" to "C.UTF-8",
                "LC_ALL" to "C.UTF-8",
                "TERM" to "xterm-256color",
                "OMARCHY_PATH" to "/usr/share/omarchy",
                "OMARCHY_PROOT" to "1",
                "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "LD_LIBRARY_PATH" to "$nativeLibDir:$mesa/root/usr/lib",
                "LIBGL_DRIVERS_PATH" to "$mesa/root/usr/lib/dri",
                "PROOT_TMP_DIR" to "$prefixDir/tmp",
                "TMPDIR" to "/tmp",
                "PROOT_LOADER" to "$nativeLibDir/libproot-loader.so",
            )
        env["PROOT_L2S_DIR"] = ProotLinkStorage.directory(File(rootfsDir)).path
        if (joining) env["OMDROID_ATTACH"] = "1"
        env.putAll(gpuEnvironment(gpu, mesa) - "HYPRLAND_ANDROID_DMABUF")
        env["OMDROID_GPU"] = gpu.value
        env["OMDROID_GPU_SOURCE"] = gpuSource
        if (bindSdcard) {
            env["OMARCHY_SHARE"] = "storage"
        }
        return env
    }

    /**
     * The variables that differ between the two GPU modes (contract section 9). Everything else in
     * [buildEnvironment] is the same in both: the nested Wayland path (`AQ_*`, `HYPRLAND_SHM_DAMAGE`,
     * the surfaceless EGL switches) does not depend on the GPU vendor.
     *
     * The KGSL entries are exactly the ones the environment carried before the software mode existed.
     * The software mode drops the three that only mean something to an Adreno driver
     * (`VK_ICD_FILENAMES`, `FD_KGSL_ENABLE_DMABUF`, `HYPRLAND_ANDROID_DMABUF`) and adds the three that
     * select the patched Mesa's llvmpipe. `start.sh` repeats both blocks for a manual launch; a unit
     * test keeps the two in step.
     */
    private fun gpuEnvironment(
        gpu: GpuMode,
        mesa: String,
    ): Map<String, String> =
        when (gpu) {
            GpuMode.KGSL ->
                mapOf(
                    "OMARCHY_GPU_MODE" to "kgsl",
                    "MESA_LOADER_DRIVER_OVERRIDE" to "kgsl",
                    "VK_ICD_FILENAMES" to "$mesa/freedreno_icd.json",
                    "FD_KGSL_ENABLE_DMABUF" to "1",
                    "HYPRLAND_ANDROID_DMABUF" to "1",
                )
            GpuMode.SOFTWARE ->
                mapOf(
                    "OMARCHY_GPU_MODE" to "software",
                    "MESA_LOADER_DRIVER_OVERRIDE" to "swrast",
                    "LIBGL_ALWAYS_SOFTWARE" to "1",
                    "GALLIUM_DRIVER" to "llvmpipe",
                )
        }

    companion object {
        internal const val WINDOW_SOCKET = "wayland-0"
        internal val WINDOW_ID = Regex("""[A-Za-z0-9_+.-]{1,180}\.desktop""")

        /** The broker the rootfs overlay installs; ProotService runs it as the root proot's program. */
        const val BROKER_SCRIPT = "/etc/phoshdroid/omdroid-rootd.py"

        /** The headless TensorFold inference entry point inside the guest overlay. */
        const val HEADLESS_AI_SCRIPT = "/etc/phoshdroid/ai/omdroid-ai.sh"
    }
}
