package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ImageDecoder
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
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.proot.ProotService
import com.phoshdroid.app.proot.TerminalService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** No Linux preparation or model loading until the user selects a destination. */
class WorkspaceActivity : AppCompatActivity() {
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Workspace shortcuts also use VIEW. Only Games and the game window request this panel.
        val home = packageName == "com.phoshdroid.home"
        val controllerOnly = home && intent.action == Intent.ACTION_VIEW &&
            (intent.getBooleanExtra(CONTROLLER_ONLY, false) || intent.hasExtra(GAME_WITHOUT_PAD))
        if (controllerOnly) supportRequestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        else supportActionBar?.hide()
        val homeAppearance = if (home) HomeAppearance.read(getSharedPreferences("home", MODE_PRIVATE).all) else null
        val colors = if (controllerOnly) {
            homeAppearance?.palette(resources.configuration.isNightModeActive)
        } else null
        val homeTheme = if (home && colors == null) {
            homeAppearance?.palette(resources.configuration.isNightModeActive)
        } else null
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (colors == null && homeTheme == null) setBackgroundColor(Color.rgb(14, 18, 23))
            setPadding(16.dp, 18.dp, 16.dp, 12.dp)
        }
        fun text(label: String, size: Float, color: Int) = TextView(this).apply {
            text = label
            typeface = resources.getFont(if (colors == null && homeTheme == null) R.font.jetbrains_mono else R.font.jetbrains_mono_regular)
            textSize = size
            setTextColor(color)
        }
        val activeTheme = colors ?: homeTheme
        val accent = activeTheme?.accent ?: Color.rgb(96, 235, 166)
        val body = activeTheme?.foreground ?: Color.rgb(178, 192, 206)
        val control = activeTheme?.foreground ?: Color.WHITE
        val sheetBackdrop = if (activeTheme != null && !HomeGlass.crossWindowBlurEnabled(this) &&
            homeAppearance != null && !homeAppearance.systemWallpaper && homeAppearance.wallpaper.isNotEmpty()
        ) {
            val bounds = windowManager.currentWindowMetrics.bounds
            val vw = bounds.width().takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val vh = bounds.height().takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val density = resources.displayMetrics.density
            HomeBackdrop(fixedWidth = vw, fixedHeight = vh).also { backdrop ->
                lifecycleScope.launch {
                    val blurred = withContext(Dispatchers.IO) {
                        runCatching {
                            val raw = ImageDecoder.decodeBitmap(ImageDecoder.createSource(assets, homeAppearance.wallpaper)) { decoder, info, _ ->
                                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                val scale = minOf(1.0, maxOf(vw.toDouble() / info.size.width,
                                    vh.toDouble() / info.size.height), 2048.0 / info.size.width)
                                decoder.setTargetSize(
                                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                                )
                            }
                            val out = HomeGlass.blurViewport(raw, vw, vh, density, sigmaDp = 13.5f, vibrancy = 1.24f)
                            raw.recycle()
                            out
                        }.getOrNull()
                    }
                    if (blurred != null) backdrop.update(blurred)
                }
            }
        } else null
        if (colors == null) {
            if (homeTheme != null) {
                window.applyDialogGlass(this, homeTheme, sheetBackdrop)
            }
            column.addView(text("OMDROID   /   WORKSPACE", 13f, accent).apply {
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
                    if (homeTheme != null) {
                        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                        background = homeGlass(homeTheme, HomeGlassTier.CONTROL)
                        foreground = homeRipple(homeTheme.selection)
                    } else {
                        background = StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_pressed), tile(Color.rgb(22, 97, 73)))
                            addState(intArrayOf(android.R.attr.state_focused), tile(Color.rgb(23, 84, 69)))
                            addState(intArrayOf(), tile(Color.rgb(28, 35, 44)))
                        }
                    }
                    addView(text(title, 17f, control).apply { setTypeface(typeface, Typeface.BOLD) })
                    addView(text(detail, 12f, body))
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
            row("Games", if (home) "Steam library and store" else "Play Vector Run or a Linux game") {
                if (home) startActivity(gamesIntent(this)) else WorkspaceRouting.desktop(this, games = true)
            }
        } else {
            window.applyDialogGlass(this, colors, sheetBackdrop)
            column.addView(text("Controller", 19f, accent).apply {
                typeface = resources.getFont(R.font.jetbrains_mono_bold)
                isAccessibilityHeading = true
                setPadding(0, 0, 0, 12.dp)
            })
        }
        val status = text("Controller", 14f, accent).apply {
            if (colors == null) {
                setPadding(8.dp, 6.dp, 0, 0)
            } else {
                background = homeGlass(colors, HomeGlassTier.CONTROL)
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        }
        column.addView(status)
        watchControllers(status)
        if (home) {
            val settings = getSharedPreferences("home", MODE_PRIVATE)
            val needsRestart = intent.getBooleanExtra(GAME_WITHOUT_PAD, false)
            val description = text("", if (controllerOnly) 13f else 12f, body).apply { setPadding(8.dp, 0, 0, 8.dp) }
            fun describeSteamInput() {
                description.text = when {
                    !DesktopController.steamInput -> "Enable before launching a Steam game or Desktop. Home remembers your choice."
                    needsRestart -> "Save and quit this game, then launch it again from Home. Resume keeps the old controller settings."
                    DesktopController.steamAttached -> "Steam Client has a controller. Launch Windows games from Home for Xbox controls."
                    else -> "Enabled for future launches. Restart games or Desktop opened without Steam Input."
                } + if (DesktopController.steamInput) " Turn off Steam Input to use the layout below." else ""
            }
            column.addView(CheckBox(this).apply {
                text = "Steam Input (experimental)"
                setTextColor(control)
                if (controllerOnly) typeface = resources.getFont(R.font.jetbrains_mono_regular)
                minHeight = 48.dp
                buttonTintList = ColorStateList.valueOf(accent)
                isChecked = DesktopController.steamInput
                setOnCheckedChangeListener { _, checked ->
                    DesktopController.chooseSteamInput(settings, checked)
                    describeSteamInput()
                }
            })
            describeSteamInput()
            column.addView(description)
            column.addView(text("Keyboard and mouse layout", 14f, accent).apply {
                isAccessibilityHeading = true
                setPadding(8.dp, if (controllerOnly) 10.dp else 0, 0, 0)
            })
        }
        val help = text("", if (controllerOnly) 13f else 12f, body).apply { setPadding(8.dp, 0, 0, 8.dp) }
        val layouts = RadioGroup(this).apply {
            val screen = resources.configuration
            val stack = controllerOnly && (screen.screenWidthDp < 360 || screen.fontScale > 1.1f)
            orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        for (layout in ControllerLayout.entries) {
            val choice = RadioButton(this).apply {
                id = View.generateViewId()
                text = layout.label
                setTextColor(control)
                if (controllerOnly) typeface = resources.getFont(R.font.jetbrains_mono_regular)
                minHeight = 48.dp
                buttonTintList = ColorStateList.valueOf(accent)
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
        if (colors == null) {
            column.addView(text("Desktop settings", 14f, accent).apply {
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
        } else {
            val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            panel.addView(ScrollView(this).apply { addView(column) }, LinearLayout.LayoutParams(-1, 0, 1f))
            panel.addView(Button(this).apply {
                text = "Done"
                isAllCaps = false
                minHeight = 48.dp
                typeface = resources.getFont(R.font.jetbrains_mono_bold)
                stateListAnimator = null
                backgroundTintList = null
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                background = homeAccentButton(colors)
                foreground = homeRipple(colors.selection)
                setTextColor(colors.background)
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(16.dp, 0, 16.dp, 16.dp) })
            setContentView(panel)
        }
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
        private const val CONTROLLER_ONLY = "controllerOnly"

        internal fun controller(context: Context) =
            target(context, WorkspaceActivity::class.java).putExtra(CONTROLLER_ONLY, true)

        private fun target(context: Context, activity: Class<out Activity>) =
            Intent(context, activity).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private fun gamesIntent(context: Context): Intent {
            val games = if (context.packageName == "com.phoshdroid.home") HomeActivity::class.java else LauncherActivity::class.java
            return target(context, games).setAction(WorkspaceRouting.GAMES)
        }

        /** Dynamic shortcuts retain the actual preview package in their component names. */
        fun publish(app: Context) {
            thread(name = "WorkspaceShortcuts") {
                runCatching {
                    val manager = app.getSystemService(ShortcutManager::class.java) ?: return@thread
                    val items = listOf(
                        Triple("Workspace", target(app, WorkspaceActivity::class.java), R.mipmap.ic_launcher),
                        Triple("Terminal", target(app, WorkspaceTerminalActivity::class.java), R.mipmap.ic_launcher),
                        Triple("Agent", target(app, TensorFoldActivity::class.java), R.mipmap.ic_launcher_tensorfold),
                        Triple("Games", gamesIntent(app), R.mipmap.ic_launcher),
                    ).take(manager.maxShortcutCountPerActivity)
                    // Upgrade the existing Games shortcut in place even though its ID is unchanged.
                    val current = manager.dynamicShortcuts.associateBy { it.id }
                    if (current.size == items.size && items.all { (name, intent) ->
                        current[name]?.intent?.filterEquals(intent) == true
                    }) return@thread
                    manager.dynamicShortcuts = items.mapIndexed { index, (name, intent, icon) ->
                        ShortcutInfo.Builder(app, name).setShortLabel(name).setRank(index)
                            .setIcon(Icon.createWithResource(app, icon)).setIntent(intent).build()
                    }
                }.onFailure { Log.w("Omdroid", "Launcher shortcuts unavailable", it) }
            }
        }
    }
}
