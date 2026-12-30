package com.phoshdroid.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import java.io.File
import kotlin.random.Random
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
    const val LINK_PACKAGE = "com.valvesoftware.steamlink"
    const val LINK_URL = "https://play.google.com/store/apps/details?id=$LINK_PACKAGE"
    val powder = HomeItem("app/${GameRenderer.AUTO.id}", "The Powder Toy", "Steam build", game = true)
    const val STEAM_CLIENT_ID = "steam-arm64"
    val client = HomeItem("app/$STEAM_CLIENT_ID", "Steam Client", "Omarchy", game = true)
    val library = HomeItem("steam-shelf", "Steam Library", "Omarchy", game = true)
    val store = HomeItem("steam-store", "Steam Store", "Browse", game = true)
    val link = HomeItem("steam-link", "Steam Link", "Stream PC", game = true)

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

/** Decorative sand grains drawn in the active theme. Layout is stable across repaints. */
internal class SandArt(context: Context, private val theme: HomeTheme) : View(context) {
    private val paint = Paint()
    private val grains = listOf(theme.yellow, theme.orange, theme.purple, theme.foreground, theme.accent)

    override fun onDraw(canvas: Canvas) {
        val rng = Random(1148350)
        val unit = height / 46f
        for (x in 0..64) {
            val distance = kotlin.math.abs(x - 21)
            val level = (26 - distance * 0.72f + rng.nextInt(3)).toInt()
            for (y in 0..45) {
                if (y > level && (distance > rng.nextInt(1, 7) || !rng.nextBoolean())) continue
                paint.color = grains[(rng.nextInt(3) + y / 7) % grains.size]
                paint.alpha = if (y > level) 185 else rng.nextInt(130, 256)
                val left = width - (x + 1) * unit
                val bottom = height - y * unit
                canvas.drawRect(left, bottom - unit, left + unit, bottom, paint)
            }
        }
    }
}
