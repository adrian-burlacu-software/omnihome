package com.phoshdroid.app

import android.app.Dialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.DirectProgress.Screen
import com.termux.x11.MainActivity
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs on the main thread. Keep X's surface live while the Android launch sheet
 * covers it. Only a resumed display for this exact ticket can return to Home. */
internal object DirectPlay {
    private class Session(val game: DirectGame) {
        val progress = DirectProgress(SystemClock.elapsedRealtime())
    }

    private var current: Session? = null
    private var resumed = WeakReference<MainActivity>(null)
    private var polling: Job? = null
    private var cover: Dialog? = null
    private var restoreBars = 0

    // Tapping the same tile after switching to another Android app should
    // resume the existing launch, not detach it and send Steam a second game.
    fun rejoin(files: File, game: DirectGame): Boolean {
        val session = current ?: return false
        if (session.game.appId != game.appId) return false
        return HomeLibrary.directReport(files, session.game) in setOf("waiting", "prompt", "running", "transition")
    }

    fun begin(files: File, game: DirectGame) {
        leave(files)
        current = Session(game)
        resumed.get()?.let(::resume)
    }

    fun leave(files: File) {
        val session = current ?: return
        current = null
        clearDisplay()
        HomeLibrary.detach(files, session.game)
    }

    private fun clearDisplay() {
        polling?.cancel()
        polling = null
        cover?.dismiss()
        cover = null
        if (restoreBars != 0) {
            resumed.get()?.window?.insetsController?.show(restoreBars)
            restoreBars = 0
        }
    }

    fun pause(activity: MainActivity) {
        if (resumed.get() !== activity) return
        clearDisplay()
        resumed.clear()
    }

    fun resume(activity: MainActivity) {
        clearDisplay()
        resumed = WeakReference(activity)
        val session = current ?: return
        polling = activity.lifecycleScope.launch {
            var shown: Screen? = null
            while (resumed.get() === activity && current === session && !activity.isFinishing) {
                val screen = session.progress.screen
                if (screen != shown) {
                    shown = screen
                    display(activity, session.game, screen)
                    if (screen == Screen.HOME) return@launch
                }
                if (screen !in listOf(Screen.STARTING, Screen.TRANSITION, Screen.DESKTOP, Screen.GAME)) break
                val phase = withContext(Dispatchers.IO) { HomeLibrary.directReport(activity.filesDir, session.game) }
                session.progress.update(phase, SystemClock.elapsedRealtime())
                if (session.progress.screen == screen) delay(if (screen == Screen.GAME) 1000 else 400)
            }
        }
    }

    private fun display(activity: MainActivity, game: DirectGame, screen: Screen) {
        val hadCover = cover?.window?.decorView?.hasWindowFocus() == true
        cover?.dismiss()
        cover = null
        val window = activity.window
        if (screen == Screen.GAME) {
            val insets = window.decorView.rootWindowInsets
            for (type in listOf(WindowInsets.Type.statusBars(), WindowInsets.Type.navigationBars())) {
                if (insets?.isVisible(type) == true) restoreBars = restoreBars or type
            }
            window.insetsController?.hide(WindowInsets.Type.systemBars())
            return
        }
        if (restoreBars != 0) {
            window.insetsController?.show(restoreBars)
            restoreBars = 0
        }
        when (screen) {
            Screen.DESKTOP -> return // A login, first-run dialog or other interactive window.
            Screen.HOME -> {
                current = null
                if (hadCover || activity.hasWindowFocus()) home(activity)
                return
            }
            else -> cover = sheet(activity, game, screen)
        }
    }

    private fun home(activity: MainActivity) {
        if (activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return
        // Never redirect Home to an external screen or change the default launcher.
        if (activity.display?.displayId == 0) {
            runCatching {
                activity.startActivity(Intent(activity, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }.onSuccess { return }
        }
        activity.moveTaskToBack(true)
    }

    private fun sheet(activity: MainActivity, game: DirectGame, screen: Screen): Dialog {
        val colors = HomeAppearance.read(activity.getSharedPreferences("home", Context.MODE_PRIVATE).all)
            .palette(activity.resources.configuration.isNightModeActive)
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val waiting = screen == Screen.STARTING || screen == Screen.TRANSITION
        val message = when (screen) {
            Screen.STARTING -> "Starting with Steam…"
            Screen.TRANSITION -> "Waiting for the game window…"
            Screen.MISSING -> "This game is no longer installed. Refresh the library in Home."
            Screen.BUSY -> "Another game is opening. Check its window in Desktop."
            Screen.TIMEOUT -> "Still waiting for a game window. Check Steam in Desktop."
            else -> "Couldn’t confirm the game launch. Check Steam in Desktop."
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            addView(TextView(activity).apply {
                text = game.name
                gravity = Gravity.CENTER
                setTextColor(colors.foreground)
                textSize = 22f
                typeface = resources.getFont(R.font.jetbrains_mono_bold)
            })
            if (waiting) addView(ProgressBar(activity).apply {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(colors.accent)
            }, LinearLayout.LayoutParams(pad * 2, pad * 2).apply { topMargin = pad })
            addView(TextView(activity).apply {
                text = message
                setTextColor(colors.accent)
                gravity = Gravity.CENTER
                textSize = 15f
                setPadding(0, pad, 0, pad)
            })
            fun action(label: String, click: () -> Unit) = Button(activity).apply {
                text = label
                isAllCaps = false
                setTextColor(colors.foreground)
                stateListAnimator = null
                backgroundTintList = null
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                background = activity.homeGlass(colors, HomeGlassTier.CONTROL)
                foreground = activity.homeRipple(colors.selection)
                setPadding(pad, 0, pad, 0)
                setOnClickListener { click() }
            }
            addView(action("Show Desktop") { leave(activity.filesDir) })
            addView(action("Back to Home") {
                leave(activity.filesDir)
                home(activity)
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = pad / 2 })
        }
        return Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen).apply {
            setContentView(ScrollView(activity).apply {
                isFillViewport = true
                setBackgroundColor(colors.background)
                addView(content)
            })
            setOnCancelListener { leave(activity.filesDir) }
            show()
        }
    }
}
