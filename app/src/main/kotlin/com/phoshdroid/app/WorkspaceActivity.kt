package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.StateListDrawable
import android.hardware.input.InputManager
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.phoshdroid.app.proot.ProotService
import com.phoshdroid.app.proot.TerminalService
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** No Linux preparation or model loading until the user selects a destination. */
class WorkspaceActivity : AppCompatActivity() {
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(14, 18, 23))
            setPadding(16.dp, 18.dp, 16.dp, 12.dp)
        }
        fun text(label: String, size: Float, color: Int) = TextView(this).apply {
            text = label
            typeface = resources.getFont(R.font.jetbrains_mono)
            textSize = size
            setTextColor(color)
        }
        val green = Color.rgb(96, 235, 166)
        val grey = Color.rgb(178, 192, 206)
        column.addView(text("OMDROID   /   WORKSPACE", 13f, green).apply {
            setPadding(8.dp, 0, 0, 12.dp)
        })
        fun row(title: String, detail: String, launch: () -> Unit) {
            fun tile(color: Int) = GradientDrawable().apply {
                setColor(color)
                cornerRadius = 10.dp.toFloat()
            }
            val choice = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                setPadding(16.dp, 10.dp, 16.dp, 10.dp)
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), tile(Color.rgb(22, 97, 73)))
                    addState(intArrayOf(android.R.attr.state_focused), tile(Color.rgb(23, 84, 69)))
                    addState(intArrayOf(), tile(Color.rgb(28, 35, 44)))
                }
                addView(text(title, 17f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(text(detail, 12f, grey))
                setOnClickListener { launch(); finish() }
            }
            column.addView(choice, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 7.dp })
        }
        row("Desktop", if (ProotService.isDesktopRunning()) "Return to Omarchy" else "Open Omarchy") {
            WorkspaceRouting.desktop(this)
        }
        row("Terminal", if (TerminalService.running) "Resume your shell" else "Open a persistent shell") {
            startActivity(target(this, WorkspaceTerminalActivity::class.java))
        }
        row("Agent", if (ProotService.isHeadlessRunning()) "Return to your local agent" else "Choose a local model") {
            startActivity(target(this, TensorFoldActivity::class.java))
        }
        row("Games", "Play Vector Run or a Linux game") { WorkspaceRouting.desktop(this, games = true) }
        val status = text("Controller", 14f, green).apply { setPadding(8.dp, 6.dp, 0, 0) }
        column.addView(status)
        watchControllers(status)
        if (packageName == "com.phoshdroid.home") {
            val settings = getSharedPreferences("home", MODE_PRIVATE)
            val needsRestart = intent.getBooleanExtra(GAME_WITHOUT_PAD, false)
            val description = text("", 12f, grey).apply { setPadding(8.dp, 0, 0, 8.dp) }
            fun describeSteamInput() {
                description.text = when {
                    !DesktopController.steamInput -> "Enable before launching a Steam game or Desktop. Home remembers your choice."
                    needsRestart -> "Save and quit this game, then launch it again from Home. Resume keeps the old controller settings."
                    DesktopController.steamAttached -> "Steam Client has a controller. Launch Windows games from Home for Xbox controls."
                    else -> "Enabled for future launches. Restart games or Desktop opened without Steam Input."
                } + " Turn off Steam Input to use the layout below."
            }
            column.addView(CheckBox(this).apply {
                text = "Steam Input (experimental)"
                setTextColor(Color.WHITE)
                minHeight = 48.dp
                buttonTintList = ColorStateList.valueOf(green)
                isChecked = DesktopController.steamInput
                setOnCheckedChangeListener { _, checked ->
                    DesktopController.chooseSteamInput(settings, checked)
                    describeSteamInput()
                }
            })
            describeSteamInput()
            column.addView(description)
            column.addView(text("Keyboard and mouse layout", 14f, green).apply { setPadding(8.dp, 0, 0, 0) })
        }
        val help = text("", 12f, grey).apply { setPadding(8.dp, 0, 0, 8.dp) }
        val layouts = RadioGroup(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (layout in ControllerLayout.entries) {
            val choice = RadioButton(this).apply {
                id = View.generateViewId()
                text = layout.label
                setTextColor(Color.WHITE)
                minHeight = 48.dp
                buttonTintList = ColorStateList.valueOf(green)
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        DesktopController.layout = layout
                        help.text = when (layout) {
                            ControllerLayout.OFF -> "Pair in Android, then choose a layout for games that accept keyboard and mouse input."
                            ControllerLayout.ARROWS -> "Stick / D-pad → arrows    A → Enter\nB → Esc    X → Space    Start → P"
                            ControllerLayout.WASD -> "Move with the left stick and aim with the right. RT / RB click, LT / LB right-click.\n" +
                                "D-pad → arrows    A → Space    B → Esc\nX → R    Y → E    L3 → Shift    R3 → C\nStart → Enter    Select → Tab"
                        }
                    }
                }
            }
            layouts.addView(choice)
            if (DesktopController.layout == layout) layouts.check(choice.id)
        }
        column.addView(layouts)
        column.addView(help)
        column.addView(text("Desktop settings", 14f, green).apply {
            gravity = Gravity.CENTER
            minHeight = 48.dp
            isFocusable = true
            setOnClickListener {
                startActivity(target(this@WorkspaceActivity, LauncherActivity::class.java)
                    .setAction(LauncherActivity.ACTION_SETTINGS))
                finish()
            }
        })
        setContentView(ScrollView(this).apply { addView(column) })
        window.setLayout(minOf(408.dp, (resources.configuration.screenWidthDp - 24).coerceAtLeast(160).dp),
            ViewGroup.LayoutParams.WRAP_CONTENT)
        setFinishOnTouchOutside(true)
    }

    private fun watchControllers(status: TextView) {
        val manager = getSystemService(InputManager::class.java) ?: return
        lifecycle.addObserver(object : DefaultLifecycleObserver, InputManager.InputDeviceListener {
            @SuppressLint("SetTextI18n")
            fun refresh() {
                val connected = manager.inputDeviceIds.count { id ->
                    manager.getInputDevice(id).isPhysicalController()
                }
                status.text = when (connected) {
                    0 -> "Android · No controller"
                    1 -> "Android · Controller connected"
                    else -> "Android · Controllers connected ($connected)"
                }
            }

            override fun onStart(owner: LifecycleOwner) {
                manager.registerInputDeviceListener(this, null)
                refresh()
            }

            override fun onStop(owner: LifecycleOwner) = manager.unregisterInputDeviceListener(this)
            override fun onInputDeviceAdded(id: Int) = refresh()
            override fun onInputDeviceChanged(id: Int) = refresh()
            override fun onInputDeviceRemoved(id: Int) = refresh()
        })
    }

    companion object {
        internal const val GAME_WITHOUT_PAD = "gameWithoutPad"

        private fun target(context: Context, activity: Class<out Activity>) =
            Intent(context, activity).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Dynamic shortcuts retain the actual preview package in their component names. */
        fun publish(app: Context) {
            thread(name = "WorkspaceShortcuts") {
                runCatching {
                    val manager = app.getSystemService(ShortcutManager::class.java) ?: return@thread
                    val items = listOf(
                        Triple("Workspace", WorkspaceActivity::class.java, R.mipmap.ic_launcher),
                        Triple("Terminal", WorkspaceTerminalActivity::class.java, R.mipmap.ic_launcher),
                        Triple("Agent", TensorFoldActivity::class.java, R.mipmap.ic_launcher_tensorfold),
                        Triple("Games", LauncherActivity::class.java, R.mipmap.ic_launcher),
                    ).take(manager.maxShortcutCountPerActivity)
                    if (manager.dynamicShortcuts.map { it.id }.toSet() == items.map { it.first }.toSet()) return@thread
                    manager.dynamicShortcuts = items.mapIndexed { index, (name, activity, icon) ->
                        val intent = target(app, activity)
                        if (activity == LauncherActivity::class.java) intent.action = WorkspaceRouting.GAMES
                        ShortcutInfo.Builder(app, name).setShortLabel(name).setRank(index)
                            .setIcon(Icon.createWithResource(app, icon)).setIntent(intent).build()
                    }
                }.onFailure { Log.w("Omdroid", "Launcher shortcuts unavailable", it) }
            }
        }
    }
}
