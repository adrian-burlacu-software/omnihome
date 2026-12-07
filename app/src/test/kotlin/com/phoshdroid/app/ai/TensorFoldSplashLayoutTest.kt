package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TensorFoldSplashLayoutTest {
    private val metrics = SplashFontMetrics.JETBRAINS_MONO

    @Test
    fun `ASCII bitmap defines seven distinct OMDROID letters separated by one-column gaps`() {
        assertEquals(7, OmdroidAsciiLogo.ROW_COUNT)
        assertEquals(39, OmdroidAsciiLogo.COLUMNS)
        assertEquals(7, OmdroidAsciiLogo.ROWS.size)

        // Columns separating O | M | D | R | O | I | D must stay completely empty across all rows.
        val separatorColumns = setOf(5, 11, 17, 23, 29, 33)
        for (c in separatorColumns) {
            for (r in 0 until OmdroidAsciiLogo.ROW_COUNT) {
                assertFalse(
                    OmdroidAsciiLogo.isFilled(c, r),
                    "Letter separator column $c must stay empty at row $r",
                )
            }
        }

        // Split into contiguous non-empty horizontal letter runs -> must produce exactly 7 letters.
        val nonEmptyCols =
            (0 until OmdroidAsciiLogo.COLUMNS).map { c ->
                (0 until OmdroidAsciiLogo.ROW_COUNT).any { r -> OmdroidAsciiLogo.isFilled(c, r) }
            }
        val letterSpans = mutableListOf<IntRange>()
        var start = -1
        for (c in nonEmptyCols.indices) {
            if (nonEmptyCols[c] && start < 0) start = c
            if (!nonEmptyCols[c] && start >= 0) {
                letterSpans.add(start until c)
                start = -1
            }
        }
        if (start >= 0) letterSpans.add(start until nonEmptyCols.size)
        assertEquals(7, letterSpans.size, "OMDROID bitmap must contain exactly 7 distinct letters")

        // The two 'O' glyphs (indices 0 and 4) and two 'D' glyphs (indices 2 and 6) must match.
        fun letterSlice(span: IntRange): List<String> =
            OmdroidAsciiLogo.ROWS.map { row -> row.substring(span.first, span.last + 1) }

        assertEquals(letterSlice(letterSpans[0]), letterSlice(letterSpans[4]), "Both 'O' letters must match")
        assertEquals(letterSlice(letterSpans[2]), letterSlice(letterSpans[6]), "Both 'D' letters must match")
        assertTrue(letterSlice(letterSpans[0]) != letterSlice(letterSpans[2]), "'O' and 'D' must remain distinct")
    }

    @Test
    fun `all four panel sizes plus degenerate 320x480 preserve aspect, centre the word, hold 7 dp floor and fit bounds`() {
        val targetViewports =
            listOf(
                Triple("360 dp portrait", 360f, 640f),
                Triple("384 dp portrait", 384f, 780f),
                Triple("411 dp portrait", 411f, 840f),
                Triple("890x613 unfolded", 890f, 613f),
                Triple("320x480 degenerate", 320f, 480f),
            )

        for ((label, w, h) in targetViewports) {
            val res = TensorFoldSplashLayout.compute(w, h, metrics, density = 1f)

            assertEquals(metrics.logoCellAspect, res.cellAspect, 1e-4f, "$label: aspect must stay unchanged")
            assertTrue(res.floorHeld, "$label: 7 dp cell-height floor must hold")
            assertTrue(
                res.cellHeight >= TensorFoldSplashLayout.MIN_CELL_HEIGHT_DP - 1e-3f,
                "$label: cellHeight=${res.cellHeight} must be >= 7 dp",
            )
            assertEquals((w - res.logoWidth) * 0.5f, res.logoOriginX, 1e-3f, "$label: must centre horizontally")
            assertEquals((h - res.logoHeight) * 0.5f, res.logoOriginY, 1e-3f, "$label: must centre vertically")
            assertTrue(res.logoOriginX >= 0f && res.logoOriginX + res.logoWidth <= w + 1e-3f, "$label: must fit width")
            assertTrue(res.logoOriginY >= 0f && res.logoOriginY + res.logoHeight <= h + 1e-3f, "$label: must fit height")
            assertTrue(
                res.logoHeight <= h * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION + 1e-3f,
                "$label: logo height must stay <= 55% of area",
            )
            assertTrue(
                res.logoWidth / w in 0.72f..0.80f,
                "$label: target width fraction ${res.logoWidth / w} should stay within 72-80%",
            )
            assertEquals(res.cellWidth, res.letterSpacing, 1e-4f, "$label: letter spacing must scale with cell")
        }
    }

    @Test
    fun `tight and colliding viewports sacrifice rain columns and glyph variety first without distorting the logo`() {
        val roomy = TensorFoldSplashLayout.compute(890f, 613f, metrics, density = 1f)
        val compact = TensorFoldSplashLayout.compute(360f, 640f, metrics, density = 1f)
        val degenerate = TensorFoldSplashLayout.compute(320f, 480f, metrics, density = 1f)
        val ultraNarrow = TensorFoldSplashLayout.compute(240f, 480f, metrics, density = 1f)
        val ultraShort = TensorFoldSplashLayout.compute(890f, 220f, metrics, density = 1f)
        val collision = TensorFoldSplashLayout.compute(240f, 80f, metrics, density = 1f)

        assertEquals(RainDensityTier.FULL, roomy.rainDensityTier)
        assertEquals(RainDensityTier.COMPACT, compact.rainDensityTier)
        assertEquals(RainDensityTier.SPARSE, degenerate.rainDensityTier)
        assertEquals(RainDensityTier.SPARSE, ultraNarrow.rainDensityTier)
        assertEquals(RainDensityTier.SPARSE, ultraShort.rainDensityTier)
        assertEquals(RainDensityTier.SPARSE, collision.rainDensityTier)

        // Rain drops glyph variety and columns-per-dp monotonically as space tightens.
        assertTrue(roomy.rainGlyphPool.length > compact.rainGlyphPool.length)
        assertTrue(compact.rainGlyphPool.length > degenerate.rainGlyphPool.length)
        assertTrue(roomy.rainColumnCount / 890f > compact.rainColumnCount / 360f)
        assertTrue(compact.rainColumnCount / 360f > degenerate.rainColumnCount / 320f)

        // Ultra-narrow raises cellHeight to the 7 dp floor cleanly without exceeding max width.
        assertTrue(ultraNarrow.floorHeld)
        assertEquals(TensorFoldSplashLayout.MIN_CELL_HEIGHT_DP, ultraNarrow.cellHeight, 1e-3f)
        assertEquals(metrics.logoCellAspect, ultraNarrow.cellAspect, 1e-4f)
        assertTrue(ultraNarrow.logoWidth <= 240f * TensorFoldSplashLayout.MAX_WIDTH_FRACTION + 1e-3f)

        // Ultra-short clamps logo height to <= 55% of available height while keeping exact aspect.
        assertEquals(220f * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION, ultraShort.logoHeight, 1e-2f)
        assertEquals(metrics.logoCellAspect, ultraShort.cellAspect, 1e-4f)

        // True floor/height collision (240x80): logo never clips out of bounds and aspect never skews.
        assertFalse(collision.floorHeld)
        assertEquals(metrics.logoCellAspect, collision.cellAspect, 1e-4f)
        assertTrue(collision.logoOriginX >= 0f && collision.logoOriginX + collision.logoWidth <= 240f + 1e-3f)
        assertTrue(collision.logoOriginY >= 0f && collision.logoOriginY + collision.logoHeight <= 80f + 1e-3f)
        assertTrue(collision.logoHeight <= 80f * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION + 1e-3f)
    }

    @Test
    fun `layout respects display density and custom font metrics`() {
        val density = 3.0f
        val dpLayout = TensorFoldSplashLayout.compute(360f, 640f, metrics, density = 1f)
        val pxLayout = TensorFoldSplashLayout.compute(360f * density, 640f * density, metrics, density = density)

        assertEquals(dpLayout.cellWidth * density, pxLayout.cellWidth, 1e-2f)
        assertEquals(dpLayout.cellHeight * density, pxLayout.cellHeight, 1e-2f)
        assertEquals(dpLayout.logoOriginX * density, pxLayout.logoOriginX, 1e-2f)
        assertEquals(dpLayout.logoOriginY * density, pxLayout.logoOriginY, 1e-2f)
        assertEquals(dpLayout.rainDensityTier, pxLayout.rainDensityTier)
        assertEquals(dpLayout.rainColumnCount, pxLayout.rainColumnCount)
        assertEquals(dpLayout.floorHeld, pxLayout.floorHeld)

        val widerMetrics = SplashFontMetrics(advancePerEm = 0.72f, capHeightPerEm = 0.70f, lineHeightPerEm = 1.25f)
        val customRes = TensorFoldSplashLayout.compute(411f, 840f, widerMetrics, density = 1f)
        assertEquals(widerMetrics.logoCellAspect, customRes.cellAspect, 1e-4f)
        assertTrue(customRes.cellAspect > dpLayout.cellAspect)
    }

    @Test
    fun `frame rate cap is 20 fps, reduced motion freezes, and non-positive bounds stay safe`() {
        assertEquals(20, TensorFoldSplashLayout.MAX_FPS)
        assertEquals(50L, TensorFoldSplashLayout.FRAME_INTERVAL_MS)
        assertEquals(50_000_000L, TensorFoldSplashLayout.FRAME_INTERVAL_NS)

        assertFalse(TensorFoldSplashLayout.shouldAnimate(0f))
        assertFalse(TensorFoldSplashLayout.shouldAnimate(-1f))
        assertFalse(TensorFoldSplashLayout.shouldAnimate(Float.NaN))
        assertTrue(TensorFoldSplashLayout.shouldAnimate(1f))
        assertTrue(TensorFoldSplashLayout.shouldAnimate(0.5f))

        val empty = TensorFoldSplashLayout.compute(0f, 640f, metrics)
        assertEquals(0f, empty.logoWidth)
        assertEquals(0, empty.rainColumnCount)
        assertFalse(empty.floorHeld)
    }
}
