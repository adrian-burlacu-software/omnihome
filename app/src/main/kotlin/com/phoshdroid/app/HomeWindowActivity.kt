package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.proot.ProotCommandBuilder
import dev.omalauncher.wayland.XdgToplevel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The document URI identifies the Linux application, never a command line. */
class HomeWindowActivity : AppCompatActivity() {
    private lateinit var surface: HomeWaylandSurface
    private val session by lazy { ViewModelProvider(this)[HomeWaylandSession::class.java] }
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private var menu: AlertDialog? = null
    private val dark = Color.rgb(14, 18, 23)
    private val accent = Color.rgb(108, 230, 174)

    @Suppress("DEPRECATION")
    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.data?.lastPathSegment
        if (id == null || !ProotCommandBuilder.WINDOW_ID.matches(id)) {
            finishAndRemoveTask()
            return
        }
        val media = HomeMediaInput.forApp(id)
        val label = intent.getStringExtra(LABEL)?.take(80)?.trim().orEmpty().ifBlank { id.removeSuffix(".desktop") }
        title = label
        setTaskDescription(ActivityManager.TaskDescription(label, taskIcon(label), dark))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dark)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightNavigationBars = false
            isAppearanceLightStatusBars = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or
                    WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        fun text(label: String, size: Float) = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = size
            typeface = resources.getFont(R.font.jetbrains_mono)
            gravity = Gravity.CENTER
            setPadding(12.dp, 8.dp, 12.dp, 8.dp)
        }
        fun action(label: String, block: () -> Unit) = text(label, 13f).apply {
            minHeight = 48.dp
            minWidth = 48.dp
            setTextColor(accent)
            isFocusable = true
            val background = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
            if (background.resourceId != 0) setBackgroundResource(background.resourceId)
            setOnClickListener { block() }
        }

        val frame = FrameLayout(this)
        val loading = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(dark)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(16.dp, 16.dp, 16.dp, 16.dp)
        }
        val progress = ProgressBar(this)
        val status = text("", 14f)
        // The task ID identifies the app, never a document. Android's result registry
        // survives recreation while the picker is in front. The ViewModel owns the copy.
        val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (isFinishing || session.started || media == null) return@registerForActivityResult
            if (uri == null) finishAndRemoveTask()
            else session.start(application, id, taskId, surface.initialOutput(), uri)
        }
        val choose = media?.let {
            action(it.prompt) {
                try {
                    picker.launch(arrayOf(*it.types))
                } catch (_: RuntimeException) {
                    status.text = "Android could not open the file picker.\n\n${HomeMediaInput.NOTICE}"
                }
            }
        }
        val fallback = action("Open in Omarchy Desktop") {
            WorkspaceRouting.desktopApp(this, if (id == "vector-run.desktop") "vector-run" else id)
            finishAndRemoveTask()
        }
        panel.addView(progress)
        panel.addView(text(label, 20f))
        panel.addView(status)
        val hint = text("Tap with two fingers for the keyboard and window controls.", 13f).apply {
            setTextColor(0xffaeb7ca.toInt())
        }
        panel.addView(hint)
        if (choose != null) panel.addView(choose)
        panel.addView(fallback)
        panel.addView(action("Close") { finishAndRemoveTask() })
        loading.addView(panel)
        val requested = intent.getLongExtra(STARTED, 0L)
        var first = savedInstanceState == null
        surface = HomeWaylandSurface(this, ::controls) {
            if (first && requested > 0) {
                Log.i(TAG, "First Linux frame in ${SystemClock.elapsedRealtime() - requested} ms")
            }
            first = false
            session.firstFrame()
            loading.visibility = View.GONE
        }
        ViewCompat.addAccessibilityAction(surface, "Window controls") { _, _ ->
            controls()
            true
        }
        frame.addView(surface)
        frame.addView(loading)
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) {
            when {
                !session.started || session.state.value.error != null -> finishAndRemoveTask()
                else -> moveTaskToBack(true)
            }
        }
        lifecycleScope.launch {
            var visible: XdgToplevel? = null
            session.state.collect { state ->
                if (state.ended) {
                    finishAndRemoveTask()
                    return@collect
                }
                if (state.active !== visible) {
                    visible = state.active
                    loading.visibility = View.VISIBLE
                    surface.show(visible)
                }
                val choosing = !session.started && media != null
                choose?.visibility = if (choosing) View.VISIBLE else View.GONE
                hint.visibility = if (!choosing && state.error == null && !state.waiting) View.VISIBLE else View.GONE
                progress.visibility = if (!choosing && state.error == null) View.VISIBLE else View.GONE
                status.text = when {
                    state.error != null -> state.error
                    choosing -> "${media.explanation}\n\n${HomeMediaInput.NOTICE}"
                    state.waiting -> "Still waiting for the app. You can try it in Desktop instead."
                    state.preparing && media != null -> "Preparing Linux and copying your selection…"
                    state.preparing -> "Preparing Linux… Initial setup can take a few minutes."
                    else -> "Opening…"
                }
                fallback.visibility = if (!choosing && (state.error != null || state.waiting)) View.VISIBLE else View.GONE
                if (state.error != null || state.waiting) loading.visibility = View.VISIBLE
            }
        }
        if (media == null) session.start(application, id, taskId, surface.initialOutput())
    }

    private fun controls() {
        val state = session.state.value
        val active = state.active ?: return
        if (isFinishing || isDestroyed || menu?.isShowing == true) return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "Toggle keyboard" to { surface.post { surface.toggleKeyboard() } }
        if (state.count > 1) actions += "Next window" to { session.cycle() }
        actions += "Hide app" to { moveTaskToBack(true) }
        actions += "Close window" to { session.closeWindow() }
        menu = AlertDialog.Builder(this)
            .setTitle(active.title.takeIf { it.isNotBlank() }?.take(100) ?: title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, index ->
                if (session.state.value.active === active) actions[index].second()
            }.show()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_MENU ||
            (event.keyCode == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed && event.isAltPressed)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) controls()
            return true
        }
        if (::surface.isInitialized && surface.hasFocus() && surface.forwardKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.data == this.intent.data) Log.i(TAG, "Reused document task=$taskId")
    }

    override fun onDestroy() {
        menu?.dismiss()
        if (::surface.isInitialized) surface.show(null)
        super.onDestroy()
    }

    private fun taskIcon(label: String): Bitmap {
        val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(dark)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 68f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(label.take(2).uppercase(), 80f, 80f - (paint.ascent() + paint.descent()) / 2, paint)
        return bitmap
    }

    companion object {
        private const val TAG = "OmdroidWindow"
        private const val STARTED = "requestedAt"
        private const val LABEL = "linuxLabel"

        fun open(activity: Activity, desktopId: String, label: String) {
            require(ProotCommandBuilder.WINDOW_ID.matches(desktopId))
            val started = SystemClock.elapsedRealtime()
            val document = Uri.Builder().scheme("omdroid").authority("window").appendPath(desktopId).build()
            // intoExisting matches both the private component and the document URI.
            // On return, keep the root Activity and avoid the normal task-launch
            // animation. A task removed in the meantime starts normally.
            val request = Intent(activity, HomeWindowActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(document)
                .putExtra(LABEL, label)
                .putExtra(STARTED, started)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (HomeWindowTasks.live.taskFor(desktopId) != null) {
                request.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            activity.startActivity(request)
        }
    }
}
