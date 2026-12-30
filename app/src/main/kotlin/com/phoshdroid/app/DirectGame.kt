package com.phoshdroid.app

import java.util.UUID

/** A single local play request. A name is for the Android loading screen only. */
internal data class DirectGame(
    val appId: String,
    val name: String,
    val graphics: Graphics = Graphics(),
    val tag: String = UUID.randomUUID().toString().replace("-", ""),
) {
    data class Graphics(val cap: String = "auto", val hud: Boolean = false) {
        init { require(cap in caps) }
        companion object {
            val caps = listOf("auto", "30", "60")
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
