package com.phoshdroid.app.settings

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import com.termux.x11.MainActivity

/**
 * Omnihome's "Keep screen on" (issue #8): Termux:X11 kept the screen on by default, so the phone
 * never slept while the desktop was in front. Now it is a setting, off by default, written to
 * three places: Omnihome's own preference (pushed to Termux:X11 at every desktop start), Termux:X11's
 * `screenIdleTimeout` ("never" when on, else "system"; the desktop activity reapplies it whenever
 * its window regains focus), and the running desktop window, so a change takes effect at once.
 */
object KeepScreenOn {
    fun set(context: Context, on: Boolean) {
        PhoshdroidPreferences(context).keepScreenOn = on
        Handler(Looper.getMainLooper()).post {
            try {
                MainActivity.getPrefs()?.screenIdleTimeout?.put(if (on) "never" else "system")
                val activity = MainActivity.getInstance()?.takeUnless { it.isFinishing || it.isDestroyed }
                activity?.window?.let {
                    if (on) it.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else it.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            } catch (error: Exception) {
                Log.w("KeepScreenOn", "keep screen on not applied to the desktop window", error)
            }
        }
    }
}
