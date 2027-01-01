package com.phoshdroid.app

import java.util.UUID

/** A single local play request. A name is for the Android loading screen only. */
internal data class DirectGame(
    val appId: String,
    val name: String,
    val graphics: Graphics = Graphics(),
    val tag: String = UUID.randomUUID().toString().replace("-", ""),
) {
    enum class Resolution(val width: Int, val height: Int) {
        HD(1280, 720), PERFORMANCE(960, 540);

        companion object {
            fun saved(height: Int) = entries.firstOrNull { it.height == height } ?: HD
        }
    }

    data class Graphics(
        val cap: String = "auto",
        val hud: Boolean = false,
        val resolution: Resolution = Resolution.HD,
    ) {
        init { require(cap in caps) }
        // Automatic keeps the original 60 Hz private monitor. Do not force a
        // DXVK or VKD3D cap in that mode. The compatibility profile can set one.
        val fps get() = cap.toIntOrNull() ?: 60

        companion object {
            private val caps = listOf("auto", "30", "40", "45", "60")
            val choices = caps + "match"

            /** Only resolved, bounded limits may cross into Linux. The active
             * display can be a cover, the inner screen or an external monitor. */
            fun resolveCap(choice: String?, displayHz: Float): String = when (choice) {
                "match" -> when (displayHz) {
                    in 59f..61f -> "30"
                    in 89f..91f -> "45"
                    in 119f..121f -> "40"
                    else -> "auto"
                }
                else -> choice?.takeIf { it in caps } ?: "auto"
            }
        }
    }

    init {
        require(validAppId(appId) && tag.matches(Regex("[0-9a-f]{32}")))
    }

    val request get() = "play:$appId:$tag:${graphics.cap}:" + if (graphics.hud) "hud" else "off"

    companion object {
        private val number = Regex("[1-9][0-9]{0,9}")
        fun validAppId(id: String) = number.matches(id) && id.toLong() <= 4294967295L
    }
}

/** There is no game-exit signal until we have observed this game's mapped window. */
internal class DirectProgress(private val began: Long) {
    enum class Screen { STARTING, DESKTOP, GAME, TRANSITION, HOME, MISSING, BUSY, FAILED, TIMEOUT }

    var screen = Screen.STARTING
        private set
    private var started = false
    private var lastReply = began

    fun update(phase: String?, now: Long): Screen {
        if (phase != null) lastReply = now
        screen = when (phase) {
            "running" -> {
                started = true
                Screen.GAME
            }
            "transition" -> if (started) Screen.TRANSITION else Screen.DESKTOP
            "closed" -> if (started) Screen.HOME else Screen.DESKTOP
            "prompt" -> Screen.DESKTOP
            "missing" -> Screen.MISSING
            "busy" -> Screen.BUSY
            "unavailable", "failed", "detached" -> Screen.FAILED
            "timeout" -> Screen.TIMEOUT
            "waiting", null -> when {
                now - lastReply > 20_000L -> Screen.FAILED
                started -> screen
                // Once a prompt is exposed, keep the desktop accessible during sign-in.
                screen == Screen.DESKTOP -> screen
                now - began > 310_000L -> Screen.TIMEOUT
                else -> Screen.STARTING
            }
            else -> Screen.FAILED
        }
        return screen
    }
}
