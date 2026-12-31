package com.phoshdroid.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.drawable.toDrawable
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Glass tiers keep every Omarchy surface flat, square, borderless at rest, and sharp on focus. */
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

/** Per-view hardware background-blur backends exposed as public framework SDK APIs on OEM ROMs. */
internal enum class LiveViewBlurBackend {
    NONE,
    SAMSUNG,
    XIAOMI,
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
            fill = homeAlpha(background, if (light) 148 else 116),
            fallbackFill = homeAlpha(background, if (light) 206 else 188),
            focusEdge = accent,
        )
        HomeGlassTier.SHEET -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 168 else 144),
            fallbackFill = homeAlpha(
                background,
                if (crossWindowBlur) (if (light) 168 else 144) else (if (light) 218 else 208),
            ),
            focusEdge = Color.TRANSPARENT,
        )
        HomeGlassTier.DIALOG -> HomeGlassSpec(
            fill = homeAlpha(
                background,
                if (hasBackdrop || crossWindowBlur) (if (light) 182 else 156) else (if (light) 240 else 234),
            ),
            fallbackFill = homeAlpha(
                background,
                if (crossWindowBlur) (if (light) 182 else 156) else (if (light) 240 else 234),
            ),
            focusEdge = Color.TRANSPARENT,
        )
        HomeGlassTier.CARD -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 162 else 136),
            fallbackFill = homeAlpha(if (light) background else panel, if (light) 196 else 164),
            focusEdge = accent,
        )
        HomeGlassTier.CONTROL -> HomeGlassSpec(
            fill = if (hasBackdrop) {
                homeAlpha(if (light) background else homeBlend(background, foreground, 0.10f), if (light) 162 else 128)
            } else {
                homeAlpha(if (light) homeBlend(panel, foreground, 0.04f) else homeBlend(background, foreground, 0.15f), if (light) 136 else 130)
            },
            fallbackFill = homeAlpha(
                if (light) homeBlend(panel, foreground, 0.04f) else homeBlend(background, foreground, 0.15f),
                if (light) 136 else 130,
            ),
            focusEdge = accent,
        )
        HomeGlassTier.TILE -> HomeGlassSpec(
            fill = if (hasBackdrop) {
                homeAlpha(if (light) background else panel, if (light) 136 else 104)
            } else {
                homeAlpha(if (light) background else homeBlend(background, foreground, 0.14f), if (light) 144 else 122)
            },
            fallbackFill = homeAlpha(
                if (light) background else homeBlend(background, foreground, 0.14f),
                if (light) 152 else 128,
            ),
            focusEdge = accent,
        )
        HomeGlassTier.PILL -> HomeGlassSpec(
            fill = homeAlpha(background, if (light) 152 else 124),
            fallbackFill = homeAlpha(background, if (light) 178 else 160),
            focusEdge = Color.TRANSPARENT,
        )
        HomeGlassTier.ACTIVE_TAB -> HomeGlassSpec(
            fill = homeAlpha(
                homeBlend(background, accent, if (light) 0.16f else 0.22f),
                if (hasBackdrop) (if (light) 176 else 154) else (if (light) 184 else 160),
            ),
            fallbackFill = homeAlpha(
                homeBlend(background, accent, if (light) 0.16f else 0.22f),
                if (light) 184 else 160,
            ),
            indicator = accent,
            focusEdge = accent,
        )
    }
}

internal fun HomeTheme.tintedTileSpec(tintColor: Int, hasBackdrop: Boolean): HomeGlassSpec {
    val light = isLight
    val blended = homeBlend(background, tintColor, if (light) 0.12f else 0.16f)
    return HomeGlassSpec(
        fill = homeAlpha(blended, if (hasBackdrop) (if (light) 150 else 120) else (if (light) 152 else 126)),
        fallbackFill = homeAlpha(blended, if (light) 164 else 142),
        focusEdge = accent,
    )
}

internal fun HomeTheme.accentButtonSpec(fillColor: Int = accent): HomeGlassSpec = HomeGlassSpec(
    fill = homeAlpha(fillColor, 240),
    fallbackFill = homeAlpha(fillColor, 246),
    focusEdge = homeFocusBorder(fillColor, this),
)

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

/** Flat square frosted glass drawable: viewport-calibrated blurred refraction + uniform flat theme tint,
 * borderless at rest with a sharp square accent border strictly on focus. */
internal class HomeGlassDrawable(
    private val density: Float,
    private val spec: HomeGlassSpec,
    private val host: View? = null,
    private val backdrop: HomeBackdrop? = null,
    private val forcedFocus: Boolean = false,
    private val forcedEdge: Int = Color.TRANSPARENT,
    private val dialogGravity: Int = Gravity.CENTER,
    private val liveBackdrop: Boolean = false,
) : Drawable() {
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val fillPaint = Paint()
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
            val root = backdrop.root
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

        fillPaint.color = if (refracted || liveBackdrop) spec.fill else spec.fallbackFill
        if (drawableAlpha < 255) {
            fillPaint.alpha = (Color.alpha(fillPaint.color) * drawableAlpha) / 255
        }
        canvas.drawRect(b, fillPaint)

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

/** Draws only the active-tab bar and focus border on foreground when a platform blur owns view.background. */
internal class HomeGlassEdgeDrawable(
    private val density: Float,
    private val indicator: Int,
    private val focusEdge: Int,
    private val forcedFocus: Boolean = false,
    private val forcedEdge: Int = Color.TRANSPARENT,
) : Drawable() {
    private val indicatorPaint = Paint()
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.5f * density).roundToInt().coerceAtLeast(2).toFloat()
    }
    private var focused = false
    private var drawableAlpha = 255

    private val activeFocusEdge: Int
        get() = when {
            forcedEdge != Color.TRANSPARENT -> forcedEdge
            forcedFocus -> focusEdge
            focused -> focusEdge
            else -> Color.TRANSPARENT
        }

    override fun isStateful(): Boolean = focusEdge != Color.TRANSPARENT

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
        if (indicator != Color.TRANSPARENT) {
            val bar = (2f * density).roundToInt().coerceAtLeast(2)
            indicatorPaint.color = indicator
            if (drawableAlpha < 255) {
                indicatorPaint.alpha = (Color.alpha(indicator) * drawableAlpha) / 255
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
            canvas.drawRect(b.left + half, b.top + half, b.right - half, b.bottom - half, strokePaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        indicatorPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private class HomeGlassForegroundLayer(
    val base: Drawable?,
    val overlay: HomeGlassEdgeDrawable,
) : LayerDrawable(if (base != null) arrayOf(base, overlay) else arrayOf(overlay))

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
    private val ZERO_CORNERS = floatArrayOf(0f, 0f, 0f, 0f)

    private class SamsungBlurApi(
        val builderCtor: Constructor<*>,
        val setRadius: Method,
        val setBackgroundColor: Method,
        val setCornerRadius: Method,
        val build: Method,
        val semSetBlurInfo: Method,
    )

    private class XiaomiBlurApi(
        val setBackgroundBlur: Method,
    )

    private val samsungBlurApi: SamsungBlurApi? by lazy(::loadSamsungBlurApi)
    private val samsungFeatureSupported: Boolean by lazy(::loadSamsungFeatureSupported)
    private val xiaomiBlurApi: XiaomiBlurApi? by lazy(::loadXiaomiBlurApi)

    @SuppressLint("PrivateApi")
    private fun loadSamsungBlurApi(): SamsungBlurApi? {
        if (Build.VERSION.SDK_INT < 31) return null
        return runCatching {
            val infoClass = Class.forName("android.view.SemBlurInfo")
            val builderClass = Class.forName("android.view.SemBlurInfo\$Builder")
            SamsungBlurApi(
                builderCtor = builderClass.getConstructor(Int::class.javaPrimitiveType),
                setRadius = builderClass.getMethod("setRadius", Int::class.javaPrimitiveType),
                setBackgroundColor = builderClass.getMethod("setBackgroundColor", Int::class.javaPrimitiveType),
                setCornerRadius = builderClass.getMethod("setBackgroundCornerRadius", Float::class.javaPrimitiveType),
                build = builderClass.getMethod("build"),
                semSetBlurInfo = View::class.java.getMethod("semSetBlurInfo", infoClass),
            )
        }.getOrNull()
    }

    @SuppressLint("PrivateApi")
    private fun loadSamsungFeatureSupported(): Boolean {
        if (samsungBlurApi == null) return false
        return runCatching {
            val floatingClass = Class.forName("com.samsung.android.feature.SemFloatingFeature")
            val instance = floatingClass.getMethod("getInstance").invoke(null) ?: return false
            val getBoolean = floatingClass.getMethod("getBoolean", String::class.java)
            getBoolean.invoke(instance, "SEC_FLOATING_FEATURE_GRAPHICS_SUPPORT_3D_SURFACE_TRANSITION_FLAG") == true
        }.getOrDefault(false)
    }

    @SuppressLint("PrivateApi")
    private fun loadXiaomiBlurApi(): XiaomiBlurApi? {
        if (Build.VERSION.SDK_INT < 31) return null
        return runCatching {
            XiaomiBlurApi(
                setBackgroundBlur = View::class.java.getMethod(
                    "setBackgroundBlur",
                    Int::class.javaPrimitiveType,
                    FloatArray::class.java,
                ),
            )
        }.getOrNull()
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

    private fun samsungReduceTransparencyEnabled(context: Context): Boolean = runCatching {
        Settings.System.getInt(context.contentResolver, "accessibility_reduce_transparency", 0) != 0
    }.getOrDefault(false)

    /** Detect active per-view live background-blur backend (Samsung One UI SemBlurInfo or Xiaomi HyperOS). */
    fun liveViewBlurBackend(context: Context): LiveViewBlurBackend {
        if (Build.VERSION.SDK_INT < 31) return LiveViewBlurBackend.NONE
        if (samsungFeatureSupported && !samsungReduceTransparencyEnabled(context)) {
            return LiveViewBlurBackend.SAMSUNG
        }
        if (xiaomiBlurApi != null && crossWindowBlurEnabled(context)) {
            return LiveViewBlurBackend.XIAOMI
        }
        return LiveViewBlurBackend.NONE
    }

    fun perViewLiveBlurEnabled(context: Context): Boolean =
        liveViewBlurBackend(context) != LiveViewBlurBackend.NONE

    fun dialogLiveBlurEnabled(context: Context): Boolean =
        crossWindowBlurEnabled(context) || liveViewBlurBackend(context) == LiveViewBlurBackend.SAMSUNG

    /** Calibrated live hardware blur radius in SurfaceFlinger pixels for each tier and backend. */
    fun liveBlurRadiusPx(tier: HomeGlassTier, density: Float, backend: LiveViewBlurBackend): Int {
        val dens = density.coerceAtLeast(0.5f)
        return when (backend) {
            LiveViewBlurBackend.SAMSUNG -> when (tier) {
                HomeGlassTier.CHROME, HomeGlassTier.TILE, HomeGlassTier.PILL ->
                    (36f * dens).roundToInt().coerceIn(54, 130)
                HomeGlassTier.SHEET, HomeGlassTier.DIALOG, HomeGlassTier.CARD,
                HomeGlassTier.CONTROL, HomeGlassTier.ACTIVE_TAB ->
                    (64f * dens).roundToInt().coerceIn(96, 220)
            }
            LiveViewBlurBackend.XIAOMI -> when (tier) {
                HomeGlassTier.CHROME, HomeGlassTier.TILE, HomeGlassTier.PILL ->
                    (26f * dens).roundToInt().coerceIn(32, 110)
                HomeGlassTier.SHEET, HomeGlassTier.DIALOG, HomeGlassTier.CARD,
                HomeGlassTier.CONTROL, HomeGlassTier.ACTIVE_TAB ->
                    (48f * dens).roundToInt().coerceIn(64, 180)
            }
            LiveViewBlurBackend.NONE -> 0
        }
    }

    /** Ambient full-screen wallpaper blur radius for Games when System Wallpaper is active. */
    fun liveAmbientBlurRadiusPx(density: Float, backend: LiveViewBlurBackend): Int {
        val dens = density.coerceAtLeast(0.5f)
        return when (backend) {
            LiveViewBlurBackend.SAMSUNG -> (48f * dens).roundToInt().coerceIn(72, 180)
            LiveViewBlurBackend.XIAOMI -> (36f * dens).roundToInt().coerceIn(48, 140)
            LiveViewBlurBackend.NONE -> 0
        }
    }

    /** Apply Samsung One UI public SDK per-view window blur (SemBlurInfo.BLUR_MODE_WINDOW) with flat tint. */
    fun applySamsungViewBlur(view: View, radiusPx: Int, fillColor: Int): Boolean {
        val api = samsungBlurApi ?: return false
        if (radiusPx <= 0) return false
        return runCatching {
            if (view.background is HomeGlassDrawable) view.background = null
            val builder = api.builderCtor.newInstance(0) // SemBlurInfo.BLUR_MODE_WINDOW = 0
            api.setRadius.invoke(builder, radiusPx)
            api.setBackgroundColor.invoke(builder, fillColor)
            api.setCornerRadius.invoke(builder, 0f)
            val info = api.build.invoke(builder) ?: return@runCatching false
            api.semSetBlurInfo.invoke(view, info)
            view.setTag(R.id.home_live_blur_tag, LiveViewBlurBackend.SAMSUNG)
            true
        }.getOrDefault(false)
    }

    /** Apply Xiaomi HyperOS public SDK per-view background blur (wraps BackgroundBlurDrawable behind background). */
    fun applyXiaomiViewBlur(view: View, radiusPx: Int): Boolean {
        val api = xiaomiBlurApi ?: return false
        if (radiusPx <= 0) return false
        clearXiaomiAttachListener(view)
        val applyNow = {
            runCatching {
                api.setBackgroundBlur.invoke(view, radiusPx, ZERO_CORNERS) == true
            }.getOrDefault(false)
        }
        view.setTag(R.id.home_live_blur_tag, LiveViewBlurBackend.XIAOMI)
        if (view.isAttachedToWindow) {
            applyNow()
        } else {
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    applyNow()
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            }
            view.setTag(R.id.home_xiaomi_blur_listener, listener)
            view.addOnAttachStateChangeListener(listener)
        }
        return true
    }

    private fun clearXiaomiAttachListener(view: View) {
        val existing = view.getTag(R.id.home_xiaomi_blur_listener) as? View.OnAttachStateChangeListener
        if (existing != null) {
            view.removeOnAttachStateChangeListener(existing)
            view.setTag(R.id.home_xiaomi_blur_listener, null)
        }
    }

    /** Remove any previously attached platform per-view live blur from [view]. */
    fun clearLiveViewBlur(view: View) {
        clearXiaomiAttachListener(view)
        view.setHomeGlassEdgeOverlay(null)
        when (view.getTag(R.id.home_live_blur_tag) as? LiveViewBlurBackend) {
            LiveViewBlurBackend.SAMSUNG -> {
                runCatching { samsungBlurApi?.semSetBlurInfo?.invoke(view, null) }
            }
            LiveViewBlurBackend.XIAOMI -> {
                if (view.isAttachedToWindow) {
                    runCatching { xiaomiBlurApi?.setBackgroundBlur?.invoke(view, 0, ZERO_CORNERS) }
                }
            }
            null, LiveViewBlurBackend.NONE -> Unit
        }
        view.setTag(R.id.home_live_blur_tag, null)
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
 * windowIsTranslucent is false) with dimAmount = 0 so only our flat Omarchy glass tint shades the surface. */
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

/** Apply flat frosted glass onto a modal window so Android 12+ setBackgroundBlurRadius (AOSP/HyperOS)
 * or SemBlurInfo (Samsung One UI) activates live blur on hardware, and seamlessly refract [hostBackdrop]
 * whenever OS live blur is unavailable. */
internal fun Window.applyDialogGlass(
    context: Context,
    colors: HomeTheme,
    hostBackdrop: HomeBackdrop? = null,
    gravityHint: Int = Gravity.CENTER,
) {
    val density = context.resources.displayMetrics.density
    val aospLiveBlur = HomeGlass.crossWindowBlurEnabled(context)
    val samsungLiveBlur = !aospLiveBlur && HomeGlass.liveViewBlurBackend(context) == LiveViewBlurBackend.SAMSUNG
    val liveBlur = aospLiveBlur || samsungLiveBlur
    val fallbackBackdrop = if (liveBlur) null else hostBackdrop
    val spec = colors.glassSpec(
        HomeGlassTier.DIALOG,
        hasBackdrop = fallbackBackdrop != null || liveBlur,
        crossWindowBlur = liveBlur,
    )
    setFormat(PixelFormat.TRANSLUCENT)
    setElevation(0f)
    if (samsungLiveBlur) {
        val target = findViewById<View>(android.R.id.content) ?: decorView
        val radiusPx = HomeGlass.liveBlurRadiusPx(HomeGlassTier.DIALOG, density, LiveViewBlurBackend.SAMSUNG)
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        if (HomeGlass.applySamsungViewBlur(target, radiusPx, spec.fill)) {
            return
        }
    }
    if (aospLiveBlur) {
        applyHomeBlur(density)
    }
    setBackgroundDrawable(
        HomeGlassDrawable(
            density = density,
            spec = spec,
            host = decorView,
            backdrop = fallbackBackdrop,
            dialogGravity = gravityHint,
            liveBackdrop = aospLiveBlur,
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

private fun View.setHomeGlassEdgeOverlay(overlay: HomeGlassEdgeDrawable?) {
    val current = foreground
    val base = if (current is HomeGlassForegroundLayer) current.base else current
    foreground = if (overlay != null) HomeGlassForegroundLayer(base, overlay) else base
}

/** Update a view's interactive foreground (ripple / focus frame) while preserving any active live-blur edge overlay. */
internal fun View.setHomeForeground(drawable: Drawable?) {
    val existingOverlay = (foreground as? HomeGlassForegroundLayer)?.overlay
    foreground = if (existingOverlay != null) HomeGlassForegroundLayer(drawable, existingOverlay) else drawable
}

internal fun View.applyGlass(
    colors: HomeTheme,
    tier: HomeGlassTier,
    backdrop: HomeBackdrop? = null,
    forcedFocus: Boolean = false,
    forcedEdge: Int = Color.TRANSPARENT,
    crossWindowBlur: Boolean = true,
    liveBlur: Boolean = false,
): Drawable {
    val backend = if (liveBlur && backdrop == null) HomeGlass.liveViewBlurBackend(context) else LiveViewBlurBackend.NONE
    val effectiveLive = backend != LiveViewBlurBackend.NONE
    val spec = colors.glassSpec(
        tier,
        hasBackdrop = backdrop != null || effectiveLive,
        crossWindowBlur = crossWindowBlur || effectiveLive,
    )
    return applyGlassInternal(spec, tier, backdrop, forcedFocus, forcedEdge, backend)
}

internal fun View.applyGlassSpec(
    spec: HomeGlassSpec,
    backdrop: HomeBackdrop? = null,
    forcedFocus: Boolean = false,
    forcedEdge: Int = Color.TRANSPARENT,
    liveBlur: Boolean = false,
    tier: HomeGlassTier = HomeGlassTier.TILE,
): Drawable {
    val backend = if (liveBlur && backdrop == null) HomeGlass.liveViewBlurBackend(context) else LiveViewBlurBackend.NONE
    return applyGlassInternal(spec, tier, backdrop, forcedFocus, forcedEdge, backend)
}

private fun View.applyGlassInternal(
    spec: HomeGlassSpec,
    tier: HomeGlassTier,
    backdrop: HomeBackdrop?,
    forcedFocus: Boolean,
    forcedEdge: Int,
    backend: LiveViewBlurBackend,
): Drawable {
    val density = resources.displayMetrics.density
    if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    if (backend == LiveViewBlurBackend.SAMSUNG) {
        val radiusPx = HomeGlass.liveBlurRadiusPx(tier, density, backend)
        if (HomeGlass.applySamsungViewBlur(this, radiusPx, spec.fill)) {
            val needsEdge = spec.indicator != Color.TRANSPARENT || forcedEdge != Color.TRANSPARENT ||
                (forcedFocus && spec.focusEdge != Color.TRANSPARENT) || spec.focusEdge != Color.TRANSPARENT
            val overlay = if (needsEdge) {
                HomeGlassEdgeDrawable(density, spec.indicator, spec.focusEdge, forcedFocus, forcedEdge)
            } else {
                null
            }
            setHomeGlassEdgeOverlay(overlay)
            return background ?: overlay ?: ColorDrawable(spec.fill)
        }
    }
    setHomeGlassEdgeOverlay(null)
    val useXiaomi = backend == LiveViewBlurBackend.XIAOMI
    if (!useXiaomi) HomeGlass.clearLiveViewBlur(this)
    val drawable = HomeGlassDrawable(
        density = density,
        spec = spec,
        host = this,
        backdrop = backdrop,
        forcedFocus = forcedFocus,
        forcedEdge = forcedEdge,
        liveBackdrop = useXiaomi,
    )
    backdrop?.attach(this)
    background = drawable
    if (useXiaomi) {
        val radiusPx = HomeGlass.liveBlurRadiusPx(tier, density, backend)
        HomeGlass.applyXiaomiViewBlur(this, radiusPx)
    }
    return drawable
}

/** Combine square touch ripple with a focus-only square Omarchy border for borderless icon controls. */
internal fun Context.homeFocusForeground(rippleColor: Int, focusEdge: Int): Drawable {
    val ripple = RippleDrawable(ColorStateList.valueOf(rippleColor), null, Color.WHITE.toDrawable())
    if (focusEdge == Color.TRANSPARENT) return ripple
    return LayerDrawable(arrayOf(ripple, HomeFocusFrameDrawable(resources.displayMetrics.density, focusEdge)))
}
