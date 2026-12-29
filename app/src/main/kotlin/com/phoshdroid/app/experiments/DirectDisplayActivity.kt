package com.phoshdroid.app.experiments

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Omnihome: Settings > Experiments > Direct display. A full-screen surface showing frames the
 * desktop draws straight into Android's buffers (see [DirectDisplay]), with live numbers on top.
 * Back closes it; the desktop's demo then waits for the next time.
 */
class DirectDisplayActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private val ticker =
        object : Runnable {
            override fun run() {
                if (running) status.text = DirectDisplay.status()
                handler.postDelayed(this, 500)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val surface = SurfaceView(this).apply { holder.addCallback(this@DirectDisplayActivity) }
        status =
            TextView(this).apply {
                typeface = Typeface.MONOSPACE
                textSize = 13f
                setTextColor(Color.WHITE)
                setBackgroundColor(0x99000000.toInt())
                val pad = (12 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            }
        val root = FrameLayout(this)
        root.addView(surface, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(
            status,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START),
        )
        root.fitsSystemWindows = false
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        stopDisplay()
        val dir = DirectDisplay.runtimeDir(filesDir)
        if (dir == null) {
            status.text = "Start the desktop once first."
            return
        }
        val error = DirectDisplay.start(holder.surface, width, height, dir)
        running = error == null
        status.text = error ?: DirectDisplay.status()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = stopDisplay()

    private fun stopDisplay() {
        if (running) DirectDisplay.stop()
        running = false
    }
}
