package com.phoshdroid.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.drawable.toDrawable
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Glass tiers keep every Omarchy surface square, borderless at rest, and sharp on focus. */
internal enum class HomeGlassTier {
    CHROME,
    SHEET,
    DIALOG,
    CARD,
    CONTROL,
    TILE,
    PILL,
    ACTIVE_TAB,
}

internal tailrec fun Context.findDialogBackdrop(): HomeBackdrop? = when (this) {
    is HomeActivity -> dialogBackdrop()
    is SteamActivity -> dialogBackdrop()
    is android.content.ContextWrapper -> baseContext.findDialogBackdrop()
    else -> null
}

internal fun homeAlpha(color: Int, alpha: Int): Int =
    (color and 0x00ffffff) or (alpha.coerceIn(0, 255) shl 24)

internal fun homeBlend(base: Int, over: Int, amount: Float): Int {
    val t = amount.coerceIn(0f, 1f)
    val inv = 1f - t
    val r = (((base ushr 16) and 0xff) * inv + ((over ushr 16) and 0xff) * t).roundToInt().coerceIn(0, 255)
    val g = (((base ushr 8) and 0xff) * inv + ((over ushr 8) and 0xff) * t).roundToInt().coerceIn(0, 255)
    val b = ((base and 0xff) * inv + (over and 0xff) * t).roundToInt().coerceIn(0, 255)
    return 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
}

internal fun homeLuminance(color: Int): Double {
    fun channel(shift: Int): Double {
        val value = ((color ushr shift) and 0xff) / 255.0
        return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}

internal fun homeContrast(first: Int, second: Int): Double {
    val a = homeLuminance(first) + 0.05
    val b = homeLuminance(second) + 0.05
    return maxOf(a, b) / minOf(a, b)
}

/** Pick a crisp focus border colour that remains legible against both dark/light glass and filled CTAs. */
internal fun homeFocusBorder(fill: Int, colors: HomeTheme): Int {
    val opaqueFill = fill or 0xff000000.toInt()
    if (homeContrast(opaqueFill, colors.accent) >= 2.6) return colors.accent
    return if (homeContrast(opaqueFill, colors.foreground) >= homeContrast(opaqueFill, colors.background)) {
        colors.foreground
    } else {
        colors.background
    }
}

internal data class HomeGlassSpec(
    val fill: Int,
    val fallbackFill: Int,
    val sheenTop: Int,
    val sheenBottom: Int,
    val indicator: Int = Color.TRANSPARENT,
    val focusEdge: Int = Color.TRANSPARENT,
    val grainAlpha: Int = 0,
)

internal fun HomeTheme.glassSpec(
    tier: HomeGlassTier,
    hasBackdrop: Boolean = false,
    crossWindowBlur: Boolean = true,
): HomeGlassSpec {
    val light = isLight
    return when (tier) {
        HomeGlassTier.CHROME -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 130 else 102),
            fallbackFill = homeAlpha(background, if (light) 200 else 184),
            sheenTop = if (light) 0x4cffffff else 0x24ffffff,
            sheenBottom = if (light) 0x14ffffff else 0x06ffffff,
            focusEdge = accent,
            grainAlpha = if (light) 7 else 9,
        )
        HomeGlassTier.SHEET -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 154 else 136),
            fallbackFill = homeAlpha(
                background,
                if (crossWindowBlur) (if (light) 154 else 136) else (if (light) 214 else 204),
            ),
            sheenTop = if (light) 0x3cffffff else 0x18ffffff,
            sheenBottom = if (light) 0x10ffffff else 0x04ffffff,
            focusEdge = Color.TRANSPARENT,
            grainAlpha = if (light) 6 else 8,
        )
        HomeGlassTier.DIALOG -> HomeGlassSpec(
            fill = homeAlpha(
                background,
                if (hasBackdrop || crossWindowBlur) (if (light) 168 else 148) else (if (light) 238 else 232),
            ),
            fallbackFill = homeAlpha(
                background,
                if (crossWindowBlur) (if (light) 168 else 148) else (if (light) 238 else 232),
            ),
            sheenTop = if (light) 0x44ffffff else 0x1effffff,
            sheenBottom = if (light) 0x12ffffff else 0x05ffffff,
            focusEdge = Color.TRANSPARENT,
            grainAlpha = if (light) 6 else 8,
        )
        HomeGlassTier.CARD -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 146 else 128),
            fallbackFill = homeAlpha(if (light) background else panel, if (light) 188 else 156),
            sheenTop = if (light) 0x42ffffff else 0x1effffff,
            sheenBottom = if (light) 0x12ffffff else 0x05ffffff,
            focusEdge = accent,
            grainAlpha = if (light) 6 else 8,
        )
        HomeGlassTier.CONTROL -> HomeGlassSpec(
            fill = if (hasBackdrop) {
                homeAlpha(if (light) background else homeBlend(background, foreground, 0.10f), if (light) 152 else 124)
            } else {
                homeAlpha(if (light) homeBlend(panel, foreground, 0.04f) else homeBlend(background, foreground, 0.15f), if (light) 132 else 130)
            },
            fallbackFill = homeAlpha(
                if (light) homeBlend(panel, foreground, 0.04f) else homeBlend(background, foreground, 0.15f),
                if (light) 132 else 130,
            ),
            sheenTop = if (light) 0x34ffffff else 0x1affffff,
            sheenBottom = if (light) 0x0cffffff else 0x04ffffff,
            focusEdge = accent,
            grainAlpha = if (light) 5 else 6,
        )
        HomeGlassTier.TILE -> HomeGlassSpec(
            fill = if (hasBackdrop) {
                homeAlpha(if (light) background else panel, if (light) 118 else 92)
            } else {
                homeAlpha(if (light) background else homeBlend(background, foreground, 0.14f), if (light) 136 else 118)
            },
            fallbackFill = homeAlpha(
                if (light) background else homeBlend(background, foreground, 0.14f),
                if (light) 148 else 128,
            ),
            sheenTop = if (light) 0x44ffffff else 0x22ffffff,
            sheenBottom = if (light) 0x10ffffff else 0x06ffffff,
            focusEdge = accent,
            grainAlpha = if (light) 6 else 8,
        )
        HomeGlassTier.PILL -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 138 else 114),
            fallbackFill = homeAlpha(background, if (light) 174 else 156),
            sheenTop = if (light) 0x34ffffff else 0x18ffffff,
            sheenBottom = 0,
            focusEdge = Color.TRANSPARENT,
            grainAlpha = 0,
        )
        HomeGlassTier.ACTIVE_TAB -> HomeGlassSpec(
            fill = homeAlpha(
                homeBlend(background, accent, if (light) 0.16f else 0.22f),
                if (hasBackdrop) (if (light) 168 else 148) else (if (light) 178 else 156),
            ),
            fallbackFill = homeAlpha(
                homeBlend(background, accent, if (light) 0.16f else 0.22f),
                if (light) 178 else 156,
            ),
            sheenTop = if (light) 0x46ffffff else 0x26ffffff,
            sheenBottom = if (light) 0x10ffffff else 0x06ffffff,
            indicator = accent,
            focusEdge = accent,
            grainAlpha = if (light) 5 else 6,
        )
    }
}

internal fun HomeTheme.tintedTileSpec(tintColor: Int, hasBackdrop: Boolean): HomeGlassSpec {
    val light = isLight
    val blended = homeBlend(background, tintColor, if (light) 0.12f else 0.16f)
    return HomeGlassSpec(
        fill = homeAlpha(blended, if (hasBackdrop) (if (light) 138 else 112) else (if (light) 144 else 122)),
        fallbackFill = homeAlpha(blended, if (light) 160 else 138),
        sheenTop = if (light) 0x46ffffff else 0x24ffffff,
        sheenBottom = if (light) 0x10ffffff else 0x06ffffff,
        focusEdge = accent,
        grainAlpha = if (light) 6 else 8,
    )
}

internal fun HomeTheme.accentButtonSpec(fillColor: Int = accent): HomeGlassSpec {
    val light = isLight
    return HomeGlassSpec(
        fill = homeAlpha(fillColor, 236),
        fallbackFill = homeAlpha(fillColor, 242),
        sheenTop = if (light) 0x26ffffff else 0x24ffffff,
        sheenBottom = 0x00ffffff,
        focusEdge = homeFocusBorder(fillColor, this),
        grainAlpha = 0,
    )
}

/** Shared per-activity blurred backdrop state so every floating glass sheet refracts its exact background. */
internal class HomeBackdrop(
    val root: View? = null,
    private val fixedWidth: Int = 0,
    private val fixedHeight: Int = 0,
) {
    var bitmap: Bitmap? = null
        private set
    private val views = mutableListOf<WeakReference<View>>()

    val width: Int get() = root?.width?.takeIf { it > 0 } ?: fixedWidth
    val height: Int get() = root?.height?.takeIf { it > 0 } ?: fixedHeight

    fun attach(view: View) {
        views.removeAll { it.get() == null || it.get() === view }
        views += WeakReference(view)
    }

    fun update(next: Bitmap?) {
        bitmap = next
        val iterator = views.iterator()
        while (iterator.hasNext()) {
            val view = iterator.next().get()
            if (view == null) iterator.remove() else view.invalidate()
        }
    }
}

/** Square frosted glass drawable: viewport-calibrated blurred refraction + translucent theme tint +
 * subtle sandblasted frost grain + specular sheen, borderless at rest with a sharp square accent border
 * strictly on focus. */
internal class HomeGlassDrawable(
    private val density: Float,
    private val spec: HomeGlassSpec,
    private val host: View? = null,
    private val backdrop: HomeBackdrop? = null,
    private val forcedFocus: Boolean = false,
    private val forcedEdge: Int = Color.TRANSPARENT,
    private val dialogGravity: Int = Gravity.CENTER,
) : Drawable() {
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val fillPaint = Paint()
    private val grainPaint = Paint().apply {
        if (spec.grainAlpha > 0) {
            shader = HomeGlass.frostGrainShader()
            alpha = spec.grainAlpha
        }
    }
    private val sheenPaint = Paint()
    private val indicatorPaint = Paint()
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.5f * density).roundToInt().coerceAtLeast(2).toFloat()
    }
    private val matrix = Matrix()
    private val rootLoc = IntArray(2)
    private val viewLoc = IntArray(2)
    private var shaderBitmap: Bitmap? = null
    private var shader: BitmapShader? = null
    private var sheenHeight = -1
    private var focused = false
    private var drawableAlpha = 255

    private val activeFocusEdge: Int
        get() = when {
            forcedEdge != Color.TRANSPARENT -> forcedEdge
            forcedFocus -> spec.focusEdge
            focused -> spec.focusEdge
            else -> Color.TRANSPARENT
        }

    override fun isStateful(): Boolean = spec.focusEdge != Color.TRANSPARENT

    override fun onStateChange(state: IntArray): Boolean {
        val next = android.R.attr.state_focused in state
        if (next == focused) return false
        focused = next
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return

        var refracted = false
        val bmp = backdrop?.bitmap
        val view = host
        val rw = backdrop?.width ?: 0
        val rh = backdrop?.height ?: 0
        if (bmp != null && !bmp.isRecycled && rw > 0 && rh > 0) {
            if (shaderBitmap !== bmp) {
                shaderBitmap = bmp
                shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                backdropPaint.shader = shader
            }
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val rwf = rw.toFloat()
            val rhf = rh.toFloat()
            val scale = maxOf(rwf / bw, rhf / bh)
            val dx = (rwf - bw * scale) * 0.5f
            val dy = (rhf - bh * scale) * 0.5f
            val root = backdrop?.root
            val ox: Float
            val oy: Float
            when {
                view != null && root != null && view.rootView === root.rootView -> {
                    root.getLocationInWindow(rootLoc)
                    view.getLocationInWindow(viewLoc)
                    ox = (viewLoc[0] - rootLoc[0]).toFloat()
                    oy = (viewLoc[1] - rootLoc[1]).toFloat()
                }
                view != null && root != null -> {
                    root.getLocationOnScreen(rootLoc)
                    view.getLocationOnScreen(viewLoc)
                    val sx = viewLoc[0] - rootLoc[0]
                    val sy = viewLoc[1] - rootLoc[1]
                    if (sx != 0 || sy != 0 || (view.width >= rw && view.height >= rh)) {
                        ox = sx.toFloat()
                        oy = sy.toFloat()
                    } else {
                        ox = ((rw - b.width()) * 0.5f).coerceAtLeast(0f)
                        oy = fallbackVerticalOffset(rh, b.height())
                    }
                }
                else -> {
                    ox = ((rw - b.width()) * 0.5f).coerceAtLeast(0f)
                    oy = fallbackVerticalOffset(rh, b.height())
                }
            }
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx - ox, dy - oy)
            shader?.setLocalMatrix(matrix)
            canvas.drawRect(b, backdropPaint)
            refracted = true
        }

        fillPaint.color = if (refracted) spec.fill else spec.fallbackFill
        if (drawableAlpha < 255) {
            fillPaint.alpha = (Color.alpha(fillPaint.color) * drawableAlpha) / 255
        }
        canvas.drawRect(b, fillPaint)

        if (spec.grainAlpha > 0) {
            grainPaint.alpha = (spec.grainAlpha * drawableAlpha) / 255
            canvas.drawRect(b, grainPaint)
        }

        if (spec.sheenTop != 0 || spec.sheenBottom != 0) {
            if (sheenHeight != b.height()) {
                sheenHeight = b.height()
                sheenPaint.shader = LinearGradient(
                    0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                    spec.sheenTop, spec.sheenBottom, Shader.TileMode.CLAMP,
                )
            }
            sheenPaint.alpha = drawableAlpha
            canvas.drawRect(b, sheenPaint)
        }

        if (spec.indicator != Color.TRANSPARENT) {
            val bar = (2f * density).roundToInt().coerceAtLeast(2)
            indicatorPaint.color = spec.indicator
            if (drawableAlpha < 255) {
                indicatorPaint.alpha = (Color.alpha(spec.indicator) * drawableAlpha) / 255
            }
            canvas.drawRect(b.left.toFloat(), (b.bottom - bar).toFloat(), b.right.toFloat(), b.bottom.toFloat(), indicatorPaint)
        }

        val edge = activeFocusEdge
        if (edge != Color.TRANSPARENT) {
            strokePaint.color = edge
            if (drawableAlpha < 255) {
                strokePaint.alpha = (Color.alpha(edge) * drawableAlpha) / 255
            }
            val half = strokePaint.strokeWidth * 0.5f
            canvas.drawRect(
                b.left + half,
                b.top + half,
                b.right - half,
                b.bottom - half,
                strokePaint,
            )
        }
    }

    private fun fallbackVerticalOffset(rootHeight: Int, height: Int): Float =
        when (dialogGravity and Gravity.VERTICAL_GRAVITY_MASK) {
            Gravity.BOTTOM -> (rootHeight - height - 18f * density).coerceAtLeast(0f)
            Gravity.TOP -> 0f
            else -> ((rootHeight - height) * 0.5f).coerceAtLeast(0f)
        }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        sheenHeight = -1
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        backdropPaint.alpha = drawableAlpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Draws a sharp square focus border strictly while android.R.attr.state_focused is active. */
internal class HomeFocusFrameDrawable(
    density: Float,
    private var edgeColor: Int,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.5f * density).roundToInt().coerceAtLeast(2).toFloat()
        color = edgeColor
    }
    private var focused = false

    fun setEdgeColor(color: Int) {
        if (edgeColor != color) {
            edgeColor = color
            paint.color = color
            invalidateSelf()
        }
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val next = android.R.attr.state_focused in state
        if (next == focused) return false
        focused = next
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        if (!focused || edgeColor == Color.TRANSPARENT || bounds.isEmpty) return
        val half = paint.strokeWidth * 0.5f
        canvas.drawRect(
            bounds.left + half,
            bounds.top + half,
            bounds.right - half,
            bounds.bottom - half,
            paint,
        )
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

internal object HomeGlass {
    internal const val MAX_WINDOW_BLUR_PX = 120
    private const val GRAIN_SIZE = 64
    private var grainShader: BitmapShader? = null

    /** Native-resolution deterministic frosted micro-grain shader (tiled 1:1 with screen pixels). */
    fun frostGrainShader(): BitmapShader {
        grainShader?.let { return it }
        val bmp = Bitmap.createBitmap(GRAIN_SIZE, GRAIN_SIZE, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(GRAIN_SIZE * GRAIN_SIZE)
        var state = 0x5f3759df
        for (i in pixels.indices) {
            state = state xor (state shl 13)
            state = state xor (state ushr 17)
            state = state xor (state shl 5)
            val v = state and 0xff
            pixels[i] = (v shl 24) or 0x00ffffff
        }
        bmp.setPixels(pixels, 0, GRAIN_SIZE, 0, 0, GRAIN_SIZE, GRAIN_SIZE)
        return BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also { grainShader = it }
    }

    /** Optimal 3-pass separable box-blur radii approximating a Gaussian of standard deviation [sigmaPx]. */
    fun boxBlurRadii(sigmaPx: Float, passes: Int = 3): IntArray {
        if (passes <= 0 || sigmaPx <= 0.35f) return IntArray(0)
        val targetVar = (sigmaPx * sigmaPx).toDouble()
        val base = floor(sqrt(targetVar + 0.25) - 0.5).toInt().coerceAtLeast(0)
        var bestCount = 0
        var bestErr = Double.MAX_VALUE
        for (hiCount in 0..passes) {
            val loCount = passes - hiCount
            val variance = (loCount * base * (base + 1) + hiCount * (base + 1) * (base + 2)) / 3.0
            val err = abs(variance - targetVar)
            if (err < bestErr) {
                bestErr = err
                bestCount = hiCount
            }
        }
        return IntArray(passes) { index -> if (index < bestCount) base + 1 else base }
    }

    /** Multi-pass separable box blur (Gaussian approximation) with optional vibrancy lift. */
    fun blurPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int = 7,
        passes: Int = 3,
        vibrancy: Float = 1.16f,
    ) {
        val radii = if (radius > 0 && passes > 0) IntArray(passes) { radius } else IntArray(0)
        blurPixels(pixels, width, height, radii, vibrancy)
    }

    fun blurPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        radii: IntArray,
        vibrancy: Float = 1.24f,
    ) {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return
        val maxX = width - 1
        val maxY = height - 1
        var tmp: IntArray? = null
        for (rawRadius in radii) {
            val r = rawRadius.coerceAtLeast(0)
            if (r == 0) continue
            val scratch = tmp ?: IntArray(width * height).also { tmp = it }
            val div = 2 * r + 1
            val half = div / 2
            for (y in 0 until height) {
                val row = y * width
                var sumR = 0
                var sumG = 0
                var sumB = 0
                val first = pixels[row]
                sumR += ((first ushr 16) and 0xff) * (r + 1)
                sumG += ((first ushr 8) and 0xff) * (r + 1)
                sumB += (first and 0xff) * (r + 1)
                for (i in 1..r) {
                    val p = pixels[row + i.coerceAtMost(maxX)]
                    sumR += (p ushr 16) and 0xff
                    sumG += (p ushr 8) and 0xff
                    sumB += p and 0xff
                }
                for (x in 0 until width) {
                    scratch[row + x] = 0xff000000.toInt() or
                        (((sumR + half) / div) shl 16) or
                        (((sumG + half) / div) shl 8) or
                        ((sumB + half) / div)
                    val add = pixels[row + (x + r + 1).coerceAtMost(maxX)]
                    val sub = pixels[row + (x - r).coerceAtLeast(0)]
                    sumR += ((add ushr 16) and 0xff) - ((sub ushr 16) and 0xff)
                    sumG += ((add ushr 8) and 0xff) - ((sub ushr 8) and 0xff)
                    sumB += (add and 0xff) - (sub and 0xff)
                }
            }
            for (x in 0 until width) {
                var sumR = 0
                var sumG = 0
                var sumB = 0
                val first = scratch[x]
                sumR += ((first ushr 16) and 0xff) * (r + 1)
                sumG += ((first ushr 8) and 0xff) * (r + 1)
                sumB += (first and 0xff) * (r + 1)
                for (i in 1..r) {
                    val p = scratch[i.coerceAtMost(maxY) * width + x]
                    sumR += (p ushr 16) and 0xff
                    sumG += (p ushr 8) and 0xff
                    sumB += p and 0xff
                }
                for (y in 0 until height) {
                    pixels[y * width + x] = 0xff000000.toInt() or
                        (((sumR + half) / div) shl 16) or
                        (((sumG + half) / div) shl 8) or
                        ((sumB + half) / div)
                    val add = scratch[(y + r + 1).coerceAtMost(maxY) * width + x]
                    val sub = scratch[(y - r).coerceAtLeast(0) * width + x]
                    sumR += ((add ushr 16) and 0xff) - ((sub ushr 16) and 0xff)
                    sumG += ((add ushr 8) and 0xff) - ((sub ushr 8) and 0xff)
                    sumB += (add and 0xff) - (sub and 0xff)
                }
            }
        }
        if (vibrancy != 1f) {
            for (i in 0 until width * height) {
                val p = pixels[i]
                val pr = (p ushr 16) and 0xff
                val pg = (p ushr 8) and 0xff
                val pb = p and 0xff
                val luma = (77 * pr + 150 * pg + 29 * pb) ushr 8
                val nr = (luma + (pr - luma) * vibrancy).roundToInt().coerceIn(0, 255)
                val ng = (luma + (pg - luma) * vibrancy).roundToInt().coerceIn(0, 255)
                val nb = (luma + (pb - luma) * vibrancy).roundToInt().coerceIn(0, 255)
                pixels[i] = 0xff000000.toInt() or (nr shl 16) or (ng shl 8) or nb
            }
        }
    }

    internal data class CropRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** Compute the exact CENTER_CROP source rect of a [srcW]×[srcH] wallpaper inside a [viewW]×[viewH] viewport. */
    fun centerCropRect(srcW: Int, srcH: Int, viewW: Int, viewH: Int): CropRect {
        val sw = srcW.coerceAtLeast(1)
        val sh = srcH.coerceAtLeast(1)
        val vw = viewW.coerceAtLeast(1)
        val vh = viewH.coerceAtLeast(1)
        val scale = maxOf(vw.toDouble() / sw, vh.toDouble() / sh)
        val cropW = (vw / scale).roundToInt().coerceIn(1, sw)
        val cropH = (vh / scale).roundToInt().coerceIn(1, sh)
        val left = (sw - cropW) / 2
        val top = (sh - cropH) / 2
        return CropRect(left, top, left + cropW, top + cropH)
    }

    /** Crop a wallpaper to the exact viewport aspect ratio first, then apply a dp-calibrated Gaussian blur.
     * Prevents ultrawide 16:9 / 21:9 wallpapers from over-blurring into flat solid slabs on portrait screens. */
    fun blurViewport(
        source: Bitmap,
        viewWidth: Int,
        viewHeight: Int,
        density: Float,
        sigmaDp: Float = 9.5f,
        vibrancy: Float = 1.28f,
        maxSide: Int = 360,
    ): Bitmap {
        val vw = viewWidth.coerceAtLeast(1)
        val vh = viewHeight.coerceAtLeast(1)
        val dens = density.coerceAtLeast(0.5f)
        val widthDp = vw / dens
        val heightDp = vh / dens
        val desiredScale = minOf(0.5f, maxSide.toFloat() / maxOf(widthDp, heightDp).coerceAtLeast(1f))
        val tw = (widthDp * desiredScale).roundToInt().coerceAtLeast(1)
        val th = (heightDp * desiredScale).roundToInt().coerceAtLeast(1)
        val srcRect = centerCropRect(source.width, source.height, vw, vh)
        val readable = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }
        val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            readable,
            Rect(srcRect.left, srcRect.top, srcRect.right, srcRect.bottom),
            Rect(0, 0, tw, th),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        if (readable !== source) readable.recycle()
        val actualPxPerDp = tw / widthDp.coerceAtLeast(1f)
        val radii = boxBlurRadii(sigmaDp * actualPxPerDp, passes = 3)
        val pixels = IntArray(tw * th)
        out.getPixels(pixels, 0, tw, 0, 0, tw, th)
        blurPixels(pixels, tw, th, radii, vibrancy)
        out.setPixels(pixels, 0, tw, 0, 0, tw, th)
        return out
    }

    /** Capture and blur a live host window for modal sheets whenever OS cross-window blur is unavailable. */
    fun captureBackdrop(
        root: View,
        density: Float,
        sigmaDp: Float = 12.5f,
        vibrancy: Float = 1.20f,
        maxSide: Int = 360,
        fallbackBaseColor: Int = Color.TRANSPARENT,
    ): HomeBackdrop? {
        val vw = root.width
        val vh = root.height
        if (vw <= 0 || vh <= 0) return null
        return runCatching {
            val dens = density.coerceAtLeast(0.5f)
            val widthDp = vw / dens
            val heightDp = vh / dens
            val desiredScale = minOf(0.5f, maxSide.toFloat() / maxOf(widthDp, heightDp).coerceAtLeast(1f))
            val tw = (widthDp * desiredScale).roundToInt().coerceAtLeast(1)
            val th = (heightDp * desiredScale).roundToInt().coerceAtLeast(1)
            val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            if (fallbackBaseColor != Color.TRANSPARENT) {
                canvas.drawColor(fallbackBaseColor or 0xff000000.toInt())
            }
            canvas.scale(tw.toFloat() / vw, th.toFloat() / vh)
            root.draw(canvas)
            val actualPxPerDp = tw / widthDp.coerceAtLeast(1f)
            val radii = boxBlurRadii(sigmaDp * actualPxPerDp, passes = 3)
            val pixels = IntArray(tw * th)
            out.getPixels(pixels, 0, tw, 0, 0, tw, th)
            blurPixels(pixels, tw, th, radii, vibrancy)
            out.setPixels(pixels, 0, tw, 0, 0, tw, th)
            HomeBackdrop(root).apply { update(out) }
        }.getOrNull()
    }

    fun crossWindowBlurEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        return runCatching {
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
        }.getOrDefault(false)
    }
}

internal fun Window.applyHomeBlur(density: Float, behindDp: Int = 16, surfaceDp: Int = 28) {
    setFormat(PixelFormat.TRANSLUCENT)
    setElevation(0f)
    if (Build.VERSION.SDK_INT < 31) return
    runCatching {
        addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        attributes = attributes.apply {
            blurBehindRadius = (behindDp * density).roundToInt().coerceIn(0, HomeGlass.MAX_WINDOW_BLUR_PX)
        }
        setBackgroundBlurRadius((surfaceDp * density).roundToInt().coerceIn(0, HomeGlass.MAX_WINDOW_BLUR_PX))
    }
}

/** Toggle live SurfaceFlinger blur behind a FLAG_SHOW_WALLPAPER activity window.
 * Uses FLAG_BLUR_BEHIND + blurBehindRadius (honored by WindowState.applyDims even when
 * windowIsTranslucent is false) with dimAmount = 0 so only our Omarchy glass tint shades the surface. */
internal fun Window.setSystemWallpaperBlur(radiusPx: Int) {
    if (Build.VERSION.SDK_INT < 31) return
    runCatching {
        val clamped = radiusPx.coerceIn(0, HomeGlass.MAX_WINDOW_BLUR_PX)
        attributes = attributes.apply {
            if (clamped > 0) {
                flags = (flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND) and
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                dimAmount = 0f
                blurBehindRadius = clamped
            } else {
                flags = flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                blurBehindRadius = 0
            }
        }
        setBackgroundBlurRadius(0)
    }
}

/** Apply frosted glass directly onto a modal window background so Android 12+ setBackgroundBlurRadius
 * activates on hardware, and seamlessly refract [hostBackdrop] when cross-window blur is unavailable. */
internal fun Window.applyDialogGlass(
    context: Context,
    colors: HomeTheme,
    hostBackdrop: HomeBackdrop? = null,
    gravityHint: Int = Gravity.CENTER,
) {
    val density = context.resources.displayMetrics.density
    val liveBlur = HomeGlass.crossWindowBlurEnabled(context)
    val fallbackBackdrop = if (liveBlur) null else hostBackdrop
    applyHomeBlur(density)
    setBackgroundDrawable(
        HomeGlassDrawable(
            density = density,
            spec = colors.glassSpec(
                HomeGlassTier.DIALOG,
                hasBackdrop = fallbackBackdrop != null,
                crossWindowBlur = liveBlur,
            ),
            host = decorView,
            backdrop = fallbackBackdrop,
            dialogGravity = gravityHint,
        ),
    )
    fallbackBackdrop?.attach(decorView)
}

internal fun View.invalidateGlassTree() {
    if (background is HomeGlassDrawable) invalidate()
    if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).invalidateGlassTree()
    }
}

internal fun View.applyGlass(
    colors: HomeTheme,
    tier: HomeGlassTier,
    backdrop: HomeBackdrop? = null,
    forcedFocus: Boolean = false,
    forcedEdge: Int = Color.TRANSPARENT,
    crossWindowBlur: Boolean = true,
): HomeGlassDrawable {
    val drawable = HomeGlassDrawable(
        density = resources.displayMetrics.density,
        spec = colors.glassSpec(tier, hasBackdrop = backdrop != null, crossWindowBlur = crossWindowBlur),
        host = this,
        backdrop = backdrop,
        forcedFocus = forcedFocus,
        forcedEdge = forcedEdge,
    )
    backdrop?.attach(this)
    if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    background = drawable
    return drawable
}

internal fun View.applyGlassSpec(
    spec: HomeGlassSpec,
    backdrop: HomeBackdrop? = null,
    forcedFocus: Boolean = false,
    forcedEdge: Int = Color.TRANSPARENT,
): HomeGlassDrawable {
    val drawable = HomeGlassDrawable(
        density = resources.displayMetrics.density,
        spec = spec,
        host = this,
        backdrop = backdrop,
        forcedFocus = forcedFocus,
        forcedEdge = forcedEdge,
    )
    backdrop?.attach(this)
    if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    background = drawable
    return drawable
}

/** Combine square touch ripple with a focus-only square Omarchy border for borderless icon controls. */
internal fun Context.homeFocusForeground(rippleColor: Int, focusEdge: Int): Drawable {
    val ripple = RippleDrawable(ColorStateList.valueOf(rippleColor), null, Color.WHITE.toDrawable())
    if (focusEdge == Color.TRANSPARENT) return ripple
    return LayerDrawable(arrayOf(ripple, HomeFocusFrameDrawable(resources.displayMetrics.density, focusEdge)))
}
