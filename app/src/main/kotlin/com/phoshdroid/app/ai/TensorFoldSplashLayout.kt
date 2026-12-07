package com.phoshdroid.app.ai

/**
 * Canonical ASCII bitmap for the word `OMDROID`, defined once as a cell grid so the letterform
 * is identical at every viewport size.
 *
 * Each letter uses a 5×7 grid except `I` (3×7, for uniform optical tracking across all seven
 * letters), separated by a single column of whitespace that scales proportionally with cell width:
 * `6 * 5 + 3 + 6 * 1 = 39` columns by `7` rows.
 */
object OmdroidAsciiLogo {
    const val WORD: String = "OMDROID"
    const val ROW_COUNT: Int = 7
    const val COLUMNS: Int = 39
    const val LETTER_SPACING_COLUMNS: Int = 1
    const val LOGO_GLYPH: Char = '#'

    val ROWS: List<String> =
        listOf(
            ".###. #...# ####. ####. .###. ### ####.",
            "#...# ##.## #...# #...# #...# .#. #...#",
            "#...# #.#.# #...# #...# #...# .#. #...#",
            "#...# #...# #...# ####. #...# .#. #...#",
            "#...# #...# #...# #.#.. #...# .#. #...#",
            "#...# #...# #...# #..#. #...# .#. #...#",
            ".###. #...# ####. #...# .###. ### ####.",
        )

    private val filledCells: BooleanArray =
        BooleanArray(COLUMNS * ROW_COUNT).also { grid ->
            require(ROWS.size == ROW_COUNT) { "Expected $ROW_COUNT logo rows, got ${ROWS.size}" }
            for (r in 0 until ROW_COUNT) {
                val line = ROWS[r]
                require(line.length == COLUMNS) { "Logo row $r has length ${line.length}, expected $COLUMNS" }
                for (c in 0 until COLUMNS) {
                    grid[r * COLUMNS + c] = line[c] == '#'
                }
            }
        }

    fun isFilled(
        col: Int,
        row: Int,
    ): Boolean {
        if (col !in 0 until COLUMNS || row !in 0 until ROW_COUNT) return false
        return filledCells[row * COLUMNS + col]
    }
}

/**
 * Scale-invariant mono font ratios measured at a reference text size.
 *
 * Defaults match the shipped JetBrains Mono 2.304 TTF (`unitsPerEm = 1000`, `advance = 600`,
 * `capHeight = 730`, `lineHeight = 1320`).
 */
data class SplashFontMetrics(
    /** Glyph advance divided by textSize (`paint.measureText("M") / textSize`). */
    val advancePerEm: Float = 0.60f,
    /** Cap-height glyph height divided by textSize (`0.73` for JetBrains Mono). */
    val capHeightPerEm: Float = 0.73f,
    /** Full line spacing divided by textSize (`paint.fontSpacing / textSize`). */
    val lineHeightPerEm: Float = 1.32f,
) {
    init {
        require(advancePerEm > 0f && advancePerEm.isFinite()) { "advancePerEm must be positive: $advancePerEm" }
        require(capHeightPerEm > 0f && capHeightPerEm.isFinite()) { "capHeightPerEm must be positive: $capHeightPerEm" }
        require(lineHeightPerEm > 0f && lineHeightPerEm.isFinite()) { "lineHeightPerEm must be positive: $lineHeightPerEm" }
    }

    /** Vertical pitch per em for stacked ASCII logo cells: cap height plus crisp air between rows. */
    val logoRowPitchPerEm: Float get() = capHeightPerEm * LOGO_ROW_LEAD

    /** Natural width-to-height aspect ratio of a logo cell, preserved at every viewport size. */
    val logoCellAspect: Float get() = advancePerEm / logoRowPitchPerEm

    companion object {
        /** 18 % vertical air around cap-height glyphs keeps rows legible without barcode striping. */
        const val LOGO_ROW_LEAD: Float = 1.18f

        val JETBRAINS_MONO: SplashFontMetrics =
            SplashFontMetrics(
                advancePerEm = 0.60f,
                capHeightPerEm = 0.73f,
                lineHeightPerEm = 1.32f,
            )
    }
}

/** Rain density budget: sacrificed before the ASCII logo ever gives up legibility or aspect. */
enum class RainDensityTier(val glyphPool: String) {
    /** Roomy viewports (411 dp portrait, unfolded 890×613): full column count and full ASCII pool. */
    FULL("0123456789ABCDEF/:+-=*<>[]|.~"),

    /** Compact portrait viewports (360–384 dp): wider rain column spacing and medium ASCII pool. */
    COMPACT("0123456789/:+-=|."),

    /** Tight or colliding viewports (≤ 340 dp or logo clamped): sparse columns and minimal ASCII pool. */
    SPARSE("01|:."),
}

/**
 * Pure geometry output for the matrix-rain loading splash. All coordinates and sizes share the
 * caller's units (`dp` when `density == 1f`, `px` when `density == displayMetrics.density`).
 */
data class SplashLayoutResult(
    val cellWidth: Float,
    val cellHeight: Float,
    val logoTextSize: Float,
    val logoOriginX: Float,
    val logoOriginY: Float,
    val logoWidth: Float,
    val logoHeight: Float,
    /** Scaled inter-letter whitespace width (1 cell column). */
    val letterSpacing: Float,
    /** Live-text caption text size in the caller's units (never below the caption floor). */
    val captionTextSize: Float,
    /** Left edge of the caption's cap-height ink box. */
    val captionOriginX: Float,
    /** Top edge of the caption's cap-height ink box, one cell below the wordmark's last row. */
    val captionOriginY: Float,
    /** Baseline the caption is drawn on (`captionOriginY + captionHeight`; `AGENT` has no descenders). */
    val captionBaselineY: Float,
    /** Width of the caption's ink box, without the trailing tracking unit. */
    val captionWidth: Float,
    /** Height of the caption's cap-height ink box. */
    val captionHeight: Float,
    /** Extra advance added after every caption glyph, in caller units. */
    val captionLetterSpacing: Float,
    /** Air between the wordmark's last row and the caption's caps. */
    val captionGap: Float,
    /** Total height of the centred block: wordmark + gap + caption ink box. */
    val blockHeight: Float,
    /** Top edge of the centred block (equal to [logoOriginY]). */
    val blockOriginY: Float,
    val rainDensityTier: RainDensityTier,
    val rainColumnCount: Int,
    val rainCellWidth: Float,
    val rainCellHeight: Float,
    val rainTextSize: Float,
    val rainGlyphPool: String,
    /** True when the 7 dp cell-height floor was satisfied without overflowing the bounding box. */
    val floorHeld: Boolean,
    /** True when the caption never dropped below [TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP]. */
    val captionFloorHeld: Boolean,
    /** True when the caption floor forced the block past the height budget, so rain gave way. */
    val blockExceedsBudget: Boolean,
) {
    val cellAspect: Float get() = if (cellHeight > 0f) cellWidth / cellHeight else 0f
}

/**
 * Pure layout and motion-policy rules for the agent loading splash.
 *
 * Kept independent of Android view classes so JVM unit tests pin sizing, centring, aspect
 * preservation, cell-height floor, rain sacrifice, and reduced-motion rules across every target
 * viewport size.
 */
object TensorFoldSplashLayout {
    /** The wordmark's companion caption: live text in the panel's mono, never ASCII cells. */
    const val CAPTION_TEXT: String = "AGENT"

    /** Caption floor: the panel's 10 sp tracked-caps voice is the smallest legible size. */
    const val CAPTION_MIN_TEXT_SIZE_DP: Float = 10.0f

    /** The panel's caps tracking, matching `android:letterSpacing="0.12"` on every caps label. */
    const val CAPTION_TRACKING_EM: Float = 0.12f

    /** Air between the wordmark's last row and the caption's caps, in wordmark cells. */
    const val CAPTION_GAP_CELLS: Float = 1.0f

    /** Target logo span as a fraction of available width (brief target: ~72–80 %). */
    const val TARGET_WIDTH_FRACTION: Float = 0.76f

    /** Maximum logo span as a fraction of available width so edges never clip. */
    const val MAX_WIDTH_FRACTION: Float = 0.90f

    /** Maximum logo span as a fraction of available height (brief cap: ≤ ~55 %). */
    const val MAX_HEIGHT_FRACTION: Float = 0.55f

    /** Minimum cell height in dp before the bounding-box ceiling overrides it. */
    const val MIN_CELL_HEIGHT_DP: Float = 7.0f

    /** Frame rate cap for the Choreographer loop (20 fps -> 50 ms frame interval). */
    const val MAX_FPS: Int = 20
    const val FRAME_INTERVAL_MS: Long = 1_000L / MAX_FPS
    const val FRAME_INTERVAL_NS: Long = 1_000_000_000L / MAX_FPS

    private const val SPARSE_WIDTH_DP: Float = 340f
    private const val SPARSE_HEIGHT_DP: Float = 360f
    private const val COMPACT_WIDTH_DP: Float = 400f

    /**
     * Maps available area and font metrics to the ASCII logo cell size, the centred
     * wordmark-plus-caption block, and the rain column/glyph budget.
     *
     * The block is what gets centred and fitted: the wordmark's seven rows, one cell of air, then
     * the caption's cap-height ink box. The caption is set at the wordmark's cell height, which
     * lands on the panel's 10 sp caps voice at phone widths and scales with the mark on the
     * unfolded viewport, and it never falls below [CAPTION_MIN_TEXT_SIZE_DP]: when the budget is
     * short the wordmark shrinks and the rain thins out rather than the caption.
     *
     * Pass `density = 1f` to compute in dp, or `displayMetrics.density` to compute directly in px.
     */
    fun compute(
        availableWidth: Float,
        availableHeight: Float,
        fontMetrics: SplashFontMetrics = SplashFontMetrics.JETBRAINS_MONO,
        density: Float = 1f,
    ): SplashLayoutResult {
        require(density > 0f && density.isFinite()) { "density must be positive: $density" }
        if (availableWidth <= 0f || availableHeight <= 0f) {
            return SplashLayoutResult(
                cellWidth = 0f,
                cellHeight = 0f,
                logoTextSize = 0f,
                logoOriginX = 0f,
                logoOriginY = 0f,
                logoWidth = 0f,
                logoHeight = 0f,
                letterSpacing = 0f,
                captionTextSize = 0f,
                captionOriginX = 0f,
                captionOriginY = 0f,
                captionBaselineY = 0f,
                captionWidth = 0f,
                captionHeight = 0f,
                captionLetterSpacing = 0f,
                captionGap = 0f,
                blockHeight = 0f,
                blockOriginY = 0f,
                rainDensityTier = RainDensityTier.SPARSE,
                rainColumnCount = 0,
                rainCellWidth = 0f,
                rainCellHeight = 0f,
                rainTextSize = 0f,
                rainGlyphPool = RainDensityTier.SPARSE.glyphPool,
                floorHeld = false,
                captionFloorHeld = false,
                blockExceedsBudget = false,
            )
        }

        val cellAspect = fontMetrics.logoCellAspect
        val minCellHeight = MIN_CELL_HEIGHT_DP * density
        val minCaptionTextSize = CAPTION_MIN_TEXT_SIZE_DP * density
        val targetWidth = availableWidth * TARGET_WIDTH_FRACTION
        val maxWidth = availableWidth * MAX_WIDTH_FRACTION
        val maxHeight = availableHeight * MAX_HEIGHT_FRACTION

        // Rows, the one-cell gap, and the caption's cap box all scale with the cell, so above the
        // caption floor the block is a fixed multiple of it and the height ceiling divides by
        // that multiple instead of by the row count alone.
        val blockCellPitch = OmdroidAsciiLogo.ROW_COUNT + CAPTION_GAP_CELLS + fontMetrics.capHeightPerEm

        val idealCellHeight = (targetWidth / OmdroidAsciiLogo.COLUMNS) / cellAspect
        val ceilingByHeight = maxHeight / blockCellPitch
        val ceilingByWidth = maxWidth / (OmdroidAsciiLogo.COLUMNS * cellAspect)
        val maxAllowedCellHeight = minOf(ceilingByHeight, ceilingByWidth)

        val raisedToFloor = idealCellHeight < minCellHeight
        val clampedByBounds = maxOf(idealCellHeight, minCellHeight) > maxAllowedCellHeight

        var cellHeight =
            if (maxAllowedCellHeight < minCellHeight) {
                // Floor and bounding box collide in a tiny viewport: keep the word inside bounds
                // with exact aspect and sacrifice rain columns/glyphs first.
                maxAllowedCellHeight
            } else {
                idealCellHeight.coerceIn(minCellHeight, maxAllowedCellHeight)
            }

        // The caption floor outranks the height budget: shorten the wordmark to hold it, never the
        // caption. Only floor-forced blocks can reach this branch, because a scaled caption keeps
        // the block inside the 55 % cap by construction.
        if (cellHeight < minCaptionTextSize) {
            val roomForWordmark = availableHeight - fontMetrics.capHeightPerEm * minCaptionTextSize
            val tallestFloorCell = roomForWordmark / (OmdroidAsciiLogo.ROW_COUNT + CAPTION_GAP_CELLS)
            cellHeight = minOf(cellHeight, tallestFloorCell.coerceAtLeast(0f))
        }

        val cellWidth = cellHeight * cellAspect
        val floorHeld = cellHeight + 1e-3f >= minCellHeight

        val logoWidth = cellWidth * OmdroidAsciiLogo.COLUMNS
        val logoHeight = cellHeight * OmdroidAsciiLogo.ROW_COUNT
        val captionTextSize = maxOf(minCaptionTextSize, cellHeight)
        val captionHeight = captionTextSize * fontMetrics.capHeightPerEm
        val captionGap = cellHeight * CAPTION_GAP_CELLS
        // Ink width: advances plus the tracking between glyphs only — the tracking unit Android
        // appends after the final glyph is trailing air, not ink.
        val captionWidth =
            captionTextSize *
                (CAPTION_TEXT.length * fontMetrics.advancePerEm + (CAPTION_TEXT.length - 1) * CAPTION_TRACKING_EM)
        val blockHeight = logoHeight + captionGap + captionHeight
        val blockOriginY = (availableHeight - blockHeight) * 0.5f
        val logoOriginX = (availableWidth - logoWidth) * 0.5f
        val logoOriginY = blockOriginY
        val captionOriginX = (availableWidth - captionWidth) * 0.5f
        val captionOriginY = logoOriginY + logoHeight + captionGap
        val logoTextSize = cellHeight / fontMetrics.logoRowPitchPerEm
        val blockExceedsBudget = blockHeight > maxHeight + 1e-3f

        val widthDp = availableWidth / density
        val heightDp = availableHeight / density
        val rainTier =
            when {
                raisedToFloor || clampedByBounds || blockExceedsBudget ||
                    widthDp < SPARSE_WIDTH_DP || heightDp < SPARSE_HEIGHT_DP ->
                    RainDensityTier.SPARSE
                widthDp < COMPACT_WIDTH_DP -> RainDensityTier.COMPACT
                else -> RainDensityTier.FULL
            }

        val rainCellHeight: Float
        val rainColumnWidth: Float
        val rainTextSize: Float
        when (rainTier) {
            RainDensityTier.FULL -> {
                rainCellHeight = 12f * density
                rainTextSize = rainCellHeight / fontMetrics.lineHeightPerEm
                rainColumnWidth = maxOf(rainTextSize * fontMetrics.advancePerEm * 1.45f, 11f * density)
            }
            RainDensityTier.COMPACT -> {
                rainCellHeight = 13f * density
                rainTextSize = rainCellHeight / fontMetrics.lineHeightPerEm
                rainColumnWidth = maxOf(rainTextSize * fontMetrics.advancePerEm * 2.0f, 16f * density)
            }
            RainDensityTier.SPARSE -> {
                rainCellHeight = 14f * density
                rainTextSize = rainCellHeight / fontMetrics.lineHeightPerEm
                rainColumnWidth = maxOf(rainTextSize * fontMetrics.advancePerEm * 3.0f, 26f * density)
            }
        }
        val rainColumnCount = (availableWidth / rainColumnWidth).toInt().coerceAtLeast(0)

        return SplashLayoutResult(
            cellWidth = cellWidth,
            cellHeight = cellHeight,
            logoTextSize = logoTextSize,
            logoOriginX = logoOriginX,
            logoOriginY = logoOriginY,
            logoWidth = logoWidth,
            logoHeight = logoHeight,
            letterSpacing = cellWidth * OmdroidAsciiLogo.LETTER_SPACING_COLUMNS,
            captionTextSize = captionTextSize,
            captionOriginX = captionOriginX,
            captionOriginY = captionOriginY,
            captionBaselineY = captionOriginY + captionHeight,
            captionWidth = captionWidth,
            captionHeight = captionHeight,
            captionLetterSpacing = captionTextSize * CAPTION_TRACKING_EM,
            captionGap = captionGap,
            blockHeight = blockHeight,
            blockOriginY = blockOriginY,
            rainDensityTier = rainTier,
            rainColumnCount = rainColumnCount,
            rainCellWidth = rainColumnWidth,
            rainCellHeight = rainCellHeight,
            rainTextSize = rainTextSize,
            rainGlyphPool = rainTier.glyphPool,
            floorHeld = floorHeld,
            captionFloorHeld = captionTextSize + 1e-3f >= minCaptionTextSize,
            blockExceedsBudget = blockExceedsBudget,
        )
    }

    /** Honours `Settings.Global.ANIMATOR_DURATION_SCALE == 0`: freeze to one static frame. */
    fun shouldAnimate(animatorDurationScale: Float): Boolean =
        animatorDurationScale.isFinite() && animatorDurationScale > 0f
}
