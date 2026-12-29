package com.phoshdroid.app.direct

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.phoshdroid.app.settings.PhoshdroidPreferences

/**
 * Omnihome: Settings > Show display path. A small badge on whichever desktop screen is in front
 * says which path draws it: DIRECT with its frame rate, or X11, with the reason when Direct was
 * asked for and fell back. Added from outside (activity callbacks), so Termux:X11 needs no patch.
 */
class DisplayPathBadge : Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private var badge: TextView? = null
    private var shown: Activity? = null

    private val tick =
        object : Runnable {
            override fun run() {
                val view = badge ?: return
                view.text = text(shown)
                handler.postDelayed(this, 1000)
            }
        }

    override fun onActivityResumed(activity: Activity) {
        if (!isDesktop(activity) || !PhoshdroidPreferences(activity).displayPathBadge) return
        val root = activity.window.decorView as? ViewGroup ?: return
        val view =
            TextView(activity).apply {
                setTextColor(Color.WHITE)
                setBackgroundColor(0xB0000000.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                val pad = (4 * activity.resources.displayMetrics.density).toInt()
                setPadding(pad * 2, pad, pad * 2, pad)
                elevation = 1000f
            }
        val top = (48 * activity.resources.displayMetrics.density).toInt()
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = top })
        badge = view
        shown = activity
        handler.removeCallbacks(tick)
        tick.run()
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity !== shown) return
        handler.removeCallbacks(tick)
        (badge?.parent as? ViewGroup)?.removeView(badge)
        badge = null
        shown = null
    }

    private fun isDesktop(activity: Activity) =
        activity is DirectDesktopActivity || activity.javaClass.name == "com.termux.x11.MainActivity"

    private fun text(activity: Activity?): String =
        if (activity is DirectDesktopActivity) {
            DirectDisplay.fps().let { if (it > 0) "DIRECT  %.0f fps".format(it) else "DIRECT  idle" }
        } else {
            val reason = DirectDisplayMode.fallbackReason
            if (reason != null) "X11  (direct fell back: $reason)" else "X11"
        }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

    override fun onActivityStarted(activity: Activity) {}

    override fun onActivityStopped(activity: Activity) {}

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    override fun onActivityDestroyed(activity: Activity) {}
}
