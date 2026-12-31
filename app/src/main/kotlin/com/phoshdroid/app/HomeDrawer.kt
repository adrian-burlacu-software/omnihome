package com.phoshdroid.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.abs

// The status bar can end above Android’s reserved swipe zone. Insets are in window pixels.
internal fun drawerTopMargin(contentTop: Int, gestureTop: Int) = (gestureTop - contentTop).coerceAtLeast(0)

/** Lock the direction and scroll ownership for one finger stroke. */
internal class DrawerPull(private val slop: Float, private val density: Float) {
    private var originX = 0f
    private var originY = 0f
    private var eligible = false
    var dragging = false
        private set

    fun start(x: Float, y: Float, atTop: Boolean) {
        originX = x
        originY = y
        eligible = atTop
        dragging = false
    }

    fun cancel() {
        eligible = false
        dragging = false
    }

    fun move(x: Float, y: Float, held: Boolean): Float? {
        if (!eligible) return null
        val down = y - originY
        if (!dragging) {
            val across = abs(x - originX)
            if (maxOf(across, abs(down)) <= slop) return null
            if (held || down <= across) {
                cancel()
                return null
            }
            dragging = true
        }
        return (down - slop).coerceAtLeast(0f)
    }

    fun shouldDismiss(distance: Float, height: Int, velocity: Float): Boolean {
        if (!dragging || velocity < -800f * density) return false
        val threshold = (height * 0.22f).coerceIn(56f * density, 128f * density)
        return distance >= threshold || (distance >= 24f * density && velocity > 900f * density)
    }
}

internal class HomeDrawer(context: Context, handleColor: Int) : LinearLayout(context) {
    var canDismiss: () -> Boolean = { true }
    var onDrag: (Boolean) -> Unit = {}
    var onDismiss: () -> Unit = {}

    private val density = resources.displayMetrics.density
    private val pull = DrawerPull(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), density)
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = handleColor }
    private var tracker: VelocityTracker? = null
    private var settling = false

    init {
        orientation = VERTICAL
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (paddingTop < 8f * density) return
        val x = width * 0.5f
        val y = paddingTop * 0.5f
        canvas.drawRect(x - 18f * density, y - density, x + 18f * density, y + density, handle)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (settling) return true
        when (event.actionMasked) {
            // A scroll that reaches the top stays with the grid until the next stroke.
            MotionEvent.ACTION_DOWN -> pull.start(event.rawX, event.rawY, event.y < paddingTop + 48 * density || canDismiss())
            MotionEvent.ACTION_MOVE -> return follow(event)
            MotionEvent.ACTION_POINTER_DOWN -> pull.cancel()
        }
        return super.onInterceptTouchEvent(event)
    }

    private fun follow(event: MotionEvent): Boolean {
        val held = event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
        val distance = pull.move(event.rawX, event.rawY, held) ?: return false
        if (tracker == null) {
            tracker = VelocityTracker.obtain()
            onDrag(true)
        }
        sample(event)
        translationY = distance.coerceAtMost(height.toFloat())
        invalidate()
        return true
    }

    private fun sample(event: MotionEvent) {
        // Local coordinates shift under the finger as the drawer translates.
        val sample = MotionEvent.obtain(event)
        sample.setLocation(event.rawX, event.rawY)
        tracker?.addMovement(sample)
        sample.recycle()
    }

    // Keep empty space between controls draggable. The controls handle their own clicks.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (settling) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(event)
            MotionEvent.ACTION_UP -> if (pull.dragging) {
                follow(event)
                tracker?.computeCurrentVelocity(1000)
                settle(pull.shouldDismiss(translationY, height, tracker?.yVelocity ?: 0f))
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN ->
                if (pull.dragging) settle(false) else pull.cancel()
        }
        return true
    }

    private fun clearTouch() {
        tracker?.recycle()
        tracker = null
        pull.cancel()
    }

    private fun settle(dismiss: Boolean) {
        clearTouch()
        settling = true
        animate().translationY(if (dismiss) height.toFloat() else 0f)
            .setInterpolator(DecelerateInterpolator())
            .setDuration(if (dismiss) 195L else 155L)
            .setUpdateListener { invalidate() }
            .withEndAction {
                settling = false
                translationY = 0f
                invalidate()
                onDrag(false)
                if (dismiss) onDismiss()
            }.start()
    }

    fun resetDrag() {
        val active = pull.dragging || settling
        animate().cancel()
        clearTouch()
        settling = false
        translationY = 0f
        if (active) onDrag(false)
    }

    override fun onDetachedFromWindow() {
        resetDrag()
        super.onDetachedFromWindow()
    }
}
