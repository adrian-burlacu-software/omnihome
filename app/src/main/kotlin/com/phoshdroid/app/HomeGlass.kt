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
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.drawable.toDrawable
import java.lang.ref.WeakReference
import kotlin.math.pow
import kotlin.math.roundToInt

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
)

internal fun HomeTheme.glassSpec(
    tier: HomeGlassTier,
    hasBackdrop: Boolean = false,
    crossWindowBlur: Boolean = true,
): HomeGlassSpec {
    val light = isLight
    return when (tier) {
        HomeGlassTier.CHROME -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 182 else 160),
            fallbackFill = homeAlpha(background, if (light) 216 else 204),
            sheenTop = if (light) 0x42ffffff else 0x1effffff,
            sheenBottom = if (light) 0x0cffffff else 0x05ffffff,
            focusEdge = accent,
        )
        HomeGlassTier.SHEET -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 204 else 188),
            fallbackFill = homeAlpha(background, if (light) 224 else 216),
            sheenTop = if (light) 0x30ffffff else 0x12ffffff,
            sheenBottom = if (light) 0x08ffffff else 0x02ffffff,
            focusEdge = Color.TRANSPARENT,
        )
        HomeGlassTier.DIALOG -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) (if (crossWindowBlur) 222 else 242) else (if (crossWindowBlur) 216 else 240)),
            fallbackFill = homeAlpha(background, if (light) 242 else 240),
            sheenTop = if (light) 0x30ffffff else 0x0effffff,
            sheenBottom = if (light) 0x08ffffff else 0x02ffffff,
            focusEdge = Color.TRANSPARENT,
        )
        HomeGlassTier.CARD -> HomeGlassSpec(
            fill = if (light) homeAlpha(background, 192) else homeAlpha(panel, 138),
            fallbackFill = if (light) homeAlpha(background, 208) else homeAlpha(panel, 158),
            sheenTop = if (light) 0x34ffffff else 0x12ffffff,
            sheenBottom = if (light) 0x08ffffff else 0x03ffffff,
            focusEdge = accent,
        )
        HomeGlassTier.CONTROL -> HomeGlassSpec(
            fill = if (light) homeAlpha(panel, 198) else homeAlpha(homeBlend(panel, foreground, 0.11f), 164),
            fallbackFill = if (light) homeAlpha(panel, 212) else homeAlpha(homeBlend(panel, foreground, 0.11f), 180),
            sheenTop = if (light) 0x28ffffff else 0x14ffffff,
            sheenBottom = if (light) 0x06ffffff else 0x03ffffff,
            focusEdge = accent,
        )
        HomeGlassTier.TILE -> HomeGlassSpec(
            fill = if (hasBackdrop) {
                homeAlpha(if (light) background else panel, if (light) 172 else 148)
            } else {
                homeAlpha(if (light) background else homeBlend(panel, foreground, 0.08f), if (light) 168 else 132)
            },
            fallbackFill = homeAlpha(if (light) background else homeBlend(panel, foreground, 0.08f), if (light) 186 else 156),
            sheenTop = if (light) 0x38ffffff else 0x18ffffff,
            sheenBottom = if (light) 0x0affffff else 0x04ffffff,
            focusEdge = accent,
        )
        HomeGlassTier.PILL -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 156 else 136),
            fallbackFill = homeAlpha(background, if (light) 178 else 164),
            sheenTop = if (light) 0x28ffffff else 0x10ffffff,
            sheenBottom = 0,
            focusEdge = Color.TRANSPARENT,
        )
        HomeGlassTier.ACTIVE_TAB -> HomeGlassSpec(
            fill = homeAlpha(homeBlend(background, accent, if (light) 0.14f else 0.18f), if (light) 208 else 198),
            fallbackFill = homeAlpha(homeBlend(background, accent, if (light) 0.14f else 0.18f), if (light) 220 else 212),
            sheenTop = if (light) 0x3cffffff else 0x1effffff,
            sheenBottom = if (light) 0x08ffffff else 0x04ffffff,
            indicator = accent,
            focusEdge = accent,
        )
    }
}

internal fun HomeTheme.tintedTileSpec(tintColor: Int, hasBackdrop: Boolean): HomeGlassSpec {
    val light = isLight
    val blended = homeBlend(background, tintColor, if (light) 0.11f else 0.14f)
    return HomeGlassSpec(
        fill = homeAlpha(blended, if (hasBackdrop) (if (light) 186 else 164) else (if (light) 172 else 152)),
        fallbackFill = homeAlpha(blended, if (light) 196 else 178),
        sheenTop = if (light) 0x40ffffff else 0x1effffff,
        sheenBottom = if (light) 0x0cffffff else 0x05ffffff,
        focusEdge = accent,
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
    )
}

/** Shared per-activity blurred wallpaper state so every floating glass sheet refracts the exact backdrop. */
internal class HomeBackdrop(val root: View) {
    var bitmap: Bitmap? = null
        private set
    private val views = mutableListOf<WeakReference<View>>()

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

/** Square frosted glass drawable: blurred wallpaper refraction + translucent theme tint + frost sheen,
 * borderless at rest and drawing a sharp square accent border strictly on focus. */
internal class HomeGlassDrawable(
    private val density: Float,
    private val spec: HomeGlassSpec,
    private val host: View? = null,
    private val backdrop: HomeBackdrop? = null,
    private val forcedFocus: Boolean = false,
    private val forcedEdge: Int = Color.TRANSPARENT,
) : Drawable() {
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val fillPaint = Paint()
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
        val root = backdrop?.root
        if (bmp != null && !bmp.isRecycled && view != null && root != null && root.width > 0 && root.height > 0) {
            if (shaderBitmap !== bmp) {
                shaderBitmap = bmp
                shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                backdropPaint.shader = shader
            }
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val rw = root.width.toFloat()
            val rh = root.height.toFloat()
            val scale = maxOf(rw / bw, rh / bh)
            val dx = (rw - bw * scale) * 0.5f
            val dy = (rh - bh * scale) * 0.5f
            root.getLocationInWindow(rootLoc)
            view.getLocationInWindow(viewLoc)
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx - (viewLoc[0] - rootLoc[0]), dy - (viewLoc[1] - rootLoc[1]))
            shader?.setLocalMatrix(matrix)
            canvas.drawRect(b, backdropPaint)
            refracted = true
        }

        fillPaint.color = if (refracted) spec.fill else spec.fallbackFill
        canvas.drawRect(b, fillPaint)

        if (spec.sheenTop != 0 || spec.sheenBottom != 0) {
            if (sheenHeight != b.height()) {
                sheenHeight = b.height()
                sheenPaint.shader = LinearGradient(
                    0f, b.top.toFloat(), 0f, b.bottom.toFloat(),
                    spec.sheenTop, spec.sheenBottom, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(b, sheenPaint)
        }

        if (spec.indicator != Color.TRANSPARENT) {
            val bar = (2f * density).roundToInt().coerceAtLeast(2)
            indicatorPaint.color = spec.indicator
            canvas.drawRect(b.left.toFloat(), (b.bottom - bar).toFloat(), b.right.toFloat(), b.bottom.toFloat(), indicatorPaint)
        }

        val edge = activeFocusEdge
        if (edge != Color.TRANSPARENT) {
            strokePaint.color = edge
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

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        sheenHeight = -1
    }

    override fun setAlpha(alpha: Int) {
        backdropPaint.alpha = alpha
        fillPaint.alpha = alpha
        sheenPaint.alpha = alpha
        indicatorPaint.alpha = alpha
        strokePaint.alpha = alpha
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
    /** Three-pass separable box blur (Gaussian approximation) with optional vibrancy lift. */
    fun blurPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int = 7,
        passes: Int = 3,
        vibrancy: Float = 1.16f,
    ) {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return
        val r = radius.coerceAtLeast(0)
        if (r > 0 && passes > 0) {
            val tmp = IntArray(width * height)
            val div = 2 * r + 1
            val half = div / 2
            val maxX = width - 1
            val maxY = height - 1
            repeat(passes) {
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
                        tmp[row + x] = 0xff000000.toInt() or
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
                    val first = tmp[x]
                    sumR += ((first ushr 16) and 0xff) * (r + 1)
                    sumG += ((first ushr 8) and 0xff) * (r + 1)
                    sumB += (first and 0xff) * (r + 1)
                    for (i in 1..r) {
                        val p = tmp[i.coerceAtMost(maxY) * width + x]
                        sumR += (p ushr 16) and 0xff
                        sumG += (p ushr 8) and 0xff
                        sumB += p and 0xff
                    }
                    for (y in 0 until height) {
                        pixels[y * width + x] = 0xff000000.toInt() or
                            (((sumR + half) / div) shl 16) or
                            (((sumG + half) / div) shl 8) or
                            ((sumB + half) / div)
                        val add = tmp[(y + r + 1).coerceAtMost(maxY) * width + x]
                        val sub = tmp[(y - r).coerceAtLeast(0) * width + x]
                        sumR += ((add ushr 16) and 0xff) - ((sub ushr 16) and 0xff)
                        sumG += ((add ushr 8) and 0xff) - ((sub ushr 8) and 0xff)
                        sumB += (add and 0xff) - (sub and 0xff)
                    }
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

    /** Downsample and blur a wallpaper bitmap off the main thread for frosted glass refraction. */
    fun blurBitmap(
        source: Bitmap,
        maxSide: Int = 220,
        radius: Int = 7,
        passes: Int = 3,
        vibrancy: Float = 1.16f,
    ): Bitmap {
        val sw = source.width.coerceAtLeast(1)
        val sh = source.height.coerceAtLeast(1)
        val scale = minOf(1f, maxSide.toFloat() / maxOf(sw, sh))
        val tw = (sw * scale).roundToInt().coerceAtLeast(1)
        val th = (sh * scale).roundToInt().coerceAtLeast(1)
        val readable = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }
        val scaled = if (readable.width == tw && readable.height == th) {
            readable.copy(Bitmap.Config.ARGB_8888, true)
        } else {
            Bitmap.createScaledBitmap(readable, tw, th, true).let {
                if (it.config == Bitmap.Config.ARGB_8888 && it.isMutable) it
                else {
                    val copy = it.copy(Bitmap.Config.ARGB_8888, true)
                    it.recycle()
                    copy
                }
            }
        }
        if (readable !== source) readable.recycle()
        val pixels = IntArray(tw * th)
        scaled.getPixels(pixels, 0, tw, 0, 0, tw, th)
        blurPixels(pixels, tw, th, radius, passes, vibrancy)
        scaled.setPixels(pixels, 0, tw, 0, 0, tw, th)
        return scaled
    }

    fun crossWindowBlurEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        return runCatching {
            context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled == true
        }.getOrDefault(false)
    }
}

internal fun Window.applyHomeBlur(density: Float, behindDp: Int = 18, surfaceDp: Int = 24) {
    if (Build.VERSION.SDK_INT < 31) return
    runCatching {
        addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        attributes = attributes.apply {
            blurBehindRadius = (behindDp * density).roundToInt()
        }
        setBackgroundBlurRadius((surfaceDp * density).roundToInt())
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
