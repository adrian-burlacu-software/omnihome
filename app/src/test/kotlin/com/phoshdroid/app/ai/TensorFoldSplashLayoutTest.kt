package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TensorFoldSplashLayoutTest {
    private val metrics = SplashFontMetrics.JETBRAINS_MONO

    private val targetViewports =
        listOf(
            Triple("360 dp portrait", 360f, 640f),
            Triple("384 dp portrait", 384f, 780f),
            Triple("411 dp portrait", 411f, 840f),
            Triple("890x613 unfolded", 890f, 613f),
            Triple("320x480 degenerate", 320f, 480f),
        )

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
    fun `caption is tracked caps live text in the panel voice, never part of the ASCII bitmap`() {
        assertEquals("AGENT", TensorFoldSplashLayout.CAPTION_TEXT)
        assertEquals(5, TensorFoldSplashLayout.CAPTION_TEXT.length)
        assertEquals(10.0f, TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, 1e-6f, "floor is the masthead's 10 sp voice")
        assertEquals(0.12f, TensorFoldSplashLayout.CAPTION_TRACKING_EM, 1e-6f, "tracking is the panel's caps tracking")
        assertEquals(1.0f, TensorFoldSplashLayout.CAPTION_GAP_CELLS, 1e-6f, "gap is one wordmark cell")

        // The bitmap is cells only: every row is blank, '.' or '#', so no live caption glyph hides in it.
        assertEquals("OMDROID", OmdroidAsciiLogo.WORD)
        assertFalse(OmdroidAsciiLogo.WORD.contains(TensorFoldSplashLayout.CAPTION_TEXT))
        for (r in 0 until OmdroidAsciiLogo.ROW_COUNT) {
            val row = OmdroidAsciiLogo.ROWS[r]
            assertTrue(
                row.all { it == '.' || it == '#' || it == ' ' },
                "Bitmap row $r must hold cells only, got '$row'",
            )
        }
    }

    @Test
    fun `all four panel sizes plus 320x480 centre wordmark and caption as one block inside 55 percent`() {
        for ((label, w, h) in targetViewports) {
            val res = TensorFoldSplashLayout.compute(w, h, metrics, density = 1f)

            assertEquals(metrics.logoCellAspect, res.cellAspect, 1e-4f, "$label: aspect must stay unchanged")
            assertTrue(res.floorHeld, "$label: 7 dp cell-height floor must hold")
            assertTrue(
                res.cellHeight >= TensorFoldSplashLayout.MIN_CELL_HEIGHT_DP - 1e-3f,
                "$label: cellHeight=${res.cellHeight} must be >= 7 dp",
            )
            assertEquals((w - res.logoWidth) * 0.5f, res.logoOriginX, 1e-3f, "$label: wordmark must centre horizontally")
            assertTrue(res.logoOriginX >= 0f && res.logoOriginX + res.logoWidth <= w + 1e-3f, "$label: must fit width")
            assertTrue(
                res.logoWidth / w in 0.72f..0.80f,
                "$label: target width fraction ${res.logoWidth / w} should stay within 72-80%",
            )
            assertEquals(res.cellWidth, res.letterSpacing, 1e-4f, "$label: letter spacing must scale with cell")

            // The centred block is wordmark + one-cell gap + caption ink box.
            assertEquals(
                res.blockHeight,
                res.logoHeight + res.captionGap + res.captionHeight,
                1e-3f,
                "$label: block must be the wordmark plus gap plus caption",
            )
            assertEquals((h - res.blockHeight) * 0.5f, res.blockOriginY, 1e-3f, "$label: block must centre vertically")
            assertEquals(res.blockOriginY, res.logoOriginY, 1e-3f, "$label: the block starts at the wordmark")
            assertTrue(res.blockOriginY >= 0f, "$label: the block must start inside the canvas")
            assertTrue(
                res.blockOriginY + res.blockHeight <= h + 1e-3f,
                "$label: block bottom ${res.blockOriginY + res.blockHeight} must stay inside $h",
            )
            assertTrue(
                res.blockHeight <= h * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION + 1e-3f,
                "$label: block height ${res.blockHeight} must stay <= 55% of $h",
            )
            assertFalse(res.blockExceedsBudget, "$label: the caption must not push the block past the budget")

            // The wordmark no longer owns the vertical centre: the caption hangs below it.
            assertTrue(
                res.logoOriginY + res.logoHeight * 0.5f < h * 0.5f,
                "$label: the wordmark must sit above centre so the caption shares the block",
            )

            // Caption sits one cell below the wordmark, centred on its own ink width.
            assertEquals(
                res.logoOriginY + res.logoHeight + res.cellHeight,
                res.captionOriginY,
                1e-3f,
                "$label: caption must sit one cell below the wordmark",
            )
            assertEquals(res.captionOriginY + res.captionHeight, res.captionBaselineY, 1e-3f, "$label: baseline at ink bottom")
            assertEquals((w - res.captionWidth) * 0.5f, res.captionOriginX, 1e-3f, "$label: caption must centre horizontally")
            assertTrue(res.captionOriginX >= 0f, "$label: caption must stay inside the canvas")
            assertTrue(res.captionWidth < res.logoWidth, "$label: caption must stay narrower than the wordmark")
            assertEquals(
                res.captionTextSize * TensorFoldSplashLayout.CAPTION_TRACKING_EM,
                res.captionLetterSpacing,
                1e-4f,
                "$label: caption tracking must follow its size",
            )

            // Floor, cell-tracking size, and the quiet quarter-of-the-wordmark relationship.
            assertTrue(res.captionFloorHeld, "$label: caption floor must hold")
            assertTrue(
                res.captionTextSize >= TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP - 1e-3f,
                "$label: caption ${res.captionTextSize} must stay >= 10 dp",
            )
            assertEquals(
                maxOf(TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, res.cellHeight),
                res.captionTextSize,
                1e-3f,
                "$label: caption tracks the cell height above its floor",
            )
            assertEquals(res.captionTextSize * metrics.capHeightPerEm, res.captionHeight, 1e-3f, "$label: caption cap box")
            assertTrue(
                res.captionHeight <= res.logoHeight / 6f + 1e-3f,
                "$label: caption ink ${res.captionHeight} must not compete with a ${res.logoHeight} wordmark",
            )
            val tail = (res.captionGap + res.captionHeight) / res.logoHeight
            assertTrue(
                tail in 0.20f..0.30f,
                "$label: gap plus caption should read as roughly a quarter of the wordmark, got $tail",
            )
        }
    }

    @Test
    fun `tight and colliding viewports sacrifice rain columns and glyph variety first without distorting the block`() {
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
        assertEquals(TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, ultraNarrow.captionTextSize, 1e-3f)

        // Ultra-short clamps the whole block to <= 55 % of available height with exact aspect: the
        // caption takes its air and ink out of the wordmark's share, not out of the budget.
        assertEquals(220f * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION, ultraShort.blockHeight, 1e-2f)
        assertEquals(
            ultraShort.blockHeight - ultraShort.captionGap - ultraShort.captionHeight,
            ultraShort.logoHeight,
            1e-3f,
        )
        assertTrue(ultraShort.logoHeight < 220f * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION)
        assertEquals(metrics.logoCellAspect, ultraShort.cellAspect, 1e-4f)
        assertTrue(ultraShort.captionFloorHeld)

        // True floor/height collision (240x80): the caption keeps its floor, the block still fits
        // the canvas, and the wordmark never clips out of bounds or skews.
        assertFalse(collision.floorHeld)
        assertTrue(collision.captionFloorHeld)
        assertEquals(TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, collision.captionTextSize, 1e-3f)
        assertEquals(metrics.logoCellAspect, collision.cellAspect, 1e-4f)
        assertTrue(collision.logoOriginX >= 0f && collision.logoOriginX + collision.logoWidth <= 240f + 1e-3f)
        assertTrue(collision.logoOriginY >= 0f && collision.logoOriginY + collision.logoHeight <= 80f + 1e-3f)
        assertTrue(collision.captionBaselineY <= 80f + 1e-3f)
        assertTrue(collision.blockHeight <= 80f + 1e-3f)
        assertTrue(collision.blockExceedsBudget, "the caption floor is what pushes this block past 55 %")
    }

    @Test
    fun `a short height budget shrinks the wordmark and thins the rain rather than the caption`() {
        val short = TensorFoldSplashLayout.compute(890f, 100f, metrics, density = 1f)
        assertEquals(TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, short.captionTextSize, 1e-3f)
        assertTrue(short.captionFloorHeld)
        assertTrue(short.blockExceedsBudget, "the floor-held caption must be reported as over budget")
        assertTrue(short.blockHeight > 100f * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION)
        assertTrue(short.blockHeight <= 100f + 1e-3f, "the block must still fit the canvas")
        assertEquals(RainDensityTier.SPARSE, short.rainDensityTier)

        // The caption's room comes out of the wordmark: its cell is shorter than a caption-free fit.
        val captionFreeCell = 100f * TensorFoldSplashLayout.MAX_HEIGHT_FRACTION / OmdroidAsciiLogo.ROW_COUNT
        assertTrue(
            short.cellHeight < captionFreeCell,
            "cell ${short.cellHeight} must yield room to the caption (caption-free ${captionFreeCell})",
        )

        // A viewport too short for even the floor is bounded by the canvas instead of clipping.
        val bounded = TensorFoldSplashLayout.compute(240f, 12f, metrics, density = 1f)
        assertTrue(bounded.captionFloorHeld)
        assertTrue(bounded.blockOriginY >= 0f)
        assertTrue(bounded.blockHeight <= 12f + 1e-3f, "block must be bounded by the available height")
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
        assertEquals(dpLayout.captionTextSize * density, pxLayout.captionTextSize, 1e-2f)
        assertEquals(dpLayout.captionOriginX * density, pxLayout.captionOriginX, 1e-2f)
        assertEquals(dpLayout.captionOriginY * density, pxLayout.captionOriginY, 1e-2f)
        assertEquals(dpLayout.captionWidth * density, pxLayout.captionWidth, 1e-2f)
        assertEquals(dpLayout.blockHeight * density, pxLayout.blockHeight, 1e-2f)
        assertEquals(dpLayout.captionFloorHeld, pxLayout.captionFloorHeld)
        assertEquals(dpLayout.rainDensityTier, pxLayout.rainDensityTier)
        assertEquals(dpLayout.rainColumnCount, pxLayout.rainColumnCount)
        assertEquals(dpLayout.floorHeld, pxLayout.floorHeld)

        // The caption floor is a dp figure: it scales with density instead of pinning px.
        val degenerateDp = TensorFoldSplashLayout.compute(320f, 480f, metrics, density = 1f)
        val degeneratePx = TensorFoldSplashLayout.compute(320f * density, 480f * density, metrics, density = density)
        assertEquals(TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, degenerateDp.captionTextSize, 1e-3f)
        assertEquals(
            TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP * density,
            degeneratePx.captionTextSize,
            1e-2f,
        )

        val widerMetrics = SplashFontMetrics(advancePerEm = 0.72f, capHeightPerEm = 0.70f, lineHeightPerEm = 1.25f)
        val customRes = TensorFoldSplashLayout.compute(411f, 840f, widerMetrics, density = 1f)
        assertEquals(widerMetrics.logoCellAspect, customRes.cellAspect, 1e-4f)
        assertTrue(customRes.cellAspect > dpLayout.cellAspect)
        assertEquals(customRes.captionTextSize * widerMetrics.capHeightPerEm, customRes.captionHeight, 1e-3f)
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
        assertEquals(0f, empty.captionTextSize)
        assertEquals(0f, empty.captionWidth)
        assertEquals(0f, empty.blockHeight)
        assertFalse(empty.captionFloorHeld)
        assertFalse(empty.blockExceedsBudget)
    }
}
