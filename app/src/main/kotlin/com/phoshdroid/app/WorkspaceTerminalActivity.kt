package com.phoshdroid.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.proot.TerminalService
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase
import com.termux.view.TerminalView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class WorkspaceTerminalActivity : AppCompatActivity() {
    private lateinit var terminal: TerminalView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        val row = LinearLayout(this).apply { setBackgroundColor(0xff201f1e.toInt()) }
        fun key(label: String, action: () -> Unit) {
            row.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                typeface = Typeface.MONOSPACE
                textSize = 13f
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, (48 * resources.displayMetrics.density).toInt(), 1f))
        }
        key("Agent") { startActivity(Intent(this, TensorFoldActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        key("Esc") { TerminalService.session.value?.write("\u001b") }
        key("Tab") { TerminalService.session.value?.write("\t") }
        key("Ctrl C") { TerminalService.session.value?.write("\u0003") }
        key("↑") { TerminalService.session.value?.write("\u001b[A") }
        key("↓") { TerminalService.session.value?.write("\u001b[B") }
        key("Take") { TerminalService.session.value?.write("\u001d") }
        key("Desk") { WorkspaceRouting.open(this) }
        root.addView(row)
        terminal = TerminalView(this, null).apply {
            setTerminalViewClient(object : TermuxTerminalViewClientBase() {
                override fun onSingleTapUp(e: MotionEvent) {
                    requestFocus()
                    getSystemService(InputMethodManager::class.java)?.showSoftInput(this@apply, 0)
                }
                override fun isTerminalViewSelected() = true
            })
            setTextSize((13 * resources.displayMetrics.density).toInt())
            setTypeface(Typeface.MONOSPACE)
            isFocusableInTouchMode = true
        }
        val notice = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(48, 12, 48, 12)
            setOnClickListener { if (!TerminalService.running) launchShell() }
        }
        val frame = FrameLayout(this).apply { addView(terminal); addView(notice) }
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        lifecycleScope.launch {
            TerminalService.session.collect { session ->
                if (session != null) {
                    terminal.attachSession(session)
                    terminal.requestFocus()
                    terminal.onScreenUpdated()
                }
            }
        }
        lifecycleScope.launch {
            TerminalService.message.collect {
                notice.visibility = if (it.isEmpty()) View.GONE else View.VISIBLE
                notice.text = it
            }
        }
        launchShell()
    }

    private fun launchShell() {
        lifecycleScope.launch {
            try {
                TerminalService.open(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TerminalService.message.value = "Workspace unavailable. ${e.message}. Tap to retry."
            }
        }
    }

    override fun onResume() {
        super.onResume()
        TerminalService.view = WeakReference(terminal)
        terminal.onScreenUpdated()
    }

    override fun onDestroy() {
        if (TerminalService.view.get() === terminal) TerminalService.view.clear()
        super.onDestroy()
    }
}
