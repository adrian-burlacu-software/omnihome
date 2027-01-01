package com.phoshdroid.app

import java.io.File
import org.json.JSONObject

/** The renderer is an enumerated choice, never a command or an argument from the registry. */
internal enum class GameRenderer(val title: String, val id: String, val argument: String) {
    AUTO("Auto", "steam-1148350-auto", "auto"),
    SOFTWARE("Software", "steam-1148350-software", "software"),
    GLES("OpenGL ES 2", "steam-1148350-gles2", "opengles2");

    companion object {
        const val PREFERENCE = "games.1148350.renderer"
        fun saved(id: String?) = entries.firstOrNull { it.id == id } ?: AUTO
    }
}

internal object HomeGames {
    // Retired pseudo-app. Preserve old backups but never allow the stale key to be dragged.
    const val RETIRED_STREAM = "steam-link"

    val powder = HomeItem("app/${GameRenderer.AUTO.id}", "The Powder Toy", "Steam build", game = true)
    const val STEAM_CLIENT_ID = "steam-arm64"
    val client = HomeItem("app/$STEAM_CLIENT_ID", "Steam Client", "Omarchy", game = true)
    val library = HomeItem("steam-shelf", "Steam Library", "Android", game = true)
    val store = HomeItem("steam-store", "Steam Store", "Android", game = true)

    // Installed Android apps remain ordinary launcher entries. Streaming is not a local game.
    fun androidGame(packageName: String, game: Boolean) = game && packageName != "com.valvesoftware.steamlink"

    fun otherGame(item: HomeItem) = item.game && item.steamId == null && item.route in
        setOf(HomeRoute.ANDROID, HomeRoute.WINDOW, HomeRoute.POWDER, HomeRoute.CONFIRM_DESKTOP)

    // Only fixed strings reach the Android interface. Guest-provided diagnostics remain in Linux.
    fun status(files: File): String? = runCatching {
        val report = JSONObject(HomeLibrary.gameReport(files) ?: return null)
        if (report.optString("appid") != "1148350") return null
        val renderer = when (report.optString("profile")) {
            "software" -> "Software"
            "opengles2" -> "OpenGL ES 2"
            else -> null
        }
        when (report.optString("phase")) {
            "setup" -> "Preparing game"
            "starting" -> "Starting in Desktop"
            "running" -> if (renderer == null) "Running" else "Running · $renderer"
            "failed" -> "Launch failed · Tap to retry"
            "closed" -> "Play again"
            else -> null
        }
    }.getOrNull()
}
