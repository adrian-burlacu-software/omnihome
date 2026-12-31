package com.phoshdroid.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class HomeLimits(
    val minW: Int = 1, val minH: Int = 1, val maxW: Int = 4, val maxH: Int = 5,
) {
    val fixed get() = minW == maxW && minH == maxH
}

/** One logical grid per page. Children keep receiving native widget taps and vertical scrolls
 * until a horizontal swipe or a long press actually takes ownership of the gesture. */
internal class HomeWorkspace(context: Context, private val theme: HomeTheme) : ViewGroup(context) {
    var onPage: (Int) -> Unit = {}
    var onChange: (HomeLayout) -> Unit = {}
    var onSelection: (HomeCell?) -> Unit = {}
    var onOptions: (HomeCell?) -> Unit = {}
    var onAppHeld: (String) -> Unit = {}
    var onGesture: (HomeGesture) -> Unit = {}
    private var lastTap = -1000L
    private var tapX = 0f
    private var tapY = 0f
    private var merge: String? = null
    var limits: (HomeCell) -> HomeLimits = { HomeLimits() }
    var model = HomeLayout(1, emptyList())
        private set
    var page = 0
        private set
    var selection: HomeCell? = null
        private set

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cw get() = width.toFloat() / model.columns
    private val ch get() = height.toFloat() / model.rows
    val cellWidthDp get() = (cw / density).roundToInt().coerceAtLeast(1)
    val cellHeightDp get() = (ch / density).roundToInt().coerceAtLeast(1)
    private val childrenByKey = mutableMapOf<String, View>()
    private var slide: ValueAnimator? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downTimeMs = 0L
    private var hit: HomeCell? = null
    private var target: HomeCell? = null
    private var draggedApp: HomeCell? = null
    private var originPage = 0
    val draggingApp get() = draggedApp != null
    private var edge = 0
    private var leftHandle = false
    private var topHandle = false
    private var bounds = HomeLimits()
    private var sentDown = false
    private enum class Mode { IDLE, TOUCH, WIDGET, SWIPE, DRAWER, HELD, MOVE, SIZE }
    private var mode = Mode.IDLE

    fun bind(layout: HomeLayout, current: Int, item: (HomeCell) -> View) {
        cancelGesture()
        slide?.cancel()
        model = layout
        page = current.coerceIn(0, layout.pages - 1)
        removeAllViews()
        childrenByKey.clear()
        for (cell in layout.cells) {
            val view = item(cell)
            childrenByKey[cell.key] = view
            addView(view)
        }
        scrollTo(page * width, 0)
        updatePages()
        select(selection?.let { model[it.key] }?.takeIf { it.page == page })
    }

    fun select(cell: HomeCell?) {
        selection = cell
        if (cell != null) bounds = limits(cell)
        updateHandles()
        onSelection(cell)
        invalidate()
    }

    private fun updatePages() {
        for (c in model.cells) {
            childrenByKey[c.key]?.importantForAccessibility = if (c.page == page)
                IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        onPage(page)
    }

    fun showPage(index: Int) {
        slide?.cancel()
        if (index != page) select(null)
        page = index.coerceIn(0, model.pages - 1)
        updatePages()
        slide = ValueAnimator.ofInt(scrollX, width * page).apply {
            duration = 210
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
            start()
        }
    }

    private fun rect(c: HomeCell) = RectF(
        c.page * width + c.x * cw, c.y * ch,
        c.page * width + (c.x + c.w) * cw, (c.y + c.h) * ch,
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        for (c in model.cells) {
            // Round boundaries, not spans. An odd display must never expose the next page.
            val col = measuredWidth.toFloat() / model.columns
            val row = measuredHeight.toFloat() / model.rows
            val w = ((c.x + c.w) * col).roundToInt() - (c.x * col).roundToInt()
            val h = ((c.y + c.h) * row).roundToInt() - (c.y * row).roundToInt()
            childrenByKey.getValue(c.key).measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (changed) {
            slide?.cancel()
            scrollTo(page * width, 0)
        }
        for (c in model.cells) {
            val view = childrenByKey.getValue(c.key)
            val box = rect(c)
            val x = box.left.roundToInt()
            val y = box.top.roundToInt()
            view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        }
        if (changed) updateHandles()
    }

    // Back owns the screen edges except directly under visible resize grips.
    private fun updateHandles() {
        val cell = selection
        systemGestureExclusionRects = if (cell == null || bounds.fixed) emptyList() else buildList {
            val box = inset(cell).apply { offset(-cell.page * width.toFloat(), 0f) }
            val r = (22 * density).roundToInt()
            for (x in listOf(box.left, box.right)) for (y in listOf(box.top, box.bottom)) {
                add(Rect(x.toInt() - r, y.toInt() - r, x.toInt() + r, y.toInt() + r))
            }
        }
    }

    private fun inset(cell: HomeCell) = rect(cell).apply {
        val gap = minOf(8 * density, height() * .15f)
        inset(gap, gap)
    }

    private fun square(canvas: Canvas, x: Float, y: Float, size: Int) {
        val half = size * density / 2f
        canvas.drawRect(x - half, y - half, x + half, y + half, pen)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (l == oldl) return
        val rightEdge = l + width
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.right >= l && child.left <= rightEdge) invalidateGlass(child)
        }
    }

    private fun invalidateGlass(view: View) {
        if (view.background is HomeGlassDrawable) view.invalidate()
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) invalidateGlass(view.getChildAt(i))
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val selected = draggedApp ?: selection
        if (selected != null) {
            pen.style = Paint.Style.FILL
            pen.color = theme.foreground
            pen.alpha = 120
            for (x in 0..model.columns) for (y in 0..model.rows) {
                square(canvas, scrollX + x * cw, y * ch, 4)
            }
        }
        super.dispatchDraw(canvas)
        if (selected == null) return
        if (draggingApp && target == null) return
        val current = target ?: selected
        val box = inset(current)
        val ok = when {
            merge != null -> true
            draggingApp -> model.dropApp(selected.key, current, group = false) != null
            else -> current == selected || model.place(current) != null
        }
        val color = when {
            merge != null -> theme.green
            ok -> theme.accent
            else -> 0xffff756f.toInt()
        }
        pen.style = Paint.Style.FILL
        pen.color = color
        pen.alpha = if (target == null) 28 else 70
        canvas.drawRect(box, pen)
        pen.color = color
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = 2 * density
        canvas.drawRect(box, pen)
        if (merge != null) {
            pen.style = Paint.Style.FILL
            pen.textSize = 13 * density
            pen.textAlign = Paint.Align.CENTER
            pen.color = theme.green
            val y = box.top.coerceAtLeast(24 * density)
            canvas.drawRect(box.centerX() - 27 * density, y - 22 * density, box.centerX() + 27 * density,
                y, pen)
            pen.color = theme.background
            canvas.drawText("Folder", box.centerX(), y - 6 * density, pen)
        }
        if (mode != Mode.MOVE && !bounds.fixed) {
            pen.style = Paint.Style.FILL
            for (x in listOf(box.left, box.right)) for (y in listOf(box.top, box.bottom)) {
                pen.color = theme.background
                square(canvas, x, y, 16)
                pen.color = color
                square(canvas, x, y, 12)
            }
        }
    }

    private fun grabHandle(x: Float, y: Float): Boolean {
        val cell = selection ?: return false
        bounds = limits(cell)
        if (bounds.fixed) return false
        val box = inset(cell)
        leftHandle = x < box.centerX()
        topHandle = y < box.centerY()
        val dx = abs(x - if (leftHandle) box.left else box.right)
        val dy = abs(y - if (topHandle) box.top else box.bottom)
        return dx < minOf(21 * density, cw * .32f) && dy < minOf(21 * density, ch * .32f)
    }

    private fun resize(cell: HomeCell, dx: Int, dy: Int): HomeCell {
        val right = cell.x + cell.w
        val bottom = cell.y + cell.h
        val maxW = minOf(maxOf(cell.w, bounds.maxW), if (leftHandle) right else model.columns - cell.x)
        val maxH = minOf(maxOf(cell.h, bounds.maxH), if (topHandle) bottom else model.rows - cell.y)
        val w = (cell.w + if (leftHandle) -dx else dx).coerceIn(minOf(cell.w, bounds.minW), maxW)
        val h = (cell.h + if (topHandle) -dy else dy).coerceIn(minOf(cell.h, bounds.minH), maxH)
        return cell.copy(x = if (leftHandle) right - w else cell.x,
            y = if (topHandle) bottom - h else cell.y, w = w, h = h)
    }

    private val turn = Runnable {
        if (mode == Mode.MOVE && edge != 0 && page + edge in 0..minOf(model.pages, HomeLayout.MAX_PAGES - 1)) {
            page += edge
            scrollTo(page * width, 0)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            updatePages()
            preview()
        }
    }

    // App drags are owned by the root so they can cross the drawer, grid, dock
    // and header. Keep widget resizing and the original grid swipe path local.
    fun beginAppDrag(key: String) {
        slide?.cancel()
        cancelGesture()
        select(null)
        originPage = page
        draggedApp = model[key] ?: HomeCell(key, page, 0, 0)
        childrenByKey[key]?.alpha = .25f
        mode = Mode.MOVE
    }

    fun moveApp(x: Float, y: Float) {
        if (!draggingApp) return
        lastX = x
        lastY = y
        preview()
    }

    fun endAppDrag(commit: Boolean, dockSlot: Int? = null): Boolean {
        val app = draggedApp ?: return false
        val candidate = target
        val next = when {
            !commit -> null
            dockSlot != null -> model.dropDock(app.key, dockSlot)
            candidate != null -> model.dropApp(app.key, candidate, merge != null)
            else -> null
        }
        cancelGesture()
        if (next != null) {
            if (dockSlot == null) page = checkNotNull(candidate).page
            onChange(next)
            return true
        } else if (commit) {
            performHapticFeedback(HapticFeedbackConstants.REJECT)
        }
        return false
    }

    private fun preview() {
        val cell = draggedApp ?: selection ?: return
        if (width <= 0 || height <= 0) return
        val dx = lastX - downX
        val dy = lastY - downY
        val sx = (dx / cw).roundToInt()
        val sy = (dy / ch).roundToInt()
        if (mode == Mode.SIZE) {
            target = resize(cell, sx, sy)
        } else {
            val nextEdge = when {
                lastY < 0 || lastY >= height -> 0
                lastX < 26 * density -> -1
                lastX > width - 26 * density -> 1
                else -> 0
            }
            if (edge != nextEdge) {
                removeCallbacks(turn)
                edge = nextEdge
                if (edge != 0) postDelayed(turn, 480)
            }
            if (draggingApp && (lastX < 0 || lastX >= width || lastY < 0 || lastY >= height)) {
                target = null
                merge = null
                invalidate()
                return
            }
            target = if (draggingApp) cell.copy(page = page,
                x = (lastX / cw - cell.w * .5f).roundToInt().coerceIn(0, model.columns - cell.w),
                y = (lastY / ch - cell.h * .5f).roundToInt().coerceIn(0, model.rows - cell.h))
            else cell.copy(page = page,
                x = (cell.x + sx).coerceIn(0, model.columns - cell.w),
                y = (cell.y + sy).coerceIn(0, model.rows - cell.h))
            // The centre of an app groups. Its outer edge keeps Preview 5 swapping.
            val under = model.cells.firstOrNull { it.page == page && it.key != cell.key &&
                it.app && (it.folder?.members?.size ?: 1) < 24 &&
                rect(it).apply { inset(width() * .2f, height() * .2f) }.contains(lastX + scrollX, lastY) }
            val group = under?.key?.takeIf { cell.app && cell.folder == null && model.parent(cell.key) != under }
            if (group != null && merge != group) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            merge = group
            if (group != null) target = under
            if (!draggingApp) childrenByKey[cell.key]?.apply {
                translationX = dx + (page - cell.page) * this@HomeWorkspace.width
                translationY = dy
                alpha = .8f
                translationZ = 4 * density
            }
        }
        invalidate()
    }

    private fun cancelChildren() {
        if (!sentDown) return
        val cancel = MotionEvent.obtain(downTimeMs, android.os.SystemClock.uptimeMillis(),
            MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        sentDown = false
    }

    private val hold = Runnable {
        if (mode == Mode.TOUCH) {
            cancelChildren()
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            val cell = hit
            if (cell == null) {
                mode = Mode.IDLE
                onOptions(null)
            } else {
                mode = Mode.HELD
                bounds = limits(cell)
                select(cell)
                if (cell.app && cell.folder == null) onAppHeld(cell.key)
            }
        }
    }

    private fun cancelGesture() {
        removeCallbacks(hold)
        removeCallbacks(turn)
        cancelChildren()
        val app = draggedApp
        if (app != null) {
            childrenByKey[app.key]?.alpha = 1f
            draggedApp = null
            page = originPage
            updatePages()
        } else if (mode == Mode.MOVE || mode == Mode.SIZE) {
            selection?.let { cell ->
                childrenByKey[cell.key]?.apply {
                    translationX = 0f
                    translationY = 0f
                    translationZ = 0f
                    alpha = 1f
                }
                page = cell.page
                updatePages()
            }
        }
        mode = Mode.IDLE
        target = null
        merge = null
        edge = 0
        scrollTo(page * width, 0)
        invalidate()
    }

    override fun onDetachedFromWindow() {
        slide?.cancel()
        cancelGesture()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastX = ev.x
        lastY = ev.y
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                slide?.cancel()
                cancelGesture()
                downTimeMs = ev.downTime
                downX = ev.x
                downY = ev.y
                hit = model.cells.firstOrNull { it.page == page && rect(it).contains(downX + scrollX, downY) }
                if (grabHandle(downX + scrollX, downY)) {
                    mode = Mode.SIZE
                } else if (selection != null && selection == hit) {
                    mode = Mode.HELD
                    val cell = checkNotNull(selection)
                    bounds = limits(cell)
                    if (cell.app && cell.folder == null) onAppHeld(cell.key)
                } else {
                    mode = Mode.TOUCH
                    if (selection == null) {
                        postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                        sentDown = super.dispatchTouchEvent(ev)
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancelGesture()
            MotionEvent.ACTION_MOVE -> {
                if (mode == Mode.IDLE) return true
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (hypot(dx, dy) > slop) {
                    removeCallbacks(hold)
                    if (mode == Mode.HELD) mode = Mode.MOVE
                    if (mode == Mode.TOUCH) {
                        mode = when {
                            abs(dx) > abs(dy) -> Mode.SWIPE
                            hit?.widgetId != null -> Mode.WIDGET
                            else -> Mode.DRAWER
                        }
                        if (mode != Mode.WIDGET) cancelChildren()
                    }
                }
                when (mode) {
                    Mode.TOUCH, Mode.WIDGET -> if (sentDown) super.dispatchTouchEvent(ev)
                    Mode.MOVE, Mode.SIZE -> preview()
                    Mode.SWIPE -> scrollTo((page * width - dx.roundToInt()).coerceIn(0, (model.pages - 1) * width), 0)
                    else -> Unit
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                val dx = ev.x - downX
                val dy = ev.y - downY
                when (mode) {
                    Mode.SWIPE -> {
                        val distance = if (ev.eventTime - downTimeMs < 300) 36 * density else width * .23f
                        showPage(page + when {
                            dx < -distance -> 1
                            dx > distance -> -1
                            else -> 0
                        })
                    }
                    Mode.DRAWER -> if (abs(dy) > 52 * density && abs(dy) > abs(dx)) {
                        onGesture(if (dy < 0) HomeGesture.UP else HomeGesture.DOWN)
                    }
                    Mode.MOVE, Mode.SIZE -> {
                        preview()
                        val candidate = target
                        val grouped = merge?.let { model.group(checkNotNull(selection).key, it) }
                        val placed = grouped ?: candidate?.let(model::place)
                        cancelGesture()
                        if (candidate != null && placed != null && placed != model) {
                            page = candidate.page
                            selection = if (grouped == null) candidate else null
                            onChange(placed)
                        } else if (placed == null) {
                            performHapticFeedback(HapticFeedbackConstants.REJECT)
                        }
                    }
                    Mode.HELD -> if (ev.eventTime - downTimeMs < ViewConfiguration.getLongPressTimeout())
                        onOptions(selection)
                    Mode.TOUCH, Mode.WIDGET -> {
                        if (sentDown) super.dispatchTouchEvent(ev)
                        if (selection != null) select(null)
                        else if (hit == null && mode == Mode.TOUCH) {
                            if (ev.eventTime - lastTap <= ViewConfiguration.getDoubleTapTimeout() &&
                                hypot(ev.x - tapX, ev.y - tapY) < 48 * density) {
                                lastTap = -1000L
                                onGesture(HomeGesture.DOUBLE)
                            } else {
                                lastTap = ev.eventTime
                                tapX = ev.x
                                tapY = ev.y
                            }
                        }
                    }
                    Mode.IDLE -> Unit
                }
                mode = Mode.IDLE
                sentDown = false
            }
        }
        return true
    }
}
