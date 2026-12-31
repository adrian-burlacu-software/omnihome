package com.phoshdroid.app

import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Take over a single, already long-pressed stroke only after movement. A stationary
 * hold keeps its menu, including keyboard and accessibility long clicks. No platform
 * drag payload is exported or accepted from other apps. */
internal class HomeDragLayer(
    private val host: HomeActivity, private val workspace: HomeWorkspace,
    private val dock: LinearLayout,
) : FrameLayout(host) {
    var backdrop: HomeBackdrop? = null
    var liveBlur: Boolean = false
    enum class Action { CANCEL, REMOVE, UNINSTALL }
    private class Hold(val item: HomeItem, val drawer: Boolean, val menu: (() -> Unit)?)
    private val colors = host.palette
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(host).scaledTouchSlop
    private val location = IntArray(2)
    private var down = false
    private var x = 0f
    private var y = 0f
    private var hold: Hold? = null
    private var shadow: View? = null
    private var hover: Action? = null
    private val size = (60 * density).roundToInt()
    private val primary = label()
    private val uninstall = label().apply { text = "Uninstall" }
    private val dockHint = label().apply {
        setTextColor(colors.accent)
    }
    private var dockSlot: Int? = null
    private var dockFull = false
    val bar = LinearLayout(host).apply {
        isVisible = false
        addView(primary, LinearLayout.LayoutParams(0, -1, 1f))
        addView(uninstall, LinearLayout.LayoutParams(0, -1, 1f).apply {
            marginStart = (8 * density).roundToInt()
        })
    }
    var onStart: (HomeItem) -> View = { View(host) }
    var canUninstall: (String) -> Boolean = { false }
    var onFinish: (HomeItem, Action?, Boolean) -> Unit = { _, _, _ -> }

    private fun label() = TextView(host).apply {
        typeface = resources.getFont(R.font.jetbrains_mono_bold)
        textSize = 14f
        gravity = Gravity.CENTER
        isSingleLine = true
    }

    private fun highlight(action: Action?) {
        fun paint(view: TextView, color: Int, active: Boolean) {
            if (active) {
                HomeGlass.clearLiveViewBlur(view)
                view.background = HomeGlassDrawable(density, colors.accentButtonSpec(color), forcedFocus = true)
            } else {
                view.applyGlass(colors, HomeGlassTier.CHROME, backdrop, liveBlur = liveBlur)
            }
            view.setTextColor(if (active) colors.background else color)
            view.isSelected = active
        }
        paint(primary, colors.accent, action == Action.REMOVE || action == Action.CANCEL)
        paint(uninstall, colors.orange, action == Action.UNINSTALL)
        if (action != null && action != hover) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        hover = action
    }

    fun arm(item: HomeItem, drawer: Boolean = false, menu: (() -> Unit)? = null) {
        // A restored drawer can be interactive before the saved layout has been bound.
        if (!down || host.layout !== workspace.model || !homeKey(item.key) || item.key == HomeGames.RETIRED_STREAM) {
            menu?.invoke()
            return
        }
        hold = Hold(item, drawer, menu)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelDrag()
                down = true
                x = event.x
                y = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                if (cancelDrag()) return true
            }
            MotionEvent.ACTION_MOVE -> {
                val source = hold
                if (source != null && shadow == null && hypot(event.x - x, event.y - y) > slop) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    primary.text = if (source.drawer) "Cancel" else "Remove"
                    uninstall.isVisible = !source.drawer && canUninstall(source.item.key)
                    highlight(null)
                    workspace.beginAppDrag(source.item.key)
                    if (workspace.model.dockVisible && workspace.model.dock.isEmpty()) {
                        dock.isVisible = true
                        dockHint.setText(R.string.home_dock_drop_here)
                        dock.addView(dockHint, -1, -1)
                    }
                    bar.isVisible = true
                    shadow = onStart(source.item).apply {
                        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                        alpha = .92f
                        addView(this, LayoutParams(size, size, Gravity.TOP or Gravity.LEFT))
                    }
                }
                if (shadow != null) {
                    follow(event.x, event.y)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                down = false
                if (shadow != null) {
                    follow(event.x, event.y)
                    finish(hover)
                    return true
                }
                val menu = hold?.menu
                hold = null
                val handled = super.dispatchTouchEvent(event)
                menu?.invoke()
                return handled
            }
        }
        return super.dispatchTouchEvent(event)
    }

    // Preview the insertion without changing the saved order or rebuilding any icons.
    private fun previewDock(key: String, slot: Int?) {
        if (slot == dockSlot) return
        dockSlot = slot
        if (workspace.model.dock.isNotEmpty()) {
            dock.removeView(dockHint)
            val from = workspace.model.dock.indexOf(key)
            if (from >= 0) dock.getChildAt(from).isGone = slot != null
            if (slot != null) {
                // A hidden source still has a child index in the row.
                val index = if (from in 0..slot) slot + 1 else slot
                dockHint.text = "+"
                dock.addView(dockHint, index, LinearLayout.LayoutParams(0, -1, 1f))
            }
        }
        dockHint.background = if (slot == null) null else host.homeBox(colors.selection, colors.accent)
        if (slot != null) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    // Coordinates are local to this root, including any cutout and IME padding.
    private fun follow(px: Float, py: Float) {
        x = px
        y = py
        fun inside(view: View): Boolean {
            if (!view.isVisible || !view.isLaidOut) return false
            view.getLocationInWindow(location)
            return px >= location[0] && px < location[0] + view.width &&
                py >= location[1] && py < location[1] + view.height
        }
        val action = when {
            inside(primary) -> if (hold?.drawer == true) Action.CANCEL else Action.REMOVE
            inside(uninstall) -> Action.UNINSTALL
            else -> null
        }
        if (hover != action) highlight(action)
        val key = checkNotNull(hold).item.key
        val overDock = action == null && inside(dock)
        val slot = if (overDock) {
            val width = (dock.width - dock.paddingLeft - dock.paddingRight).coerceAtLeast(1)
            val fraction = ((px - location[0] - dock.paddingLeft) / width).coerceIn(0f, 1f)
            workspace.model.dockSlot(key, if (dock.layoutDirection == LAYOUT_DIRECTION_RTL) 1f - fraction else fraction)
        } else null
        previewDock(key, slot)
        val full = overDock && slot == null
        if (full != dockFull) {
            dockFull = full
            dock.foreground = if (full) host.homeBox(0, colors.orange) else null
        }
        workspace.getLocationInWindow(location)
        workspace.moveApp(px - location[0], py - location[1])
        shadow?.translationX = (px - size / 2f).coerceIn(0f, (width - size).coerceAtLeast(0).toFloat())
        // Leave the highlighted action legible when the finger reaches the top.
        shadow?.translationY = if (py < location[1]) py + 12 * density else py - size - 8 * density
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (shadow != null) follow(x, y)
    }

    fun cancelDrag(): Boolean {
        down = false
        if (shadow == null) {
            hold = null
            return false
        }
        finish(Action.CANCEL)
        return true
    }

    private fun finish(action: Action?) {
        val source = checkNotNull(hold)
        hold = null
        removeView(shadow)
        shadow = null
        bar.isVisible = false
        val slot = dockSlot
        previewDock(source.item.key, null)
        if (workspace.model.dock.isEmpty()) {
            dock.removeView(dockHint)
            dock.isVisible = false
        }
        val commit = action == null && !dockFull && host.layout === workspace.model
        if (dockFull && action == null) {
            performHapticFeedback(HapticFeedbackConstants.REJECT)
            host.note(resources.getString(R.string.home_dock_full))
        }
        dock.foreground = null
        dockFull = false
        val placed = workspace.endAppDrag(commit, slot)
        onFinish(source.item, action, source.drawer && !placed)
    }
}
