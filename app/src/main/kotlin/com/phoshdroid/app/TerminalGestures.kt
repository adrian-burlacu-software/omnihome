package com.phoshdroid.app

import android.view.KeyEvent
import com.termux.terminal.KeyHandler
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Controls how single-finger vertical drags behave on the terminal canvas. */
internal enum class TerminalSwipeMode(val label: String, val badge: String) {
    ARROWS("Arrows", "✛"),
    SCROLL("Scroll", "↕"),
}

/** Configurable quick action triggered by double-tap or two-finger tap on the terminal. */
internal enum class TerminalTapAction(val label: String, val badge: String) {
    TAB("Tab", "⇥ Tab"),
    ESC("Esc", "⎋ Esc"),
    ENTER("Enter", "↵ Enter"),
    PASTE("Paste", "⎘ Paste"),
    OFF("Off", ""),
}

/** Height / visibility preset for the bottom thumb extra-keys bar. */
internal enum class TerminalBarRows(val label: String, val rows: Int) {
    TWO("2 rows", 2),
    ONE("1 row", 1),
    HIDDEN("Hidden", 0),
}

internal data class TerminalPrefs(
    val fontSizeSp: Float = DEFAULT_FONT_SP,
    val swipeMode: TerminalSwipeMode = TerminalSwipeMode.ARROWS,
    val invertVerticalArrows: Boolean = false,
    val doubleTap: TerminalTapAction = TerminalTapAction.TAB,
    val twoFingerTap: TerminalTapAction = TerminalTapAction.ESC,
    val barRows: TerminalBarRows = TerminalBarRows.TWO,
    val haptics: Boolean = true,
) {
    fun values(): Map<String, Any> = mapOf(
        "fontSizeSp" to fontSizeSp.coerceIn(MIN_FONT_SP, MAX_FONT_SP),
        "swipeMode" to swipeMode.name,
        "invertVerticalArrows" to invertVerticalArrows,
        "doubleTap" to doubleTap.name,
        "twoFingerTap" to twoFingerTap.name,
        "barRows" to barRows.name,
        "haptics" to haptics,
    )

    companion object {
        const val PREFS_NAME = "workspace_terminal"
        const val MIN_FONT_SP = 8f
        const val MAX_FONT_SP = 28f
        const val DEFAULT_FONT_SP = 13f

        fun clampFontSp(sizeSp: Float): Float =
            ((sizeSp.coerceIn(MIN_FONT_SP, MAX_FONT_SP) * 2f).roundToInt() / 2f)

        fun read(values: Map<String, *>): TerminalPrefs {
            val rawFont = when (val v = values["fontSizeSp"]) {
                is Float -> v
                is Int -> v.toFloat()
                is Double -> v.toFloat()
                else -> DEFAULT_FONT_SP
            }
            return TerminalPrefs(
                fontSizeSp = clampFontSp(rawFont),
                swipeMode = TerminalSwipeMode.entries.firstOrNull { it.name == values["swipeMode"] }
                    ?: TerminalSwipeMode.ARROWS,
                invertVerticalArrows = values["invertVerticalArrows"] as? Boolean ?: false,
                doubleTap = TerminalTapAction.entries.firstOrNull { it.name == values["doubleTap"] }
                    ?: TerminalTapAction.TAB,
                twoFingerTap = TerminalTapAction.entries.firstOrNull { it.name == values["twoFingerTap"] }
                    ?: TerminalTapAction.ESC,
                barRows = TerminalBarRows.entries.firstOrNull { it.name == values["barRows"] }
                    ?: TerminalBarRows.TWO,
                haptics = values["haptics"] as? Boolean ?: true,
            )
        }
    }
}

internal enum class ModifierKey(val label: String) {
    CTRL("Ctrl"),
    ALT("Alt"),
    SHIFT("Shift"),
}

internal enum class ModifierLatch { OFF, ARMED, LOCKED }

/**
 * Sticky (one-shot) and locked modifier state for Ctrl / Alt / Shift extra keys.
 * Tapping arms one-shot; double-tapping or long-pressing locks until tapped again.
 */
internal class TerminalModifierState(
    private val doubleTapLockMs: Long = 350L,
) {
    private val states = mutableMapOf(
        ModifierKey.CTRL to ModifierLatch.OFF,
        ModifierKey.ALT to ModifierLatch.OFF,
        ModifierKey.SHIFT to ModifierLatch.OFF,
    )
    private val lastArmedAt = mutableMapOf<ModifierKey, Long>()

    fun state(key: ModifierKey): ModifierLatch = states.getValue(key)

    fun isActive(key: ModifierKey): Boolean = states.getValue(key) != ModifierLatch.OFF

    fun tap(key: ModifierKey, nowMs: Long): ModifierLatch {
        val current = states.getValue(key)
        val next = when (current) {
            ModifierLatch.OFF -> {
                lastArmedAt[key] = nowMs
                ModifierLatch.ARMED
            }
            ModifierLatch.ARMED -> {
                val previous = lastArmedAt[key] ?: -1L
                lastArmedAt.remove(key)
                if (previous >= 0L && nowMs - previous in 0L..doubleTapLockMs) {
                    ModifierLatch.LOCKED
                } else {
                    ModifierLatch.OFF
                }
            }
            ModifierLatch.LOCKED -> {
                lastArmedAt.remove(key)
                ModifierLatch.OFF
            }
        }
        states[key] = next
        return next
    }

    fun longPress(key: ModifierKey): ModifierLatch {
        lastArmedAt.remove(key)
        val next = if (states.getValue(key) == ModifierLatch.LOCKED) ModifierLatch.OFF else ModifierLatch.LOCKED
        states[key] = next
        return next
    }

    /** Reads a modifier for a single key event, clearing ARMED state while keeping LOCKED. */
    fun consume(key: ModifierKey): Boolean {
        val current = states.getValue(key)
        if (current == ModifierLatch.ARMED) {
            states[key] = ModifierLatch.OFF
            lastArmedAt.remove(key)
        }
        return current != ModifierLatch.OFF
    }

    /** Returns KeyHandler.KEYMOD_* bitmask for current active modifiers without clearing them. */
    fun snapshotModifiers(): Int {
        var mod = 0
        if (isActive(ModifierKey.CTRL)) mod = mod or KeyHandler.KEYMOD_CTRL
        if (isActive(ModifierKey.ALT)) mod = mod or KeyHandler.KEYMOD_ALT
        if (isActive(ModifierKey.SHIFT)) mod = mod or KeyHandler.KEYMOD_SHIFT
        return mod
    }

    /** Consumes all ARMED (non-locked) modifiers after a key press or completed swipe gesture. */
    fun consumeArmedAll(): Boolean {
        var changed = false
        for (key in ModifierKey.entries) {
            if (states.getValue(key) == ModifierLatch.ARMED) {
                states[key] = ModifierLatch.OFF
                lastArmedAt.remove(key)
                changed = true
            }
        }
        return changed
    }

    fun clearAll() {
        for (key in ModifierKey.entries) states[key] = ModifierLatch.OFF
        lastArmedAt.clear()
    }

    companion object {
        fun formatHud(keyMod: Int, target: String): String {
            if (keyMod == 0) return target
            val parts = mutableListOf<String>()
            if ((keyMod and KeyHandler.KEYMOD_CTRL) != 0) parts += "Ctrl"
            if ((keyMod and KeyHandler.KEYMOD_ALT) != 0) parts += "Alt"
            if ((keyMod and KeyHandler.KEYMOD_SHIFT) != 0) parts += "Shift"
            parts += target
            return parts.joinToString("+")
        }
    }
}

internal enum class TerminalArrow(val keyCode: Int, val glyph: String) {
    UP(KeyEvent.KEYCODE_DPAD_UP, "↑"),
    DOWN(KeyEvent.KEYCODE_DPAD_DOWN, "↓"),
    LEFT(KeyEvent.KEYCODE_DPAD_LEFT, "←"),
    RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT, "→"),
}

internal sealed interface TerminalKeyAction {
    data class Code(
        val keyCode: Int,
        val shift: Boolean = false,
        val ctrl: Boolean = false,
        val alt: Boolean = false,
    ) : TerminalKeyAction

    data class Text(val value: String) : TerminalKeyAction
    data class ControlChar(val letter: Char) : TerminalKeyAction {
        val codePoint: Int get() = letter.lowercaseChar().code - 'a'.code + 1
    }

    data class Modifier(val key: ModifierKey) : TerminalKeyAction
    data object Trackpad : TerminalKeyAction
}

internal data class TerminalKeySpec(
    val label: String,
    val action: TerminalKeyAction,
    val description: String,
    val altLabel: String? = null,
    val altAction: TerminalKeyAction? = null,
    val repeatable: Boolean = false,
)

internal object TerminalExtraKeysSpec {
    val primaryRow: List<TerminalKeySpec> = listOf(
        TerminalKeySpec("Esc", TerminalKeyAction.Code(KeyEvent.KEYCODE_ESCAPE), "Escape", "~", TerminalKeyAction.Text("~")),
        TerminalKeySpec("Tab", TerminalKeyAction.Code(KeyEvent.KEYCODE_TAB), "Tab", "⇤", TerminalKeyAction.Code(KeyEvent.KEYCODE_TAB, shift = true)),
        TerminalKeySpec("Ctrl", TerminalKeyAction.Modifier(ModifierKey.CTRL), "Control modifier", "^C", TerminalKeyAction.ControlChar('c')),
        TerminalKeySpec("Alt", TerminalKeyAction.Modifier(ModifierKey.ALT), "Alt modifier", "^D", TerminalKeyAction.ControlChar('d')),
        TerminalKeySpec("←", TerminalKeyAction.Code(KeyEvent.KEYCODE_DPAD_LEFT), "Left arrow", "Home", TerminalKeyAction.Code(KeyEvent.KEYCODE_MOVE_HOME), repeatable = true),
        TerminalKeySpec("↓", TerminalKeyAction.Code(KeyEvent.KEYCODE_DPAD_DOWN), "Down arrow", "PgDn", TerminalKeyAction.Code(KeyEvent.KEYCODE_PAGE_DOWN), repeatable = true),
        TerminalKeySpec("↑", TerminalKeyAction.Code(KeyEvent.KEYCODE_DPAD_UP), "Up arrow", "PgUp", TerminalKeyAction.Code(KeyEvent.KEYCODE_PAGE_UP), repeatable = true),
        TerminalKeySpec("→", TerminalKeyAction.Code(KeyEvent.KEYCODE_DPAD_RIGHT), "Right arrow", "End", TerminalKeyAction.Code(KeyEvent.KEYCODE_MOVE_END), repeatable = true),
    )

    val secondaryRow: List<TerminalKeySpec> = listOf(
        TerminalKeySpec("^C", TerminalKeyAction.ControlChar('c'), "Interrupt (Ctrl+C)", "^Z", TerminalKeyAction.ControlChar('z')),
        TerminalKeySpec("^R", TerminalKeyAction.ControlChar('r'), "History search (Ctrl+R)", "^L", TerminalKeyAction.ControlChar('l')),
        TerminalKeySpec("Shift", TerminalKeyAction.Modifier(ModifierKey.SHIFT), "Shift modifier", "^A", TerminalKeyAction.ControlChar('a')),
        TerminalKeySpec("/", TerminalKeyAction.Text("/"), "Slash", "\\", TerminalKeyAction.Text("\\")),
        TerminalKeySpec("-", TerminalKeyAction.Text("-"), "Dash", "_", TerminalKeyAction.Text("_")),
        TerminalKeySpec("|", TerminalKeyAction.Text("|"), "Pipe", "&", TerminalKeyAction.Text("&")),
        TerminalKeySpec("~", TerminalKeyAction.Text("~"), "Tilde", "`", TerminalKeyAction.Text("`")),
        TerminalKeySpec("✛", TerminalKeyAction.Trackpad, "Arrow trackpad; tap toggles swipe mode"),
    )

    fun rows(mode: TerminalBarRows): List<List<TerminalKeySpec>> = when (mode) {
        TerminalBarRows.TWO -> listOf(primaryRow, secondaryRow)
        TerminalBarRows.ONE -> listOf(primaryRow)
        TerminalBarRows.HIDDEN -> emptyList()
    }
}

internal sealed interface TerminalGestureEvent {
    data class Arrow(val direction: TerminalArrow) : TerminalGestureEvent
    data class ScrollRows(val rowsDown: Int) : TerminalGestureEvent
    data class ZoomFont(val scaleFactor: Float) : TerminalGestureEvent
    data object DoubleTap : TerminalGestureEvent
    data object TwoFingerTap : TerminalGestureEvent
    data object GestureEnded : TerminalGestureEvent
}

internal data class TerminalTouchResult(
    val claimed: Boolean,
    val cancelTerminal: Boolean = false,
    val events: List<TerminalGestureEvent> = emptyList(),
)

/**
 * Pure touch gesture recognizer layered in front of TerminalView.
 *
 * - 1-finger horizontal swipe: continuous stepped Left / Right arrows (always active).
 * - 1-finger vertical swipe: Up / Down arrows in ARROWS mode when at the bottom of scrollback;
 *   delegates to native TerminalView scrollback when in SCROLL mode or viewing history.
 * - Double-tap: configurable quick action (default Tab).
 * - 2-finger vertical drag: smooth transcript scroll in ARROWS mode, or Up / Down arrows in SCROLL mode.
 * - 2-finger pinch: font size zoom.
 * - 2-finger tap: configurable quick action (default Esc).
 * - Text selection and mouse input are never intercepted.
 */
internal class TerminalTouchStateMachine(
    private val touchSlopPx: Float,
    private val doubleTapSlopPx: Float,
    private val arrowStepPx: Float,
    private val pinchSlopPx: Float,
    private val doubleTapTimeoutMs: Long = 300L,
    private val twoFingerTapTimeoutMs: Long = 280L,
) {
    private enum class State {
        IDLE,
        POSSIBLE_SINGLE,
        ARROW_SWIPE,
        DELEGATED,
        TWO_FINGER_UNDECIDED,
        TWO_FINGER_PINCH,
        TWO_FINGER_SCROLL,
        IGNORE_UNTIL_UP,
    }

    private enum class Axis { HORIZONTAL, VERTICAL }

    private var state = State.IDLE
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var potentialDoubleTap = false
    private var lastTapUpTimeMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    private var lockedAxis = Axis.HORIZONTAL
    private var anchorX = 0f
    private var anchorY = 0f
    private var stepsEmitted = 0

    private var twoFingerDownTimeMs = 0L
    private var twoFingerSpan0 = 0f
    private var twoFingerMidY0 = 0f
    private var lastSpan = 0f
    private var lastMidY = 0f
    private var scrollRemainderPx = 0f
    private var twoFingerArrowAnchorY = 0f
    private var twoFingerArrowSteps = 0

    fun reset() {
        state = State.IDLE
        potentialDoubleTap = false
        lastTapUpTimeMs = 0L
        stepsEmitted = 0
        scrollRemainderPx = 0f
        twoFingerArrowSteps = 0
    }

    fun onDown(
        x: Float,
        y: Float,
        timeMs: Long,
        selectingText: Boolean,
        doubleTapEnabled: Boolean,
    ): TerminalTouchResult {
        if (selectingText) {
            state = State.DELEGATED
            potentialDoubleTap = false
            lastTapUpTimeMs = 0L
            return TerminalTouchResult(claimed = false)
        }
        potentialDoubleTap = doubleTapEnabled &&
            lastTapUpTimeMs > 0L &&
            (timeMs - lastTapUpTimeMs) in 0L..doubleTapTimeoutMs &&
            hypot(x - lastTapX, y - lastTapY) <= doubleTapSlopPx
        downX = x
        downY = y
        downTimeMs = timeMs
        state = State.POSSIBLE_SINGLE
        return TerminalTouchResult(claimed = false)
    }

    fun onPointerDown(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        timeMs: Long,
        selectingText: Boolean,
    ): TerminalTouchResult {
        if (selectingText) {
            state = State.DELEGATED
            return TerminalTouchResult(claimed = false)
        }
        val wasArrowSwipe = state == State.ARROW_SWIPE
        val needsCancel = state == State.POSSIBLE_SINGLE || state == State.DELEGATED
        lastTapUpTimeMs = 0L
        potentialDoubleTap = false
        state = State.TWO_FINGER_UNDECIDED
        twoFingerDownTimeMs = timeMs
        twoFingerSpan0 = hypot(x1 - x0, y1 - y0)
        twoFingerMidY0 = (y0 + y1) / 2f
        lastSpan = twoFingerSpan0.coerceAtLeast(1f)
        lastMidY = twoFingerMidY0
        scrollRemainderPx = 0f
        twoFingerArrowAnchorY = twoFingerMidY0
        twoFingerArrowSteps = 0
        val events = if (wasArrowSwipe) listOf(TerminalGestureEvent.GestureEnded) else emptyList()
        return TerminalTouchResult(claimed = true, cancelTerminal = needsCancel, events = events)
    }

    fun onMoveSingle(
        x: Float,
        y: Float,
        swipeMode: TerminalSwipeMode,
        invertVertical: Boolean,
        topRow: Int,
        selectingText: Boolean,
    ): TerminalTouchResult {
        if (selectingText && state != State.ARROW_SWIPE) {
            state = State.DELEGATED
            return TerminalTouchResult(claimed = false)
        }
        return when (state) {
            State.POSSIBLE_SINGLE -> {
                val dx = x - downX
                val dy = y - downY
                if (hypot(dx, dy) < touchSlopPx) {
                    return TerminalTouchResult(claimed = false)
                }
                potentialDoubleTap = false
                lastTapUpTimeMs = 0L
                val horizontal = abs(dx) >= abs(dy)
                val claimArrows = topRow == 0 && (horizontal || swipeMode == TerminalSwipeMode.ARROWS)
                if (!claimArrows) {
                    state = State.DELEGATED
                    return TerminalTouchResult(claimed = false)
                }
                state = State.ARROW_SWIPE
                lockedAxis = if (horizontal) Axis.HORIZONTAL else Axis.VERTICAL
                anchorX = downX
                anchorY = downY
                stepsEmitted = 0
                val events = mutableListOf<TerminalGestureEvent>()
                advanceArrowSteps(x, y, swipeMode, invertVertical, topRow, events)
                TerminalTouchResult(claimed = true, cancelTerminal = true, events = events)
            }
            State.ARROW_SWIPE -> {
                val events = mutableListOf<TerminalGestureEvent>()
                advanceArrowSteps(x, y, swipeMode, invertVertical, topRow, events)
                TerminalTouchResult(claimed = true, cancelTerminal = false, events = events)
            }
            State.IGNORE_UNTIL_UP -> TerminalTouchResult(claimed = true)
            else -> TerminalTouchResult(claimed = false)
        }
    }

    fun onMoveTwo(
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        swipeMode: TerminalSwipeMode,
        invertVertical: Boolean,
        lineHeightPx: Float,
    ): TerminalTouchResult {
        val span = hypot(x1 - x0, y1 - y0)
        val midY = (y0 + y1) / 2f
        val events = mutableListOf<TerminalGestureEvent>()
        when (state) {
            State.TWO_FINGER_UNDECIDED -> {
                val dSpan = span - twoFingerSpan0
                val dMidY = midY - twoFingerMidY0
                if (abs(dSpan) >= pinchSlopPx && abs(dSpan) > abs(dMidY) * 0.9f) {
                    state = State.TWO_FINGER_PINCH
                    val prev = twoFingerSpan0.coerceAtLeast(1f)
                    if (span > 1f) {
                        events += TerminalGestureEvent.ZoomFont(span / prev)
                        lastSpan = span
                    }
                } else if (abs(dMidY) >= touchSlopPx) {
                    state = State.TWO_FINGER_SCROLL
                    lastMidY = twoFingerMidY0
                    twoFingerArrowAnchorY = twoFingerMidY0
                    scrollRemainderPx = 0f
                    twoFingerArrowSteps = 0
                    processTwoFingerVertical(midY, swipeMode, invertVertical, lineHeightPx, events)
                }
            }
            State.TWO_FINGER_PINCH -> {
                if (span > 1f && lastSpan > 1f) {
                    events += TerminalGestureEvent.ZoomFont(span / lastSpan)
                    lastSpan = span
                }
            }
            State.TWO_FINGER_SCROLL -> {
                processTwoFingerVertical(midY, swipeMode, invertVertical, lineHeightPx, events)
            }
            else -> Unit
        }
        return TerminalTouchResult(claimed = true, events = events)
    }

    fun onPointerUp(
        timeMs: Long,
        swipeMode: TerminalSwipeMode,
        invertVertical: Boolean,
        twoFingerTapEnabled: Boolean,
    ): TerminalTouchResult {
        val events = mutableListOf<TerminalGestureEvent>()
        when (state) {
            State.TWO_FINGER_UNDECIDED -> {
                if (twoFingerTapEnabled && (timeMs - twoFingerDownTimeMs) in 0L..twoFingerTapTimeoutMs) {
                    events += TerminalGestureEvent.TwoFingerTap
                }
                state = State.IGNORE_UNTIL_UP
                return TerminalTouchResult(claimed = true, events = events)
            }
            State.TWO_FINGER_PINCH -> {
                state = State.IGNORE_UNTIL_UP
                return TerminalTouchResult(claimed = true)
            }
            State.TWO_FINGER_SCROLL -> {
                if (swipeMode == TerminalSwipeMode.SCROLL) {
                    if (twoFingerArrowSteps == 0) {
                        val dy = lastMidY - twoFingerMidY0
                        if (abs(dy) >= touchSlopPx) {
                            events += TerminalGestureEvent.Arrow(verticalArrow(dy, invertVertical))
                        }
                    }
                    events += TerminalGestureEvent.GestureEnded
                }
                state = State.IGNORE_UNTIL_UP
                return TerminalTouchResult(claimed = true, events = events)
            }
            State.IGNORE_UNTIL_UP -> return TerminalTouchResult(claimed = true)
            else -> return TerminalTouchResult(claimed = false)
        }
    }

    fun onUp(
        x: Float,
        y: Float,
        timeMs: Long,
        invertVertical: Boolean,
        selectingText: Boolean,
    ): TerminalTouchResult {
        val current = state
        state = State.IDLE
        return when (current) {
            State.POSSIBLE_SINGLE -> {
                val quick = (timeMs - downTimeMs) in 0L..doubleTapTimeoutMs
                val steady = hypot(x - downX, y - downY) <= touchSlopPx
                if (!selectingText && potentialDoubleTap && quick && steady) {
                    potentialDoubleTap = false
                    lastTapUpTimeMs = 0L
                    TerminalTouchResult(
                        claimed = true,
                        cancelTerminal = true,
                        events = listOf(TerminalGestureEvent.DoubleTap),
                    )
                } else {
                    potentialDoubleTap = false
                    if (!selectingText && quick && steady) {
                        lastTapUpTimeMs = timeMs
                        lastTapX = x
                        lastTapY = y
                    } else {
                        lastTapUpTimeMs = 0L
                    }
                    TerminalTouchResult(claimed = false)
                }
            }
            State.ARROW_SWIPE -> {
                val events = mutableListOf<TerminalGestureEvent>()
                if (stepsEmitted == 0) {
                    val dx = x - downX
                    val dy = y - downY
                    val arrow = if (lockedAxis == Axis.HORIZONTAL) {
                        if (dx >= 0f) TerminalArrow.RIGHT else TerminalArrow.LEFT
                    } else {
                        verticalArrow(dy, invertVertical)
                    }
                    events += TerminalGestureEvent.Arrow(arrow)
                }
                events += TerminalGestureEvent.GestureEnded
                TerminalTouchResult(claimed = true, events = events)
            }
            State.IGNORE_UNTIL_UP -> TerminalTouchResult(claimed = true)
            else -> TerminalTouchResult(claimed = false)
        }
    }

    fun onCancel(): TerminalTouchResult {
        val wasArrowSwipe = state == State.ARROW_SWIPE
        val wasClaimed = wasArrowSwipe || state == State.TWO_FINGER_UNDECIDED ||
            state == State.TWO_FINGER_PINCH || state == State.TWO_FINGER_SCROLL ||
            state == State.IGNORE_UNTIL_UP
        state = State.IDLE
        potentialDoubleTap = false
        val events = if (wasArrowSwipe) listOf(TerminalGestureEvent.GestureEnded) else emptyList()
        return TerminalTouchResult(claimed = wasClaimed, events = events)
    }

    private fun advanceArrowSteps(
        x: Float,
        y: Float,
        swipeMode: TerminalSwipeMode,
        invertVertical: Boolean,
        topRow: Int,
        out: MutableList<TerminalGestureEvent>,
    ) {
        val dx = x - anchorX
        val dy = y - anchorY
        val switchThreshold = arrowStepPx * 1.6f
        if (lockedAxis == Axis.HORIZONTAL &&
            swipeMode == TerminalSwipeMode.ARROWS &&
            topRow == 0 &&
            abs(dy) >= switchThreshold &&
            abs(dy) > abs(dx) * 1.4f
        ) {
            lockedAxis = Axis.VERTICAL
            anchorX = x
        } else if (lockedAxis == Axis.VERTICAL &&
            abs(dx) >= switchThreshold &&
            abs(dx) > abs(dy) * 1.4f
        ) {
            lockedAxis = Axis.HORIZONTAL
            anchorY = y
        }

        if (lockedAxis == Axis.HORIZONTAL) {
            while (x - anchorX >= arrowStepPx) {
                anchorX += arrowStepPx
                anchorY = y
                out += TerminalGestureEvent.Arrow(TerminalArrow.RIGHT)
                stepsEmitted++
            }
            while (x - anchorX <= -arrowStepPx) {
                anchorX -= arrowStepPx
                anchorY = y
                out += TerminalGestureEvent.Arrow(TerminalArrow.LEFT)
                stepsEmitted++
            }
        } else {
            while (y - anchorY <= -arrowStepPx) {
                anchorY -= arrowStepPx
                anchorX = x
                out += TerminalGestureEvent.Arrow(verticalArrow(-1f, invertVertical))
                stepsEmitted++
            }
            while (y - anchorY >= arrowStepPx) {
                anchorY += arrowStepPx
                anchorX = x
                out += TerminalGestureEvent.Arrow(verticalArrow(1f, invertVertical))
                stepsEmitted++
            }
        }
    }

    private fun processTwoFingerVertical(
        midY: Float,
        swipeMode: TerminalSwipeMode,
        invertVertical: Boolean,
        lineHeightPx: Float,
        out: MutableList<TerminalGestureEvent>,
    ) {
        if (swipeMode == TerminalSwipeMode.ARROWS) {
            val deltaPx = lastMidY - midY
            lastMidY = midY
            scrollRemainderPx += deltaPx
            val linePx = lineHeightPx.coerceAtLeast(8f)
            val rows = (scrollRemainderPx / linePx).toInt()
            if (rows != 0) {
                scrollRemainderPx -= rows * linePx
                out += TerminalGestureEvent.ScrollRows(rows)
            }
        } else {
            lastMidY = midY
            while (midY - twoFingerArrowAnchorY <= -arrowStepPx) {
                twoFingerArrowAnchorY -= arrowStepPx
                out += TerminalGestureEvent.Arrow(verticalArrow(-1f, invertVertical))
                twoFingerArrowSteps++
            }
            while (midY - twoFingerArrowAnchorY >= arrowStepPx) {
                twoFingerArrowAnchorY += arrowStepPx
                out += TerminalGestureEvent.Arrow(verticalArrow(1f, invertVertical))
                twoFingerArrowSteps++
            }
        }
    }

    private fun verticalArrow(dy: Float, invert: Boolean): TerminalArrow {
        val up = if (invert) dy > 0f else dy < 0f
        return if (up) TerminalArrow.UP else TerminalArrow.DOWN
    }
}

/**
 * Pure state machine for the thumb-reachable ✛ trackpad key on the bottom extra-keys bar.
 * Dragging in any direction scrubs Left / Right / Up / Down arrow keys; a tap toggles canvas swipe mode.
 */
internal class ThumbTrackpadStateMachine(
    private val touchSlopPx: Float,
    private val stepPx: Float,
) {
    private var downX = 0f
    private var downY = 0f
    private var anchorX = 0f
    private var anchorY = 0f
    private var dragged = false
    private var stepsEmitted = 0

    fun onDown(x: Float, y: Float) {
        downX = x
        downY = y
        anchorX = x
        anchorY = y
        dragged = false
        stepsEmitted = 0
    }

    fun onMove(x: Float, y: Float, invertVertical: Boolean = false): List<TerminalArrow> {
        if (!dragged) {
            if (hypot(x - downX, y - downY) < touchSlopPx) return emptyList()
            dragged = true
        }
        val out = mutableListOf<TerminalArrow>()
        while (x - anchorX >= stepPx) {
            anchorX += stepPx
            anchorY = y
            out += TerminalArrow.RIGHT
            stepsEmitted++
        }
        while (x - anchorX <= -stepPx) {
            anchorX -= stepPx
            anchorY = y
            out += TerminalArrow.LEFT
            stepsEmitted++
        }
        while (y - anchorY <= -stepPx) {
            anchorY -= stepPx
            anchorX = x
            out += if (invertVertical) TerminalArrow.DOWN else TerminalArrow.UP
            stepsEmitted++
        }
        while (y - anchorY >= stepPx) {
            anchorY += stepPx
            anchorX = x
            out += if (invertVertical) TerminalArrow.UP else TerminalArrow.DOWN
            stepsEmitted++
        }
        return out
    }

    data class UpResult(val wasTap: Boolean, val finalArrow: TerminalArrow? = null)

    fun onUp(x: Float, y: Float, invertVertical: Boolean = false): UpResult {
        if (!dragged) return UpResult(wasTap = true)
        if (stepsEmitted == 0) {
            val dx = x - downX
            val dy = y - downY
            val arrow = if (abs(dx) >= abs(dy)) {
                if (dx >= 0f) TerminalArrow.RIGHT else TerminalArrow.LEFT
            } else {
                val up = if (invertVertical) dy > 0f else dy < 0f
                if (up) TerminalArrow.UP else TerminalArrow.DOWN
            }
            return UpResult(wasTap = false, finalArrow = arrow)
        }
        return UpResult(wasTap = false)
    }
}
