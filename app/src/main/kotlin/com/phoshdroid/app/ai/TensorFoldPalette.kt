package com.phoshdroid.app.ai

import kotlin.math.pow

/**
 * Brand colour tokens for TensorFold mode and the standalone TensorFold flavour.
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
    val DARK =
        TensorFoldColors(
            background = 0xFF05071F.toInt(),
            surface = 0xFF10142F.toInt(),
            surfaceVariant = 0xFF1B2145.toInt(),
            primary = 0xFF4C5BF5.toInt(),
            onPrimary = 0xFFFFFFFF.toInt(),
            primaryContainer = 0xFF232B7A.toInt(),
            onPrimaryContainer = 0xFFE8EAF6.toInt(),
            accent = 0xFFE85D9E.toInt(),
            onSurface = 0xFFE8EAF6.toInt(),
            onSurfaceVariant = 0xFFA9B0D0.toInt(),
            outline = 0xFF2B3260.toInt(),
            errorSurface = 0xFF2A1226.toInt(),
            onErrorSurface = 0xFFFFD6E5.toInt(),
        )

    val LIGHT =
        TensorFoldColors(
            background = 0xFFF6F7FC.toInt(),
            surface = 0xFFFFFFFF.toInt(),
            surfaceVariant = 0xFFEDEFFA.toInt(),
            primary = 0xFF2336B8.toInt(),
            onPrimary = 0xFFFFFFFF.toInt(),
            primaryContainer = 0xFFDFE4FF.toInt(),
            onPrimaryContainer = 0xFF101A6B.toInt(),
            accent = 0xFFB02E6E.toInt(),
            onSurface = 0xFF0B1030.toInt(),
            onSurfaceVariant = 0xFF4A5170.toInt(),
            outline = 0xFFC9CFE8.toInt(),
            errorSurface = 0xFFFDECF2.toInt(),
            onErrorSurface = 0xFF7A103D.toInt(),
        )

    fun forNightMode(isNight: Boolean): TensorFoldColors = if (isNight) DARK else LIGHT

    /** Every text/background pair rendered by `TensorFoldActivity` and the chat page. */
    fun uiContrastPairs(colors: TensorFoldColors): List<ContrastPair> =
        listOf(
            // Brand header banner (20sp bold large title on primary -> accent gradient)
            ContrastPair("header title on gradient start (primary)", colors.onPrimary, colors.primary, isLargeText = true),
            ContrastPair("header title on gradient midpoint", colors.onPrimary, WcagContrast.midpoint(colors.primary, colors.accent), isLargeText = true),
            ContrastPair("header title on gradient end (accent)", colors.onPrimary, colors.accent, isLargeText = true),
            // Control bar & cards on surface
            ContrastPair("status / primary text on surface", colors.onSurface, colors.surface),
            ContrastPair("secondary / metadata text on surface", colors.onSurfaceVariant, colors.surface),
            ContrastPair("dialog positive action (accent) on surface", colors.accent, colors.surface),
            // Selected model row, Stop button, disabled Start button, expected badge on surfaceVariant
            ContrastPair("selected row / Stop button text on surfaceVariant", colors.onSurface, colors.surfaceVariant),
            ContrastPair("secondary / disabled Start / expected badge on surfaceVariant", colors.onSurfaceVariant, colors.surfaceVariant),
            ContrastPair("Not installed badge (accent) on surfaceVariant", colors.accent, colors.surfaceVariant),
            // Primary Start button & chat Send / user bubble
            ContrastPair("Start / Send / user bubble text on primary", colors.onPrimary, colors.primary),
            // Verified badge & no-models notice banner
            ContrastPair("verified badge / notice banner on primaryContainer", colors.onPrimaryContainer, colors.primaryContainer),
            // Page background & recessed Not installed row
            ContrastPair("body text on background", colors.onSurface, colors.background),
            ContrastPair("headings / Not installed row text on background", colors.onSurfaceVariant, colors.background),
            // Error card & chat error bubble
            ContrastPair("error text on errorSurface", colors.onErrorSurface, colors.errorSurface),
            ContrastPair("error copy hint on errorSurface", colors.onSurfaceVariant, colors.errorSurface),
        )
}

/** Pure WCAG 2.1 relative-luminance and contrast-ratio calculator for JVM tests. */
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

    fun midpoint(aArgb: Int, bArgb: Int): Int {
        val r = (((aArgb ushr 16) and 0xFF) + ((bArgb ushr 16) and 0xFF)) / 2
        val g = (((aArgb ushr 8) and 0xFF) + ((bArgb ushr 8) and 0xFF)) / 2
        val b = ((aArgb and 0xFF) + (bArgb and 0xFF)) / 2
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun linearise(channel8Bit: Int): Double {
        val s = channel8Bit / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
}
