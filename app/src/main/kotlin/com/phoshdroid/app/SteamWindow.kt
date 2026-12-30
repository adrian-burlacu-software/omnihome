package com.phoshdroid.app

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Game documents have a separate namespace from user-controlled .desktop IDs.
 * The same installed game can have both a generated tile and a Steam shortcut. */
internal object SteamWindow {
    const val WIDTH = 1280
    const val HEIGHT = 720
    // The developer's standalone +steam build has its own installer, renderer and save folder.
    const val POWDER = "powder:1148350"
    private const val PREFIX = "steam:"
    private const val MARKER = "steam-contained"

    fun key(appId: String): String {
        require(DirectGame.validAppId(appId))
        return PREFIX + appId
    }

    fun appId(key: String): String? = when {
        key == POWDER -> "1148350"
        key.startsWith(PREFIX) -> key.removePrefix(PREFIX).takeIf(DirectGame::validAppId)
        else -> null
    }

    fun live(item: HomeItem, running: Set<String>) = when {
        item.route == HomeRoute.POWDER -> POWDER in running
        else -> item.steamId?.let { DirectGame.validAppId(it) && key(it) in running } == true
    }

    /** No arbitrary guest text, window titles, paths or diagnostic output in the launch panel. */
    enum class Phase(val wire: String, val message: String, val reveal: Boolean = false) {
        STARTING("starting", "Preparing the 720p display…"),
        WAITING("waiting", "Waiting for Steam to open the game…"),
        OPTION("option", "Using the existing Steam launch option…"),
        STANDARD("standard", "Starting the game with GE-Proton…"),
        COMPAT("compat", "Starting GE-Proton with the portable file reader…"),
        PROFILE("profile", "Starting The Witcher 3 in DirectX 12…"),
        PROMPT("prompt", "Steam needs your attention", true),
        RUNNING("running", "Playing", true),
        TRANSITION("transition", "Waiting for the next window…"),
        CLOSING("closing", "Waiting for Steam to finish…"),
    }

    fun read(directory: File): Phase? = runCatching {
        val dir = directory.toPath()
        val path = dir.resolve(MARKER)
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS) || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
            Files.size(path) !in 1..16L) return null
        val raw = Files.newInputStream(path, NOFOLLOW_LINKS).use { stream ->
            val bytes = ByteArray(17)
            val n = stream.read(bytes)
            if (n !in 1..16 || stream.read() != -1) return null
            String(bytes, 0, n, Charsets.US_ASCII)
        }
        Phase.entries.firstOrNull { it.wire == raw }
    }.getOrNull()

    fun requestClose(directory: File): Boolean = runCatching {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return false
        val marker = File(directory, "steam-close")
        marker.createNewFile() || Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS)
    }.getOrDefault(false)

    fun failure(code: Int): String? = when (code) {
        0 -> null
        76 -> "This game is no longer installed. Refresh your Steam Library."
        77 -> "Steam is already in use. Exit Steam in Desktop or finish the other game first."
        78 -> "The private game display could not start. Try opening the game in Desktop."
        79 -> "No game window appeared. Retry and choose Show Steam to check for a prompt."
        else -> "Steam or the game exited unexpectedly. Retry or change launch settings."
    }
}
