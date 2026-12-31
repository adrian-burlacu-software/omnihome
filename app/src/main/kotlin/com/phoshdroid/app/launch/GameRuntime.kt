package com.phoshdroid.app.launch

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.phoshdroid.app.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit

/** Opt-in games-only Linux execution backend for private Home game windows.
 * Desktop, Terminal, Agent, broker and ordinary Linux windows remain on PRoot. */
enum class GameRuntime(val wire: String, val label: String) {
    PROOT("proot", "PRoot (default)"),
    NATIVE("native", "Native · experimental");

    companion object {
        const val PREF_KEY = "games.runtime"
        const val LOADER = "libomdroid-native.so"
        const val APP_PACKAGE = "com.phoshdroid.app"
        const val HOME_PACKAGE = "com.phoshdroid.home"
        val SUPPORTED_PACKAGES = setOf(APP_PACKAGE, HOME_PACKAGE)
        const val DEFAULT_DISTRO = "omarchy"
        private val FILES_PATH = Regex("""/data/(?:data|user/[0-9]+)/com\.phoshdroid\.(?:app|home)/files""")
        private val WINDOW_RUNTIME = Regex("""home-[0-9a-f]{16}""")

        fun saved(raw: String?): GameRuntime = entries.firstOrNull { it.wire == raw } ?: PROOT

        // ARM translation can advertise arm64-v8a as a secondary ABI. SIGSYS
        // frames and the seccomp filter require native ARM64 execution.
        internal fun nativePlatform(abis: Array<String>): Boolean = abis.firstOrNull() == "arm64-v8a"

        internal fun resolve(
            packageName: String,
            requested: String?,
            distroName: String,
            executable: Boolean,
            arm64Primary: Boolean,
        ): GameRuntime =
            if (packageName in SUPPORTED_PACKAGES &&
                saved(requested) == NATIVE &&
                distroName == DEFAULT_DISTRO &&
                executable &&
                arm64Primary
            ) {
                NATIVE
            } else {
                PROOT
            }

        private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences("home", Context.MODE_PRIVATE)

        fun available(context: Context): Boolean =
            BuildConfig.HOME_ENABLED &&
                BuildConfig.APPLICATION_ID in SUPPORTED_PACKAGES &&
                context.packageName in SUPPORTED_PACKAGES &&
                nativePlatform(Build.SUPPORTED_64_BIT_ABIS) &&
                File(context.applicationInfo.nativeLibraryDir, LOADER).let { it.isFile && it.canExecute() }

        fun selected(context: Context): GameRuntime = saved(prefs(context).getString(PREF_KEY, null))

        fun effective(context: Context, distroName: String): GameRuntime =
            resolve(
                packageName = context.packageName,
                requested = prefs(context).getString(PREF_KEY, null),
                distroName = distroName,
                executable = available(context),
                arm64Primary = nativePlatform(Build.SUPPORTED_64_BIT_ABIS),
            )

        fun save(context: Context, runtime: GameRuntime) {
            prefs(context).edit { putString(PREF_KEY, runtime.wire) }
        }

        /** Worker thread only. Verifies loader supervision, seccomp filter, signal
         * fast-paths, identity translation and self-exec before enabling Native. */
        fun probe(context: Context) {
            check(nativePlatform(Build.SUPPORTED_64_BIT_ABIS)) {
                "Native game runtime requires ARM64 Android. This device uses ${Build.SUPPORTED_64_BIT_ABIS.firstOrNull() ?: "a 32-bit CPU"}."
            }
            check(available(context)) { "ARM64 native loader executable is missing." }
            val loader = File(context.applicationInfo.nativeLibraryDir, LOADER)
            val process = ProcessBuilder(loader.path, "--probe").redirectErrorStream(true).start()
            try {
                check(process.waitFor(6, TimeUnit.SECONDS)) { "Native loader check timed out." }
                val output = process.inputStream.bufferedReader().use { it.readText().trim() }
                check(process.exitValue() == 0 && output == "OMDROID_NATIVE_OK") {
                    "This device did not pass the native loader check (exit ${process.exitValue()})."
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }

        internal fun nativeGameCommand(
            nativeDir: String,
            prefix: String,
            runtime: String,
            share: Boolean,
            program: List<String>,
        ): List<String> {
            val prefixFile = File(prefix)
            require(prefixFile.name == "usr") { "Invalid prefix for native game runtime" }
            val files = requireNotNull(prefixFile.parentFile).path
            require(FILES_PATH.matches(files)) { "Invalid files directory for native game runtime" }
            require(WINDOW_RUNTIME.matches(runtime)) { "Invalid game runtime directory" }
            require(program.isNotEmpty() && program.first().startsWith("/")) { "Invalid guest game program" }
            return listOf(
                "$nativeDir/$LOADER",
                "--android",
                files,
                runtime,
                "game",
                if (share) "share" else "private",
            ) + program
        }

        internal fun stripProotEnvironment(
            env: MutableMap<String, String>,
            nativeDir: String,
        ): MutableMap<String, String> {
            // OMARCHY_PROOT stays set to select systemd-free guest scripts.
            env.keys.removeAll { it.startsWith("PROOT_") }
            env["LD_LIBRARY_PATH"]?.let { current ->
                env["LD_LIBRARY_PATH"] = current
                    .split(':')
                    .filter { it.isNotEmpty() && it != nativeDir }
                    .joinToString(":")
            }
            env["OMDROID_RUNTIME"] = NATIVE.wire
            return env
        }
    }
}
