package com.phoshdroid.games

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import com.phoshdroid.window.GameLink
import com.phoshdroid.window.IGameHost
import com.phoshdroid.window.IGameScreen

/** The game package owns the foreground Android window. The same Home renderer
 * draws directly to its Surface. No screen capture or frame stream over Binder. */
class PlayerActivity : Activity(), SurfaceHolder.Callback {
    private var host: IGameHost? = null
    private var attached = false
    private var resumed = false
    private var focused = false
    private var loading = false
    private var lastGameState: Long = Long.MIN_VALUE
    private val death = IBinder.DeathRecipient { runOnUiThread { lostHost() } }
    private val screen = object : IGameScreen.Stub() {
        override fun dismiss() = runOnUiThread { finish() }
        override fun setLoading(loading: Boolean) = runOnUiThread {
            if (this@PlayerActivity.loading != loading) {
                this@PlayerActivity.loading = loading
                updateGameState()
            }
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val caller = callingActivity
        if (caller == null || caller !in GameLink.hosts || GameLink.partner(this, GameLink.library(caller.packageName)) == null) {
            finish()
            return
        }
        val binder = intent.extras?.getBinder(GameLink.SESSION)
        if (binder == null) return lostHost()
        try {
            binder.linkToDeath(death, 0)
        } catch (_: RemoteException) {
            return lostHost()
        }
        host = IGameHost.Stub.asInterface(binder)
        window.setDecorFitsSystemWindows(false)
        window.decorView.setBackgroundColor(Color.BLACK)
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                moveTaskToBack(true)
            }
        }
        setContentView(object : SurfaceView(this) {
            init {
                keepScreenOn = true
                defaultFocusHighlightEnabled = false
                contentDescription = getString(R.string.game_screen)
                holder.addCallback(this@PlayerActivity)
                setOnApplyWindowInsetsListener { view, insets ->
                    val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
                    val params = view.layoutParams as android.view.ViewGroup.MarginLayoutParams
                    if (params.leftMargin != cutout.left || params.topMargin != cutout.top ||
                        params.rightMargin != cutout.right || params.bottomMargin != cutout.bottom) {
                        params.setMargins(cutout.left, cutout.top, cutout.right, cutout.bottom)
                        view.layoutParams = params
                    }
                    insets
                }
            }

            override fun performClick(): Boolean {
                super.performClick()
                controls()
                return true
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (!focused) return false
                // Returning to Home releases any held touches and opens the existing controls.
                if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2) {
                    return performClick()
                }
                send { it.motion(event, true) }
                return true
            }

            override fun onGenericMotionEvent(event: MotionEvent): Boolean {
                if (!focused) return false
                send { it.motion(event, false) }
                return true
            }

            override fun onHoverEvent(event: MotionEvent): Boolean = onGenericMotionEvent(event)
        })
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (isFinishing || width < 1 || height < 1) return
        val mode = runCatching { getSystemService(GameManager::class.java)?.gameMode }.getOrNull()
        send {
            attached = it.attach(screen, holder.surface, width, height, mode ?: GameManager.GAME_MODE_UNSUPPORTED)
            if (!attached) lostHost() else {
                updateFocus()
                updateGameState()
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = detach()

    private fun detach() {
        if (!attached) return
        attached = false
        focused = false
        updateGameState()
        // Synchronous. The renderer stops using this Surface before destruction.
        send { it.detach() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateFocus()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateFocus()
        updateGameState()
    }

    override fun onPause() {
        resumed = false
        updateFocus()
        updateGameState()
        super.onPause()
    }

    private fun updateGameState() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val active = attached && resumed && !isFinishing
        val mode = if (active) GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE else GameState.MODE_NONE
        val isLoading = active && loading
        val key = (mode.toLong() shl 1) or (if (isLoading) 1L else 0L)
        if (lastGameState == key) return
        lastGameState = key
        runCatching {
            getSystemService(GameManager::class.java)?.setGameState(GameState(isLoading, mode))
        }
    }

    private fun updateFocus() {
        val active = attached && resumed && hasWindowFocus() && !isFinishing
        if (focused != active) {
            focused = active
            send { it.focus(active) }
        }
    }

    private fun controls() {
        setResult(RESULT_OK)
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!focused || event.isSystem && event.keyCode != KeyEvent.KEYCODE_MENU) return super.dispatchKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_MENU ||
            (event.keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed && event.isAltPressed)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) controls()
            return true
        }
        send { it.key(event) }
        return true
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (focused && event.isFromSource(InputDevice.SOURCE_CLASS_JOYSTICK)) {
            send { it.motion(event, false) }
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() { moveTaskToBack(true) }

    private inline fun send(action: (IGameHost) -> Unit) {
        val endpoint = host ?: return
        try {
            action(endpoint)
        } catch (_: RemoteException) {
            lostHost()
        } catch (_: SecurityException) {
            lostHost()
        }
    }

    private fun lostHost() {
        if (isFinishing || isDestroyed) return
        Toast.makeText(this, R.string.lost_host, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        detach()
        host?.asBinder()?.unlinkToDeath(death, 0)
        host = null
        super.onDestroy()
    }
}
