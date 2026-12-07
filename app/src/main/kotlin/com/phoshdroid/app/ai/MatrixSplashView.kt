package com.phoshdroid.app.ai

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.provider.Settings
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.phoshdroid.app.R

/**
 * Full-bleed loading splash canvas: low-contrast matrix rain in the app's own paper/ink/vermilion
 * palette surrounding a centred ASCII `OMDROID` wordmark rendered cell-by-cell from
 * [OmdroidAsciiLogo].
 *
 * Motion is Choreographer-driven and capped at 20 fps, allocates nothing inside `onDraw`, freezes
 * to a single deterministic frame when `Settings.Global.ANIMATOR_DURATION_SCALE == 0`, stops dead
 * when hidden/detached/paused, and never keeps the screen awake.
 */
class MatrixSplashView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0,
    ) : View(context, attrs, defStyleAttr) {
        private var palette: TensorFoldColors = TensorFoldPalette.default()
        private var fontMetrics: SplashFontMetrics = SplashFontMetrics.JETBRAINS_MONO
        private var layout: SplashLayoutResult = TensorFoldSplashLayout.compute(0f, 0f, fontMetrics)

        private val rainPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                style = Paint.Style.FILL
            }
        private val logoPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                style = Paint.Style.FILL
            }

        /** Live-text caption: the panel's mono, left-aligned from the layout's ink-left edge. */
        private val captionPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.LEFT
                style = Paint.Style.FILL
            }

        private val boundsRect = Rect()
        private val glyphBuf = CharArray(1)
        private val logoGlyphBuf = charArrayOf(OmdroidAsciiLogo.LOGO_GLYPH)
        private val captionGlyphBuf = CharArray(1)
        private val captionChars = TensorFoldSplashLayout.CAPTION_TEXT.toCharArray()

        private var logoBaselineOffset: Float = 0f
        private var rainBaselineOffset: Float = 0f
        private var rainRowCount: Int = 0
        private var rainColCount: Int = 0
        private var rainGlyphChars: CharArray = RainDensityTier.FULL.glyphPool.toCharArray()

        // Reused per-column primitive buffers (resized only on layout change, never inside onDraw).
        private var headRow = FloatArray(0)
        private var speedRowsPerSec = FloatArray(0)
        private var trailLength = IntArray(0)
        private var columnSeed = IntArray(0)

        private var bgColor: Int = palette.background
        private var inkRgb: Int = palette.onSurface and 0x00FFFFFF
        private var accentRgb: Int = palette.accent and 0x00FFFFFF
        private var logoColor: Int = palette.onSurface
        private var captionColor: Int = palette.onSurfaceVariant

        private var captionAdvance: Float = 0f

        private var activityResumed: Boolean = true
        private var animating: Boolean = false
        private var lastFrameNanos: Long = 0L
        private var shimmerAccumSec: Float = 0f
        private var shimmerTick: Int = 0

        private val frameCallback =
            object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!animating) return
                    val elapsedNs =
                        if (lastFrameNanos == 0L) {
                            TensorFoldSplashLayout.FRAME_INTERVAL_NS
                        } else {
                            frameTimeNanos - lastFrameNanos
                        }
                    if (elapsedNs >= TensorFoldSplashLayout.FRAME_INTERVAL_NS) {
                        val dtSec =
                            if (lastFrameNanos == 0L) {
                                0f
                            } else {
                                (elapsedNs / 1_000_000_000f).coerceAtMost(MAX_DT_SEC)
                            }
                        lastFrameNanos = frameTimeNanos
                        if (dtSec > 0f) {
                            stepRain(dtSec)
                            invalidate()
                        }
                    }
                    if (animating) {
                        Choreographer.getInstance().postFrameCallbackDelayed(
                            this,
                            TensorFoldSplashLayout.FRAME_INTERVAL_MS,
                        )
                    }
                }
            }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            if (contentDescription.isNullOrEmpty()) {
                contentDescription = context.getString(R.string.tf_splash_loading_cd)
            }
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            keepScreenOn = false

            val baseFace =
                try {
                    ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
                } catch (_: Exception) {
                    Typeface.MONOSPACE
                }
            setMonoTypeface(baseFace)
            applyPalette(palette)
        }

        fun setMonoTypeface(typeface: Typeface) {
            rainPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            logoPaint.typeface = Typeface.create(typeface, Typeface.BOLD)
            // The caption is live text in the same mono, regular weight: the wordmark is the bold
            // ink, the caption the quiet secondary line beneath it.
            captionPaint.typeface = Typeface.create(typeface, Typeface.NORMAL)
            fontMetrics = measureFontMetrics()
            if (width > 0 && height > 0) {
                recomputeLayout(width, height)
                invalidate()
            }
        }

        fun applyPalette(colors: TensorFoldColors) {
            palette = colors
            bgColor = colors.background
            inkRgb = colors.onSurface and 0x00FFFFFF
            accentRgb = colors.accent and 0x00FFFFFF
            logoColor = colors.onSurface
            captionColor = colors.onSurfaceVariant
            logoPaint.color = logoColor
            captionPaint.color = captionColor
            invalidate()
        }

        fun setActivityResumed(resumed: Boolean) {
            if (activityResumed == resumed) return
            activityResumed = resumed
            syncAnimationState()
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldw: Int,
            oldh: Int,
        ) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) {
                recomputeLayout(w, h)
                invalidate()
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            syncAnimationState()
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }

        override fun onVisibilityChanged(
            changedView: View,
            visibility: Int,
        ) {
            super.onVisibilityChanged(changedView, visibility)
            syncAnimationState()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            syncAnimationState()
        }

        private fun syncAnimationState() {
            val visibleInWindow = isAttachedToWindow && isShown && windowVisibility == VISIBLE && activityResumed
            if (!visibleInWindow) {
                stopAnimation()
                return
            }
            if (!TensorFoldSplashLayout.shouldAnimate(readAnimatorDurationScale())) {
                // Reduced motion: stop Choreographer and render one frozen deterministic frame.
                stopAnimation()
                invalidate()
                return
            }
            startAnimation()
        }

        private fun startAnimation() {
            if (animating) return
            animating = true
            lastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }

        private fun stopAnimation() {
            if (!animating) return
            animating = false
            lastFrameNanos = 0L
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }

        private fun readAnimatorDurationScale(): Float =
            try {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            } catch (_: Exception) {
                1f
            }

        private fun measureFontMetrics(): SplashFontMetrics {
            val refSize = 100f
            logoPaint.textSize = refSize
            val advance = logoPaint.measureText("M") / refSize
            val lineHeight = logoPaint.fontSpacing / refSize
            logoPaint.getTextBounds("#", 0, 1, boundsRect)
            val capHeight = boundsRect.height() / refSize
            return if (advance > 0.2f && capHeight > 0.2f && lineHeight > 0.5f) {
                SplashFontMetrics(
                    advancePerEm = advance,
                    capHeightPerEm = capHeight,
                    lineHeightPerEm = lineHeight,
                )
            } else {
                SplashFontMetrics.JETBRAINS_MONO
            }
        }

        private fun recomputeLayout(
            w: Int,
            h: Int,
        ) {
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val computed = TensorFoldSplashLayout.compute(w.toFloat(), h.toFloat(), fontMetrics, density)
            layout = computed

            logoPaint.textSize = computed.logoTextSize
            logoPaint.getTextBounds("#", 0, 1, boundsRect)
            logoBaselineOffset = computed.cellHeight * 0.5f - (boundsRect.top + boundsRect.bottom) * 0.5f

            captionPaint.textSize = computed.captionTextSize
            captionAdvance = computed.captionTextSize * fontMetrics.advancePerEm

            rainPaint.textSize = computed.rainTextSize
            rainPaint.getTextBounds("0", 0, 1, boundsRect)
            rainBaselineOffset = computed.rainCellHeight * 0.5f - (boundsRect.top + boundsRect.bottom) * 0.5f

            rainGlyphChars = computed.rainGlyphPool.toCharArray()
            rainRowCount =
                if (computed.rainCellHeight > 0f) {
                    (h / computed.rainCellHeight).toInt() + 2
                } else {
                    0
                }
            rebuildColumns(computed.rainColumnCount, rainRowCount)
        }

        private fun rebuildColumns(
            cols: Int,
            rows: Int,
        ) {
            rainColCount = cols
            if (cols <= 0 || rows <= 0) {
                headRow = FloatArray(0)
                speedRowsPerSec = FloatArray(0)
                trailLength = IntArray(0)
                columnSeed = IntArray(0)
                return
            }
            if (headRow.size < cols) {
                headRow = FloatArray(cols)
                speedRowsPerSec = FloatArray(cols)
                trailLength = IntArray(cols)
                columnSeed = IntArray(cols)
            }
            var i = 0
            while (i < cols) {
                val h = mix(i * 0x9E3779B9.toInt() xor 0x517CC1B7)
                val trail = 6 + ((h ushr 4) and 0x07) // 6..13 rows
                val span = (rows + trail).coerceAtLeast(8)
                val startRow = (((h ushr 12) and 0x7FFF) % span).toFloat()
                val speed = 4.5f + (((h ushr 20) and 0x1F) / 31f) * 5.5f // 4.5..10.0 rows/s
                headRow[i] = startRow
                speedRowsPerSec[i] = speed
                trailLength[i] = trail
                columnSeed[i] = h
                i++
            }
        }

        private fun stepRain(dtSec: Float) {
            val cols = rainColCount
            val rows = rainRowCount
            if (cols <= 0 || rows <= 0) return

            shimmerAccumSec += dtSec
            if (shimmerAccumSec >= SHIMMER_PERIOD_SEC) {
                shimmerTick += (shimmerAccumSec / SHIMMER_PERIOD_SEC).toInt()
                shimmerAccumSec %= SHIMMER_PERIOD_SEC
            }

            var c = 0
            while (c < cols) {
                val trail = trailLength[c]
                var nextHead = headRow[c] + speedRowsPerSec[c] * dtSec
                val wrapAt = (rows + trail).toFloat()
                if (nextHead >= wrapAt) {
                    nextHead -= wrapAt
                    columnSeed[c] = mix(columnSeed[c] + 0x7F4A7C15)
                }
                headRow[c] = nextHead
                c++
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(bgColor)
            val current = layout
            if (current.logoWidth <= 0f || current.logoHeight <= 0f) return

            // Keep a crisp 1-cell paper halo around the whole wordmark-and-caption block so falling
            // rain never blurs the letters or the AGENT line beneath them.
            val clearLeft = minOf(current.logoOriginX, current.captionOriginX) - current.cellWidth
            val clearTop = current.logoOriginY - current.cellHeight
            val clearRight =
                maxOf(current.logoOriginX + current.logoWidth, current.captionOriginX + current.captionWidth) +
                    current.cellWidth
            val clearBottom = current.captionBaselineY + current.cellHeight

            val cols = rainColCount
            val rows = rainRowCount
            val glyphs = rainGlyphChars
            val glyphCount = glyphs.size
            if (cols > 0 && rows > 0 && glyphCount > 0) {
                val colW = current.rainCellWidth
                val rowH = current.rainCellHeight
                val halfColW = colW * 0.5f
                val startX = (width - cols * colW) * 0.5f + halfColW

                var c = 0
                while (c < cols) {
                    val x = startX + c * colW
                    val head = headRow[c].toInt()
                    val trail = trailLength[c]
                    val seed = columnSeed[c]

                    var step = 0
                    while (step < trail) {
                        val r = head - step
                        if (r >= 0 && r < rows) {
                            val cellTop = r * rowH
                            val cellCenterY = cellTop + rowH * 0.5f
                            val insideLogoHalo =
                                x >= clearLeft && x <= clearRight && cellCenterY >= clearTop && cellCenterY <= clearBottom
                            if (!insideLogoHalo) {
                                val alpha: Int
                                val rgb: Int
                                when (step) {
                                    0 -> {
                                        alpha = ALPHA_HEAD
                                        rgb = accentRgb
                                    }
                                    1 -> {
                                        alpha = ALPHA_TRAIL_HOT_1
                                        rgb = accentRgb
                                    }
                                    2 -> {
                                        alpha = ALPHA_TRAIL_HOT_2
                                        rgb = accentRgb
                                    }
                                    else -> {
                                        val bodySteps = (trail - 3).coerceAtLeast(1)
                                        val t = 1f - ((step - 3).toFloat() / bodySteps.toFloat())
                                        alpha = (ALPHA_BODY_MIN + t * (ALPHA_BODY_MAX - ALPHA_BODY_MIN)).toInt()
                                        rgb = inkRgb
                                    }
                                }
                                rainPaint.color = (alpha shl 24) or rgb
                                val phase = if (step <= 1) shimmerTick else 0
                                val idx = (mix(seed xor (r * 0x45D9F3B) xor phase) and 0x7FFFFFFF) % glyphCount
                                glyphBuf[0] = glyphs[idx]
                                canvas.drawText(glyphBuf, 0, 1, x, cellTop + rainBaselineOffset, rainPaint)
                            }
                        }
                        step++
                    }
                    c++
                }
            }

            // Draw the centred ASCII OMDROID bitmap cell-by-cell in full-contrast ink.
            logoPaint.color = logoColor
            val originX = current.logoOriginX
            val originY = current.logoOriginY
            val cellW = current.cellWidth
            val cellH = current.cellHeight
            val halfCellW = cellW * 0.5f

            var r = 0
            while (r < OmdroidAsciiLogo.ROW_COUNT) {
                val y = originY + r * cellH + logoBaselineOffset
                var c = 0
                while (c < OmdroidAsciiLogo.COLUMNS) {
                    if (OmdroidAsciiLogo.isFilled(c, r)) {
                        canvas.drawText(logoGlyphBuf, 0, 1, originX + c * cellW + halfCellW, y, logoPaint)
                    }
                    c++
                }
                r++
            }

            // Draw the AGENT caption as live mono text: one glyph per advance plus the panel's caps
            // tracking, from the ink-left edge and on the baseline the pure layout reserved, so the
            // painted line matches the centred block the layout measured.
            captionPaint.color = captionColor
            val captionStep = captionAdvance + current.captionLetterSpacing
            var i = 0
            while (i < captionChars.size) {
                captionGlyphBuf[0] = captionChars[i]
                canvas.drawText(
                    captionGlyphBuf,
                    0,
                    1,
                    current.captionOriginX + i * captionStep,
                    current.captionBaselineY,
                    captionPaint,
                )
                i++
            }
        }

        private fun mix(value: Int): Int {
            var x = value
            x = x xor (x ushr 16)
            x *= 0x7FEB352D
            x = x xor (x ushr 15)
            x *= 0x846CA68B.toInt()
            return x xor (x ushr 16)
        }

        companion object {
            private const val MAX_DT_SEC = 0.25f
            private const val SHIMMER_PERIOD_SEC = 0.25f

            // Low-contrast paper rain texture: vermilion leading head + bright trail, muted ink body.
            private const val ALPHA_HEAD = 205
            private const val ALPHA_TRAIL_HOT_1 = 115
            private const val ALPHA_TRAIL_HOT_2 = 62
            private const val ALPHA_BODY_MAX = 46
            private const val ALPHA_BODY_MIN = 10
        }
    }
