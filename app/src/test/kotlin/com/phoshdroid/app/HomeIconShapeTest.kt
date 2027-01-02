package com.phoshdroid.app

import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.LayerDrawable
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.hypot

class HomeIconShapeTest {
    @Test fun `adaptive layer bounds expand by AOSP 108 over 72 bleed fraction`() {
        val bounds72 = HomeIconShape.adaptiveLayerBounds(72, 0.25f)
        assertEquals(HomeIconRect(-18, -18, 90, 90), bounds72)
        assertEquals(108, bounds72.width)
        assertEquals(108, bounds72.height)

        val bounds192 = HomeIconShape.adaptiveLayerBounds(192, 0.25f)
        assertEquals(HomeIconRect(-48, -48, 240, 240), bounds192)
        assertEquals(288, bounds192.width)
        assertEquals(288, bounds192.height)
    }

    @Test fun `icon side scales by density within crisp cache bounds`() {
        assertEquals(144, HomeIconShape.iconSidePx(1.0f))
        assertEquals(144, HomeIconShape.iconSidePx(2.0f))
        assertEquals(180, HomeIconShape.iconSidePx(2.5f))
        assertEquals(216, HomeIconShape.iconSidePx(3.0f))
        assertEquals(252, HomeIconShape.iconSidePx(3.5f))
        assertEquals(256, HomeIconShape.iconSidePx(4.0f))
    }

    @Test fun `fitCenterBounds preserves wide and tall aspect ratios inside a square`() {
        assertEquals(HomeIconRect(0, 0, 100, 100), HomeIconShape.fitCenterBounds(64, 64, 100))
        assertEquals(HomeIconRect(0, 0, 100, 100), HomeIconShape.fitCenterBounds(-1, -1, 100))
        assertEquals(HomeIconRect(0, 25, 100, 75), HomeIconShape.fitCenterBounds(200, 100, 100))
        assertEquals(HomeIconRect(25, 0, 75, 100), HomeIconShape.fitCenterBounds(100, 200, 100))
    }

    @Test fun `full bleed opaque square needs no glass backing or crop`() {
        val side = 64
        val pixels = IntArray(side * side) { 0xff3366cc.toInt() }
        val shape = HomeIconShape.analyzePixels(pixels, side, side)
        assertTrue(shape.fullBleed)
        assertNull(shape.crop)
    }

    @Test fun `padded opaque square crops out transparent margin to become full bleed`() {
        val side = 64
        val pixels = IntArray(side * side)
        for (y in 8 until 56) {
            for (x in 8 until 56) {
                pixels[y * side + x] = 0xff22aa55.toInt()
            }
        }
        val shape = HomeIconShape.analyzePixels(pixels, side, side)
        assertTrue(shape.fullBleed)
        assertEquals(HomeIconRect(8, 8, 56, 56), shape.crop)
    }

    @Test fun `rounded square and circular icons fall back to glass tile with margin trimmed`() {
        val side = 64
        val rounded = IntArray(side * side)
        val radius = 12.0
        for (y in 4 until 60) {
            for (x in 4 until 60) {
                val dx = when {
                    x < 4 + radius -> (4 + radius) - x
                    x > 59 - radius -> x - (59 - radius)
                    else -> 0.0
                }
                val dy = when {
                    y < 4 + radius -> (4 + radius) - y
                    y > 59 - radius -> y - (59 - radius)
                    else -> 0.0
                }
                if (hypot(dx, dy) <= radius) rounded[y * side + x] = 0xffffffff.toInt()
            }
        }
        val roundedShape = HomeIconShape.analyzePixels(rounded, side, side)
        assertFalse(roundedShape.fullBleed)
        assertEquals(HomeIconRect(4, 4, 60, 60), roundedShape.crop)

        val circle = IntArray(side * side)
        for (y in 0 until side) {
            for (x in 0 until side) {
                if (hypot(x - 31.5, y - 31.5) <= 24.0) circle[y * side + x] = 0xff4488ff.toInt()
            }
        }
        val circleShape = HomeIconShape.analyzePixels(circle, side, side)
        assertFalse(circleShape.fullBleed)
        val circleCrop = requireNotNull(circleShape.crop)
        assertEquals(circleCrop.width, circleCrop.height)
    }

    @Test fun `non-square logos and X shapes touching corners stay inside the glass tile`() {
        val side = 64
        val banner = IntArray(side * side)
        for (y in 20 until 44) {
            for (x in 4 until 60) {
                banner[y * side + x] = 0xffffaa00.toInt()
            }
        }
        val bannerShape = HomeIconShape.analyzePixels(banner, side, side)
        assertFalse(bannerShape.fullBleed)
        assertEquals(HomeIconRect(4, 20, 60, 44), bannerShape.crop)

        val cross = IntArray(side * side)
        for (i in 0 until side) {
            for (d in -2..2) {
                val a = (i + d).coerceIn(0, side - 1)
                cross[i * side + a] = 0xffffffff.toInt()
                cross[i * side + (side - 1 - a)] = 0xffffffff.toInt()
            }
        }
        val crossShape = HomeIconShape.analyzePixels(cross, side, side)
        assertFalse(crossShape.fullBleed)
    }

    @Test fun `empty transparent icon does not crash or report full bleed`() {
        val empty = IntArray(32 * 32)
        val shape = HomeIconShape.analyzePixels(empty, 32, 32)
        assertFalse(shape.fullBleed)
        assertNull(shape.crop)
    }

    @Test fun `unwrapAdaptive recovers AdaptiveIconDrawable through single-layer wrappers`() {
        val adaptive = mockk<AdaptiveIconDrawable>()
        val wrapper = mockk<DrawableWrapper>()
        every { wrapper.drawable } returns adaptive
        val singleLayer = mockk<LayerDrawable>()
        every { singleLayer.numberOfLayers } returns 1
        every { singleLayer.getDrawable(0) } returns wrapper
        val multiLayer = mockk<LayerDrawable>()
        every { multiLayer.numberOfLayers } returns 2
        val plain = mockk<Drawable>()

        assertSame(adaptive, HomeIconShape.unwrapAdaptive(adaptive))
        assertSame(adaptive, HomeIconShape.unwrapAdaptive(wrapper))
        assertSame(adaptive, HomeIconShape.unwrapAdaptive(singleLayer))
        assertNull(HomeIconShape.unwrapAdaptive(multiLayer))
        assertNull(HomeIconShape.unwrapAdaptive(plain))
        assertNull(HomeIconShape.unwrapAdaptive(null))
    }

    @Test fun `selectPreferred prefers full bleed fallback over OEM pre-masked icon`() {
        val primaryFull = HomeTileIcon(mockk<Drawable>(), fullBleed = true)
        val primaryMasked = HomeTileIcon(mockk<Drawable>(), fullBleed = false)
        val fallbackFull = HomeTileIcon(mockk<Drawable>(), fullBleed = true)
        val fallbackMasked = HomeTileIcon(mockk<Drawable>(), fullBleed = false)

        assertSame(primaryFull, HomeIconShape.selectPreferred(primaryFull, fallbackFull))
        assertSame(fallbackFull, HomeIconShape.selectPreferred(primaryMasked, fallbackFull))
        assertSame(primaryMasked, HomeIconShape.selectPreferred(primaryMasked, fallbackMasked))
        assertSame(primaryMasked, HomeIconShape.selectPreferred(primaryMasked, null))
        assertSame(fallbackMasked, HomeIconShape.selectPreferred(null, fallbackMasked))
        assertNull(HomeIconShape.selectPreferred(null, null))
    }
}
