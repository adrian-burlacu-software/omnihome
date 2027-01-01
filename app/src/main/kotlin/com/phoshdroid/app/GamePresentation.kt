package com.phoshdroid.app

import android.app.GameManager
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import com.phoshdroid.window.GameLink
import com.phoshdroid.window.IGameHost
import com.phoshdroid.window.IGameScreen
import java.io.Closeable
import java.util.concurrent.FutureTask

/** Only the current game can be presented. There is no IPC path to create a
 * guest, authorize prompts, open files, or select a different application. */
internal interface GameDisplay {
    fun attachGame(target: Surface, width: Int, height: Int, gameMode: Int): Boolean
    fun detachGame()
    fun focusGame(focused: Boolean)
    fun gameKey(event: KeyEvent)
    fun gameMotion(event: MotionEvent, touch: Boolean)
}

/** Decides when to launch, hold, or dismiss the Omdroid Games companion without
 * dropping Android Game Mode across brief in-game window replacements. */
internal class GamePlayerHandoff(
    val transitionGraceMs: Long = TRANSITION_GRACE_MS,
) {
    enum class Decision { NONE, PRESENT, HOLD, DISMISS }

    var pausedByUser = false
        private set
    var awaitingResult = false
        private set
    var transitionDeadlineMs: Long? = null
        private set

    fun restore(pausedByUser: Boolean) {
        this.pausedByUser = pausedByUser
    }

    fun resetForRetry() {
        pausedByUser = false
        transitionDeadlineMs = null
    }

    fun onManualPresent() {
        pausedByUser = false
        transitionDeadlineMs = null
    }

    fun onLaunchStarted() {
        awaitingResult = true
        transitionDeadlineMs = null
    }

    fun onLaunchFailed() {
        awaitingResult = false
        pausedByUser = true
        transitionDeadlineMs = null
    }

    /** [wasPresenting] is true only when Home had not already dismissed the companion. */
    fun onPlayerResult(requestedControls: Boolean, wasPresenting: Boolean) {
        awaitingResult = false
        transitionDeadlineMs = null
        if (requestedControls || wasPresenting) pausedByUser = true
    }

    fun onHostDismissed() {
        transitionDeadlineMs = null
    }

    fun decide(
        available: Boolean,
        closing: Boolean,
        previewing: Boolean,
        phase: SteamWindow.Phase?,
        presenting: Boolean,
        autoEnabled: Boolean,
        hasFocus: Boolean,
        menuOpen: Boolean,
        nowMs: Long,
    ): Decision {
        if (!available || closing || previewing) {
            transitionDeadlineMs = null
            return if (presenting) Decision.DISMISS else Decision.NONE
        }
        if (phase == SteamWindow.Phase.RUNNING) {
            transitionDeadlineMs = null
            if (presenting) return Decision.NONE
            return if (autoEnabled && !pausedByUser && !awaitingResult && hasFocus && !menuOpen) {
                Decision.PRESENT
            } else {
                Decision.NONE
            }
        }
        if (phase == SteamWindow.Phase.TRANSITION && presenting) {
            val deadline = transitionDeadlineMs ?: (nowMs + transitionGraceMs).also { transitionDeadlineMs = it }
            return if (nowMs < deadline) Decision.HOLD else {
                transitionDeadlineMs = null
                Decision.DISMISS
            }
        }
        transitionDeadlineMs = null
        return if (presenting) Decision.DISMISS else Decision.NONE
    }

    companion object {
        const val TRANSITION_GRACE_MS = 15_000L
    }
}

internal class GamePresentation(
    private val playerUid: Int,
    display: GameDisplay,
    private val onGameMode: (Int) -> Unit = {},
) : IGameHost.Stub(), Closeable {
    private val main = Handler(Looper.getMainLooper())
    // All mutable state belongs to the UI thread, like the local SurfaceHolder.
    private var output: GameDisplay? = display
    private var peer: IGameScreen? = null
    private var attached = false
    private var focused = false
    private var loading = false
    var gameMode: Int? = null
        private set

    fun intent(): Intent = Intent().setComponent(GameLink.player).putExtras(Bundle().apply {
        putBinder(GameLink.SESSION, asBinder())
    })

    private fun checkPlayer() {
        if (Binder.getCallingUid() != playerUid) throw SecurityException("Unexpected player")
    }

    // Surface destruction is synchronous, just like a local holder. Calls in the
    // opposite direction are one-way so the two UI threads never wait on each other.
    private fun <T> onMain(action: () -> T): T {
        if (Looper.myLooper() == main.looper) return action()
        val request = FutureTask { action() }
        main.post(request)
        return request.get()
    }

    override fun attach(screen: IGameScreen, target: Surface, width: Int, height: Int, gameMode: Int): Boolean {
        checkPlayer()
        return onMain {
            val view = output
            if (view == null || !target.isValid || width <= 0 || height <= 0 ||
                (peer != null && peer?.asBinder() != screen.asBinder()) ||
                !view.attachGame(target, width, height, gameMode)) {
                target.release()
                return@onMain false
            }
            peer = screen
            this.gameMode = gameMode
            attached = true
            onGameMode(gameMode)
            view.focusGame(focused)
            if (loading) sendLoading(screen, true)
            true
        }
    }

    fun setLoading(loading: Boolean) {
        if (this.loading == loading) return
        this.loading = loading
        peer?.let { sendLoading(it, loading) }
    }

    private fun sendLoading(screen: IGameScreen, loading: Boolean) {
        try {
            screen.setLoading(loading)
        } catch (_: RemoteException) {
            // Older companion or already closed.
        }
    }

    override fun detach() {
        checkPlayer()
        onMain { disconnect() }
    }

    private fun disconnect() {
        if (attached) output?.detachGame()
        attached = false
        focused = false
    }

    override fun focus(focused: Boolean) {
        checkPlayer()
        main.post {
            this.focused = focused && attached
            if (attached) output?.focusGame(this.focused)
        }
    }

    override fun key(event: KeyEvent) {
        checkPlayer()
        main.post { if (focused) output?.gameKey(event) }
    }

    override fun motion(event: MotionEvent, touch: Boolean) {
        checkPlayer()
        main.post {
            try {
                if (focused) output?.gameMotion(event, touch)
            } finally {
                event.recycle()
            }
        }
    }

    override fun close() {
        disconnect()
        output = null
        try {
            peer?.dismiss()
        } catch (_: RemoteException) {
            // The companion exited first.
        }
        peer = null
    }

    companion object {
        const val ENABLED = "games.player"
        fun available(context: Context) = context.packageName in GameLink.HOME_PACKAGES &&
            GameLink.partner(context, GameLink.player) != null

        fun modeName(mode: Int?) = when (mode) {
            GameManager.GAME_MODE_PERFORMANCE -> "Performance"
            GameManager.GAME_MODE_BATTERY -> "Battery"
            GameManager.GAME_MODE_STANDARD -> "Standard"
            GameManager.GAME_MODE_UNSUPPORTED -> "Unavailable"
            null -> null
            else -> "Custom"
        }
    }
}
