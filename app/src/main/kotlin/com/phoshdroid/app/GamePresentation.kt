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
    fun attachGame(target: Surface, width: Int, height: Int): Boolean
    fun detachGame()
    fun focusGame(focused: Boolean)
    fun gameKey(event: KeyEvent)
    fun gameMotion(event: MotionEvent, touch: Boolean)
}

internal class GamePresentation(
    private val playerUid: Int,
    display: GameDisplay,
) : IGameHost.Stub(), Closeable {
    private val main = Handler(Looper.getMainLooper())
    // All mutable state belongs to the UI thread, like the local SurfaceHolder.
    private var output: GameDisplay? = display
    private var peer: IGameScreen? = null
    private var attached = false
    private var focused = false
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
                (peer != null && peer?.asBinder() != screen.asBinder()) || !view.attachGame(target, width, height)) {
                target.release()
                return@onMain false
            }
            peer = screen
            this.gameMode = gameMode
            attached = true
            view.focusGame(focused)
            true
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
        fun available(context: Context) = context.packageName == GameLink.HOME &&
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
