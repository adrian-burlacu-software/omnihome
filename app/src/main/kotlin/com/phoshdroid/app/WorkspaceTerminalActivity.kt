package com.phoshdroid.app

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.phoshdroid.app.proot.TerminalService
import com.termux.shared.termux.terminal.TermuxTerminalViewClientBase
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalEmulator
import com.termux.view.TerminalView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.roundToInt

class WorkspaceTerminalActivity : AppCompatActivity() {
    private lateinit var root: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var topDivider: View
    private lateinit var terminal: TerminalView
    private lateinit var notice: TextView
    private lateinit var hud: TextView
    private lateinit var jumpBottom: TextView
    private lateinit var swipeChip: TextView
    private lateinit var bottomDivider: View
    private lateinit var extraKeysContainer: LinearLayout

    private lateinit var palette: TerminalPalette
    private lateinit var prefs: TerminalPrefs
    private lateinit var monoRegular: Typeface
    private lateinit var monoBold: Typeface
    private lateinit var gestures: TerminalTouchStateMachine

    private val modifiers = TerminalModifierState()
    private val modifierViews = mutableMapOf<ModifierKey, KeyCell>()
    private val topButtons = mutableListOf<TextView>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideHud = Runnable {
        hud.animate().alpha(0f).setDuration(180L).withEndAction { hud.visibility = View.GONE }.start()
    }
    private val preDrawScrollSync = ViewTreeObserver.OnPreDrawListener {
        syncScrollIndicator()
        true
    }
    private var activeRepeat: Runnable? = null
    private var activeLongPress: Runnable? = null

    private var liveFontSp: Float = TerminalPrefs.DEFAULT_FONT_SP
    private var gestureModifiers: Int = 0
    private var primaryPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var secondaryPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var terminalAttachedToTouch: Boolean = false

    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private val Float.dpf get() = this * resources.displayMetrics.density

    private data class KeyCell(
        val box: FrameLayout,
        val primary: TextView,
        val hint: TextView?,
        val spec: TerminalKeySpec,
    )

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        monoRegular = runCatching { resources.getFont(R.font.jetbrains_mono_regular) }.getOrElse { Typeface.MONOSPACE }
        monoBold = runCatching { resources.getFont(R.font.jetbrains_mono_bold) }.getOrElse { Typeface.DEFAULT_BOLD }
        prefs = TerminalPrefs.read(getSharedPreferences(TerminalPrefs.PREFS_NAME, MODE_PRIVATE).all)
        liveFontSp = prefs.fontSizeSp
        palette = resolvePalette()
        applyColorScheme(palette)
        gestures = buildTouchStateMachine()

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.ime() or
                    WindowInsetsCompat.Type.displayCutout(),
            )
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        topBar = buildTopBar()
        topDivider = View(this)
        root.addView(topBar, LinearLayout.LayoutParams(-1, 40.dp))
        root.addView(topDivider, LinearLayout.LayoutParams(-1, 1.dp))

        terminal = TerminalView(this, null).apply {
            setTerminalViewClient(object : TermuxTerminalViewClientBase() {
                override fun onScale(scale: Float): Float {
                    adjustFontSize(scale)
                    return 1.0f
                }

                override fun onSingleTapUp(e: MotionEvent) {
                    requestFocus()
                    showSoftKeyboard()
                }

                override fun isTerminalViewSelected() = true

                override fun shouldUseCtrlSpaceWorkaround() = true

                override fun readControlKey(): Boolean = consumeModifier(ModifierKey.CTRL)

                override fun readAltKey(): Boolean = consumeModifier(ModifierKey.ALT)

                override fun readShiftKey(): Boolean = consumeModifier(ModifierKey.SHIFT)

                override fun onEmulatorSet() {
                    mEmulator?.mColors?.reset()
                    setTerminalCursorBlinkerRate(600)
                    setTerminalCursorBlinkerState(true, true)
                    invalidate()
                }
            })
            setTextSize((prefs.fontSizeSp * resources.displayMetrics.density).roundToInt())
            setTypeface(monoRegular)
            isFocusableInTouchMode = true
            setOnTouchListener { _, event -> handleTerminalTouch(event) }
        }

        notice = TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = monoRegular
            textSize = 13f
            setPadding(20.dp, 12.dp, 20.dp, 12.dp)
            visibility = View.GONE
            setOnClickListener { if (!TerminalService.running) launchShell() }
        }

        hud = TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = monoBold
            textSize = 13f
            setPadding(14.dp, 6.dp, 14.dp, 6.dp)
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }

        jumpBottom = TextView(this).apply {
            text = "↓ Bottom"
            gravity = Gravity.CENTER
            typeface = monoBold
            textSize = 12f
            setPadding(12.dp, 7.dp, 12.dp, 7.dp)
            visibility = View.GONE
            contentDescription = "Jump to bottom of terminal"
            setOnClickListener {
                terminal.setTopRow(0)
                terminal.invalidate()
                syncScrollIndicator()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }

        val frame = FrameLayout(this).apply {
            addView(terminal, FrameLayout.LayoutParams(-1, -1))
            addView(
                notice,
                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
                    setMargins(24.dp, 16.dp, 24.dp, 16.dp)
                },
            )
            addView(
                hud,
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = 12.dp
                },
            )
            addView(
                jumpBottom,
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                    marginEnd = 12.dp
                    bottomMargin = 12.dp
                },
            )
        }
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

        bottomDivider = View(this)
        extraKeysContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bottomDivider, LinearLayout.LayoutParams(-1, 1.dp))
        root.addView(extraKeysContainer, LinearLayout.LayoutParams(-1, -2))

        rebuildExtraKeys()
        applyChromeTheme(palette, rebuildKeys = false)
        terminal.viewTreeObserver.addOnPreDrawListener(preDrawScrollSync)
        setContentView(root)

        lifecycleScope.launch {
            TerminalService.session.collect { session ->
                if (session != null) {
                    terminal.attachSession(session)
                    terminal.mEmulator?.mColors?.reset()
                    terminal.requestFocus()
                    terminal.onScreenUpdated()
                    syncScrollIndicator()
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

    @SuppressLint("SetTextI18n")
    private fun buildTopBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.dp, 0, 4.dp, 0)
        }

        fun topAction(label: String, description: String, action: (View) -> Unit): TextView =
            TextView(this).apply {
                text = label
                contentDescription = description
                gravity = Gravity.CENTER
                typeface = monoRegular
                textSize = 12f
                isSingleLine = true
                setPadding(10.dp, 0, 10.dp, 0)
                minWidth = 40.dp
                setOnClickListener {
                    tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    action(this)
                }
                topButtons += this
            }

        bar.addView(topAction("Desk", "Open Omarchy Desktop") { WorkspaceRouting.open(this) }, LinearLayout.LayoutParams(-2, -1))
        bar.addView(
            topAction("Agent", "Open Omdroid Agent") {
                startActivity(Intent(this, TensorFoldActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            LinearLayout.LayoutParams(-2, -1),
        )
        bar.addView(
            topAction("Take", "Take terminal input from Desktop") {
                TerminalService.session.value?.write("\u001d")
                showHud("Taken control")
            },
            LinearLayout.LayoutParams(-2, -1),
        )

        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        swipeChip = TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = monoBold
            textSize = 11.5f
            isSingleLine = true
            setPadding(9.dp, 4.dp, 9.dp, 4.dp)
            setOnClickListener {
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                toggleSwipeMode()
            }
        }
        bar.addView(
            swipeChip,
            LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = 4.dp
            },
        )
        updateSwipeChip()

        bar.addView(topAction("⎘", "Paste clipboard") { pasteClipboard() }, LinearLayout.LayoutParams(-2, -1))
        bar.addView(topAction("⌨", "Toggle keyboard") { toggleSoftKeyboard() }, LinearLayout.LayoutParams(-2, -1))
        bar.addView(topAction("⋮", "Terminal options") { showOptionsMenu(it) }, LinearLayout.LayoutParams(-2, -1))
        return bar
    }

    private fun updateSwipeChip() {
        val compact = resources.configuration.screenWidthDp < 390
        swipeChip.text = if (compact) prefs.swipeMode.badge else "${prefs.swipeMode.badge} ${prefs.swipeMode.label}"
        swipeChip.contentDescription = "Swipe mode: ${prefs.swipeMode.label}. Tap to switch."
        if (::palette.isInitialized) {
            val active = prefs.swipeMode == TerminalSwipeMode.ARROWS
            swipeChip.setTextColor(if (active) palette.accent else palette.keyText)
            swipeChip.background = borderedBox(
                fill = if (active) homeAlpha(palette.accent, if (palette.isLight) 34 else 42) else palette.keySurface,
                stroke = if (active) homeAlpha(palette.accent, 140) else palette.barBorder,
                radiusPx = 4f.dpf,
            )
        }
    }

    private fun toggleSwipeMode() {
        val next = if (prefs.swipeMode == TerminalSwipeMode.ARROWS) TerminalSwipeMode.SCROLL else TerminalSwipeMode.ARROWS
        updatePrefs(prefs.copy(swipeMode = next))
        updateSwipeChip()
        showHud(
            if (next == TerminalSwipeMode.ARROWS) "✛ Swipe: Arrows (2-finger scroll)"
            else "↕ Swipe: Scroll (← → still arrows)",
        )
    }

    private fun rebuildExtraKeys() {
        stopActiveKeyTimers()
        modifierViews.clear()
        extraKeysContainer.removeAllViews()
        val rows = TerminalExtraKeysSpec.rows(prefs.barRows)
        val visible = rows.isNotEmpty()
        bottomDivider.visibility = if (visible) View.VISIBLE else View.GONE
        extraKeysContainer.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return

        val compactHeight = resources.configuration.screenHeightDp < 440
        val rowHeight = if (compactHeight) 34.dp else 38.dp
        val pad = 2.dp

        for (rowSpec in rows) {
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(pad, pad, pad, pad)
            }
            for (keySpec in rowSpec) {
                val cell = buildExtraKeyCell(keySpec)
                rowView.addView(
                    cell.box,
                    LinearLayout.LayoutParams(0, rowHeight, 1f).apply {
                        setMargins(1.dp, 0, 1.dp, 0)
                    },
                )
            }
            extraKeysContainer.addView(rowView, LinearLayout.LayoutParams(-1, -2))
        }
        refreshModifierVisuals()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildExtraKeyCell(spec: TerminalKeySpec): KeyCell {
        val box = FrameLayout(this).apply {
            contentDescription = if (spec.altLabel != null) {
                "${spec.description}; swipe up for ${spec.altLabel}"
            } else {
                spec.description
            }
            isFocusable = false
        }
        val primary = TextView(this).apply {
            text = spec.label
            gravity = Gravity.CENTER
            typeface = if (spec.action is TerminalKeyAction.Modifier) monoBold else monoRegular
            textSize = if (spec.label.length >= 4) 11f else 12.5f
            isSingleLine = true
            setTextColor(palette.keyText)
        }
        box.addView(primary, FrameLayout.LayoutParams(-1, -1))

        val hint = spec.altLabel?.let { alt ->
            TextView(this).apply {
                text = alt
                typeface = monoRegular
                textSize = 8f
                isSingleLine = true
                setTextColor(palette.keyHint)
                setPadding(0, 1.dp, 3.dp, 0)
            }.also { hintView ->
                box.addView(hintView, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            }
        }

        val cell = KeyCell(box, primary, hint, spec)
        if (spec.action is TerminalKeyAction.Modifier) {
            modifierViews[spec.action.key] = cell
        }
        styleKeyCell(cell, pressed = false, altActive = false)

        when (spec.action) {
            is TerminalKeyAction.Trackpad -> attachTrackpadListener(cell)
            is TerminalKeyAction.Modifier -> attachModifierKeyListener(cell, spec.action.key)
            else -> attachStandardKeyListener(cell)
        }
        return cell
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTrackpadListener(cell: KeyCell) {
        val pad = ThumbTrackpadStateMachine(
            touchSlopPx = 8f.dpf,
            stepPx = 22f.dpf,
        )
        var capturedMods = 0
        var dragged = false

        cell.box.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    gestures.reset()
                    pad.onDown(event.x, event.y)
                    capturedMods = modifiers.snapshotModifiers()
                    dragged = false
                    styleKeyCell(cell, pressed = true, altActive = true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val arrows = pad.onMove(event.x, event.y, prefs.invertVerticalArrows)
                    if (arrows.isNotEmpty()) {
                        dragged = true
                        for (arrow in arrows) {
                            sendArrow(arrow, capturedMods)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val result = pad.onUp(event.x, event.y, prefs.invertVerticalArrows)
                    styleKeyCell(cell, pressed = false, altActive = false)
                    if (result.wasTap) {
                        tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                        toggleSwipeMode()
                    } else {
                        result.finalArrow?.let { sendArrow(it, capturedMods) }
                        if (dragged || result.finalArrow != null) consumeArmedModifiers()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    styleKeyCell(cell, pressed = false, altActive = false)
                    if (dragged) consumeArmedModifiers()
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachModifierKeyListener(cell: KeyCell, key: ModifierKey) {
        val swipeUpThreshold = 18f.dpf
        var downY = 0f
        var altActive = false
        var longLocked = false

        cell.box.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    gestures.reset()
                    downY = event.y
                    altActive = false
                    longLocked = false
                    styleKeyCell(cell, pressed = true, altActive = false)
                    stopActiveKeyTimers()
                    val lockTask = Runnable {
                        longLocked = true
                        val state = modifiers.longPress(key)
                        refreshModifierVisuals()
                        tickHaptic(HapticFeedbackConstants.LONG_PRESS)
                        showHud(
                            if (state == ModifierLatch.LOCKED) "${key.label} locked"
                            else "${key.label} off",
                        )
                    }
                    activeLongPress = lockTask
                    uiHandler.postDelayed(lockTask, 420L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!longLocked && cell.spec.altAction != null) {
                        val shouldAlt = (downY - event.y) >= swipeUpThreshold
                        if (shouldAlt != altActive) {
                            altActive = shouldAlt
                            if (altActive) {
                                stopActiveKeyTimers()
                                tickHaptic(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            styleKeyCell(cell, pressed = true, altActive = altActive)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    stopActiveKeyTimers()
                    if (altActive && cell.spec.altAction != null) {
                        executeKeyAction(cell.spec.altAction, cell.spec.altLabel)
                        refreshModifierVisuals()
                    } else if (!longLocked) {
                        val state = modifiers.tap(key, SystemClock.uptimeMillis())
                        tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                        refreshModifierVisuals()
                        if (state == ModifierLatch.LOCKED) showHud("${key.label} locked")
                    } else {
                        refreshModifierVisuals()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    stopActiveKeyTimers()
                    refreshModifierVisuals()
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachStandardKeyListener(cell: KeyCell) {
        val swipeUpThreshold = 18f.dpf
        var downY = 0f
        var altActive = false
        var repeatCount = 0

        cell.box.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    gestures.reset()
                    downY = event.y
                    altActive = false
                    repeatCount = 0
                    styleKeyCell(cell, pressed = true, altActive = false)
                    stopActiveKeyTimers()
                    if (cell.spec.repeatable) {
                        val repeater = object : Runnable {
                            override fun run() {
                                if (altActive) return
                                repeatCount++
                                executeKeyAction(cell.spec.action, cell.spec.label, quietHud = true)
                                uiHandler.postDelayed(this, 65L)
                            }
                        }
                        activeRepeat = repeater
                        uiHandler.postDelayed(repeater, 360L)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (cell.spec.altAction != null) {
                        val shouldAlt = (downY - event.y) >= swipeUpThreshold
                        if (shouldAlt != altActive) {
                            altActive = shouldAlt
                            if (altActive) {
                                stopActiveKeyTimers()
                                tickHaptic(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            styleKeyCell(cell, pressed = true, altActive = altActive)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    stopActiveKeyTimers()
                    styleKeyCell(cell, pressed = false, altActive = false)
                    if (altActive && cell.spec.altAction != null) {
                        executeKeyAction(cell.spec.altAction, cell.spec.altLabel)
                    } else if (repeatCount == 0) {
                        executeKeyAction(cell.spec.action, cell.spec.label)
                    } else {
                        consumeArmedModifiers()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    stopActiveKeyTimers()
                    styleKeyCell(cell, pressed = false, altActive = false)
                    true
                }
                else -> false
            }
        }
    }

    private fun styleKeyCell(cell: KeyCell, pressed: Boolean, altActive: Boolean) {
        val modState = (cell.spec.action as? TerminalKeyAction.Modifier)?.let { modifiers.state(it.key) }
        val showAlt = altActive && cell.spec.altLabel != null
        cell.primary.text = when {
            showAlt -> cell.spec.altLabel
            modState == ModifierLatch.LOCKED -> "${cell.spec.label}•"
            else -> cell.spec.label
        }
        cell.hint?.visibility = if (showAlt) View.INVISIBLE else View.VISIBLE

        val (fill, stroke, textColor) = when {
            showAlt -> Triple(palette.accent, palette.accent, palette.accentText)
            modState == ModifierLatch.LOCKED -> Triple(palette.accent, palette.accent, palette.accentText)
            modState == ModifierLatch.ARMED -> Triple(
                homeAlpha(palette.accent, if (palette.isLight) 42 else 56),
                palette.accent,
                palette.accent,
            )
            pressed -> Triple(palette.keyPressed, homeAlpha(palette.accent, 140), palette.keyText)
            else -> Triple(palette.keySurface, palette.barBorder, palette.keyText)
        }
        cell.primary.setTextColor(textColor)
        cell.hint?.setTextColor(if (modState == ModifierLatch.LOCKED) homeAlpha(palette.accentText, 190) else palette.keyHint)
        cell.box.background = borderedBox(fill = fill, stroke = stroke, radiusPx = 4f.dpf)
    }

    private fun refreshModifierVisuals() {
        for ((_, cell) in modifierViews) {
            styleKeyCell(cell, pressed = false, altActive = false)
        }
    }

    private fun consumeModifier(key: ModifierKey): Boolean {
        val active = modifiers.consume(key)
        if (active) uiHandler.post { refreshModifierVisuals() }
        return active
    }

    private fun consumeArmedModifiers() {
        if (modifiers.consumeArmedAll()) refreshModifierVisuals()
    }

    private fun executeKeyAction(action: TerminalKeyAction, hudLabel: String?, quietHud: Boolean = false) {
        val session = terminal.currentSession ?: TerminalService.session.value ?: return
        when (action) {
            is TerminalKeyAction.Code -> {
                var keyMod = modifiers.snapshotModifiers()
                if (action.ctrl) keyMod = keyMod or KeyHandler.KEYMOD_CTRL
                if (action.alt) keyMod = keyMod or KeyHandler.KEYMOD_ALT
                if (action.shift) keyMod = keyMod or KeyHandler.KEYMOD_SHIFT
                if (terminal.mEmulator != null) {
                    terminal.handleKeyCode(action.keyCode, keyMod)
                } else {
                    KeyHandler.getCode(action.keyCode, keyMod, false, false)?.let { session.write(it) }
                }
                consumeArmedModifiers()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                if (!quietHud && hudLabel != null && (keyMod != 0 || action.shift || action.keyCode in setOf(
                        KeyEvent.KEYCODE_MOVE_HOME,
                        KeyEvent.KEYCODE_MOVE_END,
                        KeyEvent.KEYCODE_PAGE_UP,
                        KeyEvent.KEYCODE_PAGE_DOWN,
                    ))
                ) {
                    showHud(TerminalModifierState.formatHud(if (action.shift) keyMod and KeyHandler.KEYMOD_SHIFT.inv() else keyMod, hudLabel))
                }
            }
            is TerminalKeyAction.ControlChar -> {
                terminal.mEmulator?.setCursorBlinkState(true)
                session.writeCodePoint(false, action.codePoint)
                consumeArmedModifiers()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                if (!quietHud && hudLabel != null) showHud(hudLabel)
            }
            is TerminalKeyAction.Text -> {
                action.value.codePoints().forEach { cp ->
                    terminal.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, cp, false, false)
                }
                refreshModifierVisuals()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            is TerminalKeyAction.Modifier, TerminalKeyAction.Trackpad -> Unit
        }
        terminal.requestFocus()
        syncScrollIndicator()
    }

    private fun handleTerminalTouch(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return false
        val selecting = terminal.isSelectingText()
        if (selecting) {
            gestures.reset()
            terminalAttachedToTouch = false
            return false
        }

        val result = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                primaryPointerId = event.getPointerId(0)
                secondaryPointerId = MotionEvent.INVALID_POINTER_ID
                terminalAttachedToTouch = true
                gestureModifiers = modifiers.snapshotModifiers()
                gestures.onDown(
                    x = event.x,
                    y = event.y,
                    timeMs = event.eventTime,
                    selectingText = false,
                    doubleTapEnabled = prefs.doubleTap != TerminalTapAction.OFF,
                )
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (secondaryPointerId == MotionEvent.INVALID_POINTER_ID && event.pointerCount >= 2) {
                    val idx0 = event.findPointerIndex(primaryPointerId).takeIf { it >= 0 } ?: 0
                    val idx1 = event.actionIndex.takeIf { it != idx0 } ?: if (idx0 == 0) 1 else 0
                    primaryPointerId = event.getPointerId(idx0)
                    secondaryPointerId = event.getPointerId(idx1)
                    gestures.onPointerDown(
                        x0 = event.getX(idx0),
                        y0 = event.getY(idx0),
                        x1 = event.getX(idx1),
                        y1 = event.getY(idx1),
                        timeMs = event.eventTime,
                        selectingText = false,
                    )
                } else {
                    TerminalTouchResult(claimed = true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && secondaryPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val idx0 = event.findPointerIndex(primaryPointerId)
                    val idx1 = event.findPointerIndex(secondaryPointerId)
                    if (idx0 >= 0 && idx1 >= 0) {
                        gestures.onMoveTwo(
                            x0 = event.getX(idx0),
                            y0 = event.getY(idx0),
                            x1 = event.getX(idx1),
                            y1 = event.getY(idx1),
                            swipeMode = prefs.swipeMode,
                            invertVertical = prefs.invertVerticalArrows,
                            lineHeightPx = terminalLineHeightPx(),
                        )
                    } else {
                        TerminalTouchResult(claimed = true)
                    }
                } else {
                    val idx = event.findPointerIndex(primaryPointerId).takeIf { it >= 0 } ?: 0
                    gestures.onMoveSingle(
                        x = event.getX(idx),
                        y = event.getY(idx),
                        swipeMode = prefs.swipeMode,
                        invertVertical = prefs.invertVerticalArrows,
                        topRow = terminal.topRow,
                        selectingText = false,
                    )
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(event.actionIndex)
                if (liftedId == primaryPointerId || liftedId == secondaryPointerId) {
                    secondaryPointerId = MotionEvent.INVALID_POINTER_ID
                    gestures.onPointerUp(
                        timeMs = event.eventTime,
                        swipeMode = prefs.swipeMode,
                        invertVertical = prefs.invertVerticalArrows,
                        twoFingerTapEnabled = prefs.twoFingerTap != TerminalTapAction.OFF,
                    )
                } else {
                    TerminalTouchResult(claimed = true)
                }
            }
            MotionEvent.ACTION_UP -> {
                val idx = event.findPointerIndex(primaryPointerId).takeIf { it >= 0 } ?: 0
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                secondaryPointerId = MotionEvent.INVALID_POINTER_ID
                gestures.onUp(
                    x = event.getX(idx),
                    y = event.getY(idx),
                    timeMs = event.eventTime,
                    invertVertical = prefs.invertVerticalArrows,
                    selectingText = false,
                )
            }
            MotionEvent.ACTION_CANCEL -> {
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                secondaryPointerId = MotionEvent.INVALID_POINTER_ID
                gestures.onCancel()
            }
            else -> TerminalTouchResult(claimed = false)
        }

        if (result.cancelTerminal && terminalAttachedToTouch) {
            terminalAttachedToTouch = false
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            terminal.onTouchEvent(cancel)
            cancel.recycle()
        }

        var zoomed = false
        for (gesture in result.events) {
            when (gesture) {
                is TerminalGestureEvent.Arrow -> sendArrow(gesture.direction, gestureModifiers)
                is TerminalGestureEvent.ScrollRows -> scrollTerminalByRows(gesture.rowsDown, event)
                is TerminalGestureEvent.ZoomFont -> {
                    zoomed = true
                    adjustFontSize(gesture.scaleFactor)
                }
                TerminalGestureEvent.DoubleTap -> triggerTapAction(prefs.doubleTap)
                TerminalGestureEvent.TwoFingerTap -> triggerTapAction(prefs.twoFingerTap)
                TerminalGestureEvent.GestureEnded -> consumeArmedModifiers()
            }
        }
        if (zoomed) {
            val clamped = TerminalPrefs.clampFontSp(liveFontSp)
            if (clamped != prefs.fontSizeSp) updatePrefs(prefs.copy(fontSizeSp = clamped))
        }

        syncScrollIndicator()
        return result.claimed
    }

    private fun terminalLineHeightPx(): Float {
        val rows = terminal.mEmulator?.mRows?.coerceAtLeast(1) ?: 24
        val height = terminal.height.toFloat()
        return if (height > 0f) (height / rows).coerceAtLeast(12f) else 18f.dpf
    }

    private fun sendArrow(direction: TerminalArrow, keyMod: Int) {
        val session = terminal.currentSession ?: TerminalService.session.value ?: return
        if (terminal.mEmulator != null) {
            terminal.handleKeyCode(direction.keyCode, keyMod)
        } else {
            KeyHandler.getCode(direction.keyCode, keyMod, false, false)?.let { session.write(it) }
        }
        tickHaptic(HapticFeedbackConstants.CLOCK_TICK)
        showHud(TerminalModifierState.formatHud(keyMod, direction.glyph))
    }

    private fun triggerTapAction(action: TerminalTapAction) {
        when (action) {
            TerminalTapAction.TAB -> {
                val keyMod = modifiers.snapshotModifiers()
                val session = terminal.currentSession ?: TerminalService.session.value ?: return
                if (terminal.mEmulator != null) {
                    terminal.handleKeyCode(KeyEvent.KEYCODE_TAB, keyMod)
                } else {
                    session.write(if ((keyMod and KeyHandler.KEYMOD_SHIFT) != 0) "\u001b[Z" else "\t")
                }
                consumeArmedModifiers()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                showHud(if ((keyMod and KeyHandler.KEYMOD_SHIFT) != 0) "⇤ Shift+Tab" else action.badge)
            }
            TerminalTapAction.ESC -> {
                val session = terminal.currentSession ?: TerminalService.session.value ?: return
                if (terminal.mEmulator != null) terminal.handleKeyCode(KeyEvent.KEYCODE_ESCAPE, 0)
                else session.write("\u001b")
                consumeArmedModifiers()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                showHud(action.badge)
            }
            TerminalTapAction.ENTER -> {
                val keyMod = modifiers.snapshotModifiers()
                val session = terminal.currentSession ?: TerminalService.session.value ?: return
                if (terminal.mEmulator != null) terminal.handleKeyCode(KeyEvent.KEYCODE_ENTER, keyMod)
                else session.write("\r")
                consumeArmedModifiers()
                tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
                showHud(action.badge)
            }
            TerminalTapAction.PASTE -> pasteClipboard()
            TerminalTapAction.OFF -> Unit
        }
        terminal.requestFocus()
    }

    private fun scrollTerminalByRows(rowsDown: Int, event: MotionEvent) {
        val emulator = terminal.mEmulator ?: return
        val up = rowsDown < 0
        val count = abs(rowsDown).coerceAtMost(24)
        if (emulator.isMouseTrackingActive) {
            val coords = terminal.getColumnAndRow(event, false)
            val button = if (up) TerminalEmulator.MOUSE_WHEELUP_BUTTON else TerminalEmulator.MOUSE_WHEELDOWN_BUTTON
            repeat(count) {
                emulator.sendMouseEvent(button, coords[0] + 1, coords[1] + 1, true)
            }
        } else if (emulator.isAlternateBufferActive) {
            val keyCode = if (up) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
            repeat(count) { terminal.handleKeyCode(keyCode, 0) }
        } else {
            val minRow = -emulator.screen.activeTranscriptRows
            val nextTop = (terminal.topRow + rowsDown).coerceIn(minRow, 0)
            if (nextTop != terminal.topRow) {
                terminal.setTopRow(nextTop)
                terminal.invalidate()
            }
        }
        syncScrollIndicator()
    }

    private fun syncScrollIndicator() {
        val scrolledUp = terminal.mEmulator != null && !terminal.mEmulator.isAlternateBufferActive && terminal.topRow < 0
        jumpBottom.visibility = if (scrolledUp) View.VISIBLE else View.GONE
    }

    private fun adjustFontSize(scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
        val next = (liveFontSp * scaleFactor).coerceIn(TerminalPrefs.MIN_FONT_SP, TerminalPrefs.MAX_FONT_SP)
        liveFontSp = next
        val snapped = TerminalPrefs.clampFontSp(next)
        val px = (snapped * resources.displayMetrics.density).roundToInt().coerceAtLeast(8)
        terminal.setTextSize(px)
        val label = if (snapped % 1f == 0f) "${snapped.toInt()}sp" else "${snapped}sp"
        showHud("Font $label")
    }

    private fun setFontSize(sizeSp: Float) {
        val snapped = TerminalPrefs.clampFontSp(sizeSp)
        liveFontSp = snapped
        updatePrefs(prefs.copy(fontSizeSp = snapped))
        terminal.setTextSize((snapped * resources.displayMetrics.density).roundToInt().coerceAtLeast(8))
        val label = if (snapped % 1f == 0f) "${snapped.toInt()}sp" else "${snapped}sp"
        showHud("Font $label")
    }

    private fun pasteClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()
        if (TextUtils.isEmpty(text)) {
            showHud("Clipboard empty")
            return
        }
        val session = terminal.currentSession ?: TerminalService.session.value
        val emulator = terminal.mEmulator ?: session?.emulator
        if (emulator != null) {
            emulator.paste(text)
        } else {
            session?.write(text)
        }
        tickHaptic(HapticFeedbackConstants.KEYBOARD_TAP)
        showHud("⎘ Pasted")
    }

    private fun showSoftKeyboard() {
        terminal.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(terminal, 0)
    }

    private fun toggleSoftKeyboard() {
        val visible = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val imm = getSystemService(InputMethodManager::class.java) ?: return
        if (visible) {
            imm.hideSoftInputFromWindow(terminal.windowToken, 0)
        } else {
            terminal.requestFocus()
            imm.showSoftInput(terminal, 0)
        }
    }

    private fun showHud(text: String) {
        if (text.isEmpty()) return
        uiHandler.removeCallbacks(hideHud)
        hud.animate().cancel()
        hud.text = text
        hud.alpha = 1f
        hud.visibility = View.VISIBLE
        uiHandler.postDelayed(hideHud, 550L)
    }

    private fun tickHaptic(constant: Int) {
        if (!prefs.haptics) return
        root.performHapticFeedback(constant)
    }

    private fun showOptionsMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        fun item(label: String, action: () -> Unit) =
            menu.menu.add(label).setOnMenuItemClickListener { action(); true }

        item("Gestures & shortcuts") { showShortcutsDialog() }
        item("Swipe mode: ${prefs.swipeMode.label}") { toggleSwipeMode() }
        item("Double-tap: ${prefs.doubleTap.label}") {
            chooseTapAction("Double-tap gesture", prefs.doubleTap) { chosen ->
                updatePrefs(prefs.copy(doubleTap = chosen))
                showHud("Double-tap: ${chosen.label}")
            }
        }
        item("Two-finger tap: ${prefs.twoFingerTap.label}") {
            chooseTapAction("Two-finger tap gesture", prefs.twoFingerTap) { chosen ->
                updatePrefs(prefs.copy(twoFingerTap = chosen))
                showHud("2-finger tap: ${chosen.label}")
            }
        }
        item("Invert vertical arrows") {
            updatePrefs(prefs.copy(invertVerticalArrows = !prefs.invertVerticalArrows))
            showHud(if (prefs.invertVerticalArrows) "Vertical arrows inverted" else "Direct vertical arrows")
        }.apply {
            isCheckable = true
            isChecked = prefs.invertVerticalArrows
        }
        item("Extra keys: ${prefs.barRows.label}") {
            val options = TerminalBarRows.entries
            AlertDialog.Builder(this)
                .setTitle("Extra keys bar")
                .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(prefs.barRows)) { dialog, which ->
                    updatePrefs(prefs.copy(barRows = options[which]))
                    rebuildExtraKeys()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        item("Haptic feedback") {
            updatePrefs(prefs.copy(haptics = !prefs.haptics))
        }.apply {
            isCheckable = true
            isChecked = prefs.haptics
        }
        item("Larger text (${prefs.fontSizeSp.toInt()}sp)") { setFontSize(prefs.fontSizeSp + 1f) }
        item("Smaller text (${prefs.fontSizeSp.toInt()}sp)") { setFontSize(prefs.fontSizeSp - 1f) }
        if (prefs.fontSizeSp != TerminalPrefs.DEFAULT_FONT_SP) {
            item("Reset text size (${TerminalPrefs.DEFAULT_FONT_SP.toInt()}sp)") {
                setFontSize(TerminalPrefs.DEFAULT_FONT_SP)
            }
        }
        item("Clear screen (Ctrl+L)") {
            executeKeyAction(TerminalKeyAction.ControlChar('l'), "^L")
        }
        item("Reset terminal") {
            terminal.currentSession?.reset()
            terminal.setTerminalCursorBlinkerState(true, true)
            showHud("Terminal reset")
        }
        item("Restart shell") {
            AlertDialog.Builder(this)
                .setTitle("Restart shell?")
                .setMessage("Ends the running shell session and starts a fresh one.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restart") { _, _ ->
                    TerminalService.stop(applicationContext)
                    uiHandler.postDelayed({ launchShell() }, 250L)
                }
                .show()
        }
        menu.show()
    }

    private fun chooseTapAction(title: String, current: TerminalTapAction, onChoose: (TerminalTapAction) -> Unit) {
        val options = TerminalTapAction.entries
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(current)) { dialog, which ->
                onChoose(options[which])
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showShortcutsDialog() {
        val guide = buildString {
            appendLine("Canvas gestures")
            appendLine("• Swipe ← / → : Left / Right arrow (scrub continuously)")
            appendLine("• Swipe ↑ / ↓ : Up / Down arrow (in Arrows mode)")
            appendLine("• Double-tap  : ${prefs.doubleTap.label} (Shift + double-tap = Shift+Tab)")
            appendLine("• 2-finger drag: Scroll output history (or ↑/↓ in Scroll mode)")
            appendLine("• 2-finger tap : ${prefs.twoFingerTap.label}")
            appendLine("• Pinch       : Resize terminal text")
            appendLine("• Long-press  : Select & copy text")
            appendLine()
            appendLine("Bottom extra-keys bar")
            appendLine("• Swipe up on any key with a corner hint to send its alternate (Home, End, PgUp, PgDn, ⇤, ^C, ^D, ^L, \\, _, &, `).")
            appendLine("• Tap Ctrl / Alt / Shift for one-shot; double-tap or hold to lock (works with swipe arrows too!).")
            appendLine("• Drag ✛ in any direction as a 4-way thumb trackpad; tap ✛ to toggle Arrows / Scroll.")
        }.trimEnd()

        AlertDialog.Builder(this)
            .setTitle("Terminal gestures & shortcuts")
            .setMessage(guide)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun updatePrefs(next: TerminalPrefs) {
        prefs = next
        getSharedPreferences(TerminalPrefs.PREFS_NAME, MODE_PRIVATE).edit {
            for ((k, v) in next.values()) {
                when (v) {
                    is Float -> putFloat(k, v)
                    is Boolean -> putBoolean(k, v)
                    is String -> putString(k, v)
                }
            }
        }
    }

    private fun resolvePalette(): TerminalPalette {
        val theme = if (BuildConfig.HOME_ENABLED) {
            HomeAppearance.read(getSharedPreferences("home", MODE_PRIVATE).all)
                .palette(resources.configuration.isNightModeActive)
        } else {
            HomeAppearance.themes.first()
        }
        return TerminalPalette.from(theme)
    }

    private fun applyColorScheme(colors: TerminalPalette) {
        TerminalColors.COLOR_SCHEME.updateWith(colors.toColorSchemeProperties())
    }

    private fun buildTouchStateMachine(): TerminalTouchStateMachine {
        val vc = ViewConfiguration.get(this)
        return TerminalTouchStateMachine(
            touchSlopPx = vc.scaledTouchSlop.toFloat().coerceAtLeast(8f.dpf),
            doubleTapSlopPx = vc.scaledDoubleTapSlop.toFloat().coerceAtLeast(36f.dpf),
            arrowStepPx = 28f.dpf,
            pinchSlopPx = 24f.dpf,
            doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong().coerceIn(220L, 400L),
        )
    }

    private fun applyChromeTheme(colors: TerminalPalette, rebuildKeys: Boolean = true) {
        root.setBackgroundColor(colors.background)
        window.decorView.setBackgroundColor(colors.background)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = colors.isLight
            isAppearanceLightNavigationBars = colors.isLight
        }
        topBar.setBackgroundColor(colors.barBackground)
        topDivider.setBackgroundColor(colors.barBorder)
        bottomDivider.setBackgroundColor(colors.barBorder)
        extraKeysContainer.setBackgroundColor(colors.barBackground)
        for (button in topButtons) {
            button.setTextColor(colors.keyText)
        }
        notice.setTextColor(colors.hudText)
        notice.background = borderedBox(colors.hudBackground, colors.barBorder, 6f.dpf)
        hud.setTextColor(colors.hudText)
        hud.background = borderedBox(colors.hudBackground, homeAlpha(colors.accent, 180), 6f.dpf)
        jumpBottom.setTextColor(colors.accentText)
        jumpBottom.background = borderedBox(colors.accent, colors.accent, 6f.dpf)
        updateSwipeChip()
        if (rebuildKeys) rebuildExtraKeys()
    }

    private fun borderedBox(fill: Int, stroke: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusPx
            if (stroke != Color.TRANSPARENT) setStroke(1.dp.coerceAtLeast(1), stroke)
        }

    private fun stopActiveKeyTimers() {
        activeRepeat?.let { uiHandler.removeCallbacks(it) }
        activeRepeat = null
        activeLongPress?.let { uiHandler.removeCallbacks(it) }
        activeLongPress = null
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
        val updated = resolvePalette()
        if (updated != palette) {
            palette = updated
            applyColorScheme(palette)
            applyChromeTheme(palette)
        }
        TerminalService.view = WeakReference(terminal)
        terminal.mEmulator?.mColors?.reset()
        terminal.setTerminalCursorBlinkerRate(600)
        terminal.setTerminalCursorBlinkerState(true, true)
        terminal.onScreenUpdated()
        syncScrollIndicator()
    }

    override fun onPause() {
        stopActiveKeyTimers()
        gestures.reset()
        terminal.setTerminalCursorBlinkerState(false, false)
        super.onPause()
    }

    override fun onContextMenuClosed(menu: Menu) {
        terminal.onContextMenuClosed(menu)
        super.onContextMenuClosed(menu)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        gestures = buildTouchStateMachine()
        val updated = resolvePalette()
        if (updated != palette) {
            palette = updated
            applyColorScheme(palette)
            applyChromeTheme(palette, rebuildKeys = true)
            terminal.mEmulator?.mColors?.reset()
        } else {
            updateSwipeChip()
            rebuildExtraKeys()
        }
        terminal.setTextSize((prefs.fontSizeSp * resources.displayMetrics.density).roundToInt().coerceAtLeast(8))
        terminal.invalidate()
    }

    override fun onDestroy() {
        stopActiveKeyTimers()
        uiHandler.removeCallbacks(hideHud)
        terminal.viewTreeObserver.removeOnPreDrawListener(preDrawScrollSync)
        if (TerminalService.view.get() === terminal) TerminalService.view.clear()
        super.onDestroy()
    }
}
