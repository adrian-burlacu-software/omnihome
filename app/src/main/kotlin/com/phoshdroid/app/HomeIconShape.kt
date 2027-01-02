package com.phoshdroid.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.get
import kotlin.math.roundToInt

internal data class HomeIconRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal data class HomeIconPixelShape(
    val fullBleed: Boolean,
    val crop: HomeIconRect?,
)

internal data class HomeTileIcon(val drawable: Drawable, val fullBleed: Boolean) {
    fun copy(resources: Resources): HomeTileIcon =
        HomeTileIcon(drawable.constantState?.newDrawable(resources) ?: drawable, fullBleed)
}

/** Normalize Android, icon-pack and widget drawables into sharp 90-degree square icons. */
internal object HomeIconShape {
    private const val OPAQUE_ALPHA = 245
    private const val VISIBLE_ALPHA = 16
    private const val MIN_SQUARE_RATIO = 0.94f
    private const val MAX_WRAPPER_DEPTH = 4

    fun iconSidePx(density: Float): Int =
        (72f * density.coerceAtLeast(1f)).roundToInt().coerceIn(144, 256)

    /** Compute AOSP's 108/72 layer bounds for an AdaptiveIconDrawable rendered into a [side]x[side] square. */
    fun adaptiveLayerBounds(side: Int, extraInsetFraction: Float): HomeIconRect {
        val target = side.coerceAtLeast(1)
        val expand = (target * extraInsetFraction.coerceAtLeast(0f)).roundToInt()
        return HomeIconRect(-expand, -expand, target + expand, target + expand)
    }

    /** Fit a source aspect ratio centered inside a [side]x[side] square without stretching. */
    fun fitCenterBounds(srcWidth: Int, srcHeight: Int, side: Int): HomeIconRect {
        val target = side.coerceAtLeast(1)
        if (srcWidth <= 0 || srcHeight <= 0 || srcWidth == srcHeight) {
            return HomeIconRect(0, 0, target, target)
        }
        return if (srcWidth > srcHeight) {
            val h = (target.toFloat() * srcHeight / srcWidth).roundToInt().coerceIn(1, target)
            val top = (target - h) / 2
            HomeIconRect(0, top, target, top + h)
        } else {
            val w = (target.toFloat() * srcWidth / srcHeight).roundToInt().coerceIn(1, target)
            val left = (target - w) / 2
            HomeIconRect(left, 0, left + w, target)
        }
    }

    /** Inspect rendered ARGB pixels to classify full-bleed sharp squares vs icons needing a glass tile. */
    fun analyzePixels(pixels: IntArray, width: Int, height: Int): HomeIconPixelShape {
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            return HomeIconPixelShape(fullBleed = false, crop = null)
        }
        val full = HomeIconRect(0, 0, width, height)
        if (hasOpaqueSquarePerimeter(pixels, width, full)) {
            return HomeIconPixelShape(fullBleed = true, crop = null)
        }
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (((pixels[row + x] ushr 24) and 0xff) >= VISIBLE_ALPHA) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return HomeIconPixelShape(fullBleed = false, crop = null)
        }
        val bbox = HomeIconRect(minX, minY, maxX + 1, maxY + 1)
        val longest = maxOf(bbox.width, bbox.height)
        val shortest = minOf(bbox.width, bbox.height)
        val nearlySquare = longest > 0 && shortest.toFloat() / longest >= MIN_SQUARE_RATIO
        val substantial = bbox.width >= width / 2 && bbox.height >= height / 2
        if (nearlySquare && substantial && hasOpaqueSquarePerimeter(pixels, width, bbox)) {
            return HomeIconPixelShape(fullBleed = true, crop = bbox)
        }
        val trimmed = if (bbox.width >= 4 && bbox.height >= 4 && (bbox.width < width || bbox.height < height)) {
            bbox
        } else {
            null
        }
        return HomeIconPixelShape(fullBleed = false, crop = trimmed)
    }

    private fun hasOpaqueSquarePerimeter(pixels: IntArray, stride: Int, rect: HomeIconRect): Boolean {
        val l = rect.left
        val t = rect.top
        val r = rect.right - 1
        val b = rect.bottom - 1
        if (r < l || b < t) return false
        fun opaque(x: Int, y: Int): Boolean = ((pixels[y * stride + x] ushr 24) and 0xff) >= OPAQUE_ALPHA
        val midX = (l + r) / 2
        val midY = (t + b) / 2
        if (!opaque(l, t) || !opaque(r, t) || !opaque(l, b) || !opaque(r, b)) return false
        if (!opaque(midX, t) || !opaque(midX, b) || !opaque(l, midY) || !opaque(r, midY)) return false
        if (rect.width >= 4 && rect.height >= 4) {
            if (!opaque(l + 1, t + 1) || !opaque(r - 1, t + 1) ||
                !opaque(l + 1, b - 1) || !opaque(r - 1, b - 1)
            ) return false
        }
        return true
    }

    private fun hasOpaqueSquarePerimeter(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        val r = w - 1
        val b = h - 1
        val midX = r / 2
        val midY = b / 2
        fun opaque(x: Int, y: Int): Boolean = ((bitmap[x, y] ushr 24) and 0xff) >= OPAQUE_ALPHA
        if (!opaque(0, 0) || !opaque(r, 0) || !opaque(0, b) || !opaque(r, b)) return false
        if (!opaque(midX, 0) || !opaque(midX, b) || !opaque(0, midY) || !opaque(r, midY)) return false
        if (w >= 4 && h >= 4) {
            if (!opaque(1, 1) || !opaque(r - 1, 1) ||
                !opaque(1, b - 1) || !opaque(r - 1, b - 1)
            ) return false
        }
        return true
    }

    fun unwrapAdaptive(drawable: Drawable?): AdaptiveIconDrawable? {
        var current = drawable
        repeat(MAX_WRAPPER_DEPTH) {
            when (current) {
                null -> return null
                is AdaptiveIconDrawable -> return current
                is DrawableWrapper -> current = current.drawable
                is LayerDrawable -> {
                    if (current.numberOfLayers == 1) current = current.getDrawable(0) else return null
                }
                else -> return null
            }
        }
        return current as? AdaptiveIconDrawable
    }

    fun selectPreferred(primary: HomeTileIcon?, fallback: HomeTileIcon?): HomeTileIcon? = when {
        primary?.fullBleed == true -> primary
        fallback?.fullBleed == true -> fallback
        primary != null -> primary
        else -> fallback
    }

    fun squareAndroidIcon(
        packageManager: PackageManager,
        applicationInfo: ApplicationInfo?,
        iconRes: Int,
        primaryDrawable: Drawable?,
        resources: Resources,
        sidePx: Int = iconSidePx(resources.displayMetrics.density),
    ): HomeTileIcon? {
        val primary = primaryDrawable?.let {
            square(resources, it, sidePx) ?: HomeTileIcon(it, fullBleed = false)
        }
        if (primary?.fullBleed == true) return primary
        val fromRaw = if (applicationInfo != null && iconRes != 0) {
            squareRawAdaptiveIcon(packageManager, applicationInfo, iconRes, resources, sidePx)
        } else {
            null
        }
        return selectPreferred(primary, fromRaw)
    }

    private fun squareRawAdaptiveIcon(
        packageManager: PackageManager,
        applicationInfo: ApplicationInfo,
        iconRes: Int,
        resources: Resources,
        sidePx: Int,
    ): HomeTileIcon? {
        val appResources = runCatching { packageManager.getResourcesForApplication(applicationInfo) }.getOrNull()
            ?: return null
        val density = resources.displayMetrics.densityDpi
        val direct = runCatching { appResources.getDrawableForDensity(iconRes, density, null) }.getOrNull()
        val fromDirect = unwrapAdaptive(direct)?.let { square(resources, it, sidePx) }
        if (fromDirect?.fullBleed == true) return fromDirect
        val xmlDrawable = runCatching {
            appResources.getXml(iconRes).use { xml -> Drawable.createFromXml(appResources, xml, null) }
        }.getOrNull()
        val fromXml = unwrapAdaptive(xmlDrawable)?.let { square(resources, it, sidePx) }
        return selectPreferred(fromDirect, fromXml)
    }

    fun square(
        resources: Resources,
        drawable: Drawable,
        sidePx: Int = iconSidePx(resources.displayMetrics.density),
    ): HomeTileIcon? = runCatching {
        val side = sidePx.coerceAtLeast(1)
        val bitmap = createBitmap(side, side)
        val canvas = Canvas(bitmap)
        val adaptive = unwrapAdaptive(drawable)
        if (adaptive != null) {
            val layerBounds = adaptiveLayerBounds(side, AdaptiveIconDrawable.getExtraInsetFraction())
            drawLayer(adaptive.background, layerBounds, canvas)
            drawLayer(adaptive.foreground, layerBounds, canvas)
        } else {
            val fit = fitCenterBounds(drawable.intrinsicWidth, drawable.intrinsicHeight, side)
            drawLayer(drawable, fit, canvas)
        }
        val shape = if (hasOpaqueSquarePerimeter(bitmap)) {
            HomeIconPixelShape(fullBleed = true, crop = null)
        } else {
            val pixels = IntArray(side * side)
            bitmap.getPixels(pixels, 0, side, 0, 0, side, side)
            analyzePixels(pixels, side, side)
        }
        val finalBitmap = shape.crop?.let { crop ->
            val out = createBitmap(side, side)
            val dst = if (shape.fullBleed) {
                HomeIconRect(0, 0, side, side)
            } else {
                fitCenterBounds(crop.width, crop.height, side)
            }
            Canvas(out).drawBitmap(
                bitmap,
                Rect(crop.left, crop.top, crop.right, crop.bottom),
                Rect(dst.left, dst.top, dst.right, dst.bottom),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            bitmap.recycle()
            out
        } ?: bitmap
        HomeTileIcon(finalBitmap.toDrawable(resources), fullBleed = shape.fullBleed)
    }.getOrNull()

    private fun drawLayer(layer: Drawable?, bounds: HomeIconRect, canvas: Canvas) {
        if (layer == null) return
        val previous = layer.copyBounds()
        try {
            layer.setBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
            layer.draw(canvas)
        } finally {
            layer.bounds = previous
        }
    }
}
