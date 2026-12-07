package com.phoshdroid.app.ai

import kotlin.math.pow

/**
 * Colour tokens for the native Omdroid Agent panel and the standalone TensorFold flavour.
 *
 * One art direction, two modes: gallery / Swiss editorial, the same system the chat WebView
 * renders (`rootfs/overlay/etc/phoshdroid/ai/web/src/styles.css`). Structure is carried by
 * hairlines and whitespace; there are no gradients, no filled pills and no card shadows.
 *
 * Defined once here (matching `values/colors_tensorfold.xml` and `values-night/colors_tensorfold.xml`)
 * so both live DayNight re-theming in `TensorFoldActivity` and pure JVM WCAG contrast tests read
 * the exact same ARGB values.
 */
data class TensorFoldColors(
    val background: Int,
    val surface: Int,
    val surfaceVariant: Int,
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val accent: Int,
    /** The accent where it is a glyph rather than a dot: light mode needs a darker cut for AA. */
    val accentText: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val errorSurface: Int,
    val onErrorSurface: Int,
)

/** One foreground/background pair rendered in the UI, with its minimum WCAG 2.1 contrast requirement. */
data class ContrastPair(
    val name: String,
    val foreground: Int,
    val background: Int,
    val isLargeText: Boolean = false,
) {
    val minimumRatio: Double get() = if (isLargeText) WcagContrast.MIN_LARGE_TEXT else WcagContrast.MIN_BODY_TEXT
}

object TensorFoldPalette {
    /**
     * Paper is the panel's default surface, independent of the system dark-mode setting, because the
     * chat page it hosts renders paper by default. `TensorFoldActivity` pins
     * `AppCompatDelegate.MODE_NIGHT_NO` to that effect.
     *
     * TODO(r20+): when the app grows a stored appearance preference, feed it into
     * `forNightMode()` here and drop the pinned mode — the night palette below is already colour-
     * checked, it is simply unreachable while the mode is pinned.
     */
    const val DEFAULT_IS_NIGHT: Boolean = false

    /** Paper and ink: `#f2efe9` page, `#12100e` ink, one vermilion signal `#e23d1b`. */
    val LIGHT =
        TensorFoldColors(
            background = 0xFFF2EFE9.toInt(), // paper
            surface = 0xFFF7F4EE.toInt(),
            surfaceVariant = 0xFFE8E5DF.toInt(), // ink at 4.5% over paper
            primary = 0xFF12100E.toInt(), // ink: the filled action
            onPrimary = 0xFFF2EFE9.toInt(), // paper on ink
            primaryContainer = 0xFFF7F4EE.toInt(), // quiet notice panel
            onPrimaryContainer = 0xFF5A564E.toInt(),
            accent = 0xFFE23D1B.toInt(),
            accentText = 0xFFB83410.toInt(), // 5.17:1 on paper, where the raw vermilion is 3.72:1
            onSurface = 0xFF12100E.toInt(),
            onSurfaceVariant = 0xFF5A564E.toInt(), // ink-2
            outline = 0xFFD3D0CA.toInt(), // ink at 14% over paper
            errorSurface = 0xFFF0E0D8.toInt(), // accent at 8% over paper
            onErrorSurface = 0xFF9C2B0C.toInt(),
        )

    /** Charcoal and bone with the signal lifted for contrast: `#0c0c0d`, `#ede7dc`, `#ff5a36`. */
    val DARK =
        TensorFoldColors(
            background = 0xFF0C0C0D.toInt(),
            surface = 0xFF141416.toInt(),
            surfaceVariant = 0xFF1A1A1C.toInt(), // bone at 5% over charcoal
            primary = 0xFFEDE7DC.toInt(), // bone: the filled action
            onPrimary = 0xFF0C0C0D.toInt(),
            primaryContainer = 0xFF141416.toInt(),
            onPrimaryContainer = 0xFFA8A29A.toInt(),
            accent = 0xFFFF5A36.toInt(),
            accentText = 0xFFFF5A36.toInt(), // already 6.30:1 on charcoal
            onSurface = 0xFFEDE7DC.toInt(),
            onSurfaceVariant = 0xFFA8A29A.toInt(),
            outline = 0xFF2C2B2A.toInt(), // bone at 14% over charcoal
            errorSurface = 0xFF2B1B19.toInt(), // accent at 10% over charcoal
            onErrorSurface = 0xFFFF5A36.toInt(),
        )

    fun forNightMode(isNight: Boolean): TensorFoldColors = if (isNight) DARK else LIGHT

    /** The palette the panel starts in. */
    fun default(): TensorFoldColors = forNightMode(DEFAULT_IS_NIGHT)

    /** Every text/background pair the native panel and its dialogs render. */
    fun uiContrastPairs(colors: TensorFoldColors): List<ContrastPair> =
        listOf(
            // Masthead: wordmark left, clock right, status line beneath
            ContrastPair("masthead wordmark on page", colors.onSurface, colors.background),
            ContrastPair("masthead clock on page", colors.onSurfaceVariant, colors.background),
            ContrastPair("status line on page", colors.onSurfaceVariant, colors.background),
            // The live dot is a graphic, not text: 3:1 non-text contrast applies
            ContrastPair("status dot (accent) on page", colors.accent, colors.background, isLargeText = true),
            // Body and meta text on the raised surface
            ContrastPair("body text on surface", colors.onSurface, colors.surface),
            ContrastPair("secondary / meta text on surface", colors.onSurfaceVariant, colors.surface),
            // Selected model row, disabled fill, progress track
            ContrastPair("selected row / disabled control text on surfaceVariant", colors.onSurface, colors.surfaceVariant),
            ContrastPair("selected row meta / disabled label on surfaceVariant", colors.onSurfaceVariant, colors.surfaceVariant),
            // Delete / stop-as-text: the accent as a glyph needs its darker cut on paper
            ContrastPair("accent text on page", colors.accentText, colors.background),
            ContrastPair("accent text / delete action on surface", colors.accentText, colors.surface),
            // Filled primary action (Start, Open chat)
            ContrastPair("primary action label on primary", colors.onPrimary, colors.primary),
            // No-models notice
            ContrastPair("notice text on notice panel", colors.onPrimaryContainer, colors.primaryContainer),
            // Error panel
            ContrastPair("error text on error surface", colors.onErrorSurface, colors.errorSurface),
            ContrastPair("error copy hint on error surface", colors.onSurfaceVariant, colors.errorSurface),
            // Dialogs are drawn on the surface token
            ContrastPair("dialog title on surface", colors.onSurface, colors.surface),
            ContrastPair("dialog message on surface", colors.onSurfaceVariant, colors.surface),
        )
}

/**
 * Pure WCAG 2.1 relative-luminance and contrast-ratio calculator for JVM tests.
 *
 * A hairline is structure, not text: `outline` is composited (ink at 14% over the page) and is not
 * covered by the text-contrast gate.
 */
object WcagContrast {
    const val MIN_BODY_TEXT: Double = 4.5
    const val MIN_LARGE_TEXT: Double = 3.0

    fun relativeLuminance(argb: Int): Double {
        val r = linearise((argb ushr 16) and 0xFF)
        val g = linearise((argb ushr 8) and 0xFF)
        val b = linearise(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun ratio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun linearise(channel8Bit: Int): Double {
        val s = channel8Bit / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}
