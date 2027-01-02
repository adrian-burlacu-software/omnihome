package com.phoshdroid.app

import java.util.Properties

/** Surface and terminal color palette derived from the active Omarchy HomeTheme. */
internal data class TerminalPalette(
    val background: Int,
    val foreground: Int,
    val cursor: Int,
    val barBackground: Int,
    val barBorder: Int,
    val keySurface: Int,
    val keyPressed: Int,
    val keyText: Int,
    val keyHint: Int,
    val accent: Int,
    val accentText: Int,
    val hudBackground: Int,
    val hudText: Int,
    val isLight: Boolean,
    val ansi: List<Int>,
) {
    /** Builds the Properties format expected by TerminalColorScheme.updateWith(). */
    fun toColorSchemeProperties(): Properties = Properties().apply {
        setProperty("background", hexRgb(background))
        setProperty("foreground", hexRgb(foreground))
        setProperty("cursor", hexRgb(cursor))
        ansi.forEachIndexed { index, color ->
            setProperty("color$index", hexRgb(color))
        }
    }

    companion object {
        fun hexRgb(color: Int): String = String.format("#%06x", color and 0x00ffffff)

        fun from(theme: HomeTheme): TerminalPalette {
            val light = theme.isLight
            val bg = theme.background or 0xff000000.toInt()
            val fg = theme.foreground or 0xff000000.toInt()
            val accent = theme.accent or 0xff000000.toInt()
            val cursor = if (homeContrast(bg, accent) >= 2.8) accent else fg
            val accentText = if (homeContrast(accent, bg) >= homeContrast(accent, fg)) bg else fg

            val barBg = homeBlend(bg, theme.panel or 0xff000000.toInt(), if (light) 0.72f else 0.85f)
            val barBorder = homeAlpha(fg, if (light) 38 else 32)
            val keySurface = homeBlend(barBg, fg, if (light) 0.05f else 0.06f)
            val keyPressed = homeBlend(barBg, accent, if (light) 0.24f else 0.30f)
            val keyHint = homeBlend(fg, barBg, 0.48f)
            val hudBg = homeAlpha(homeBlend(bg, theme.panel or 0xff000000.toInt(), 0.7f), 232)

            val red = theme.orange or 0xff000000.toInt()
            val green = theme.green or 0xff000000.toInt()
            val yellow = theme.yellow or 0xff000000.toInt()
            val blue = accent
            val magenta = theme.purple or 0xff000000.toInt()
            val cyan = homeBlend(accent, green, 0.45f)

            val black = if (light) homeBlend(fg, bg, 0.12f) else homeBlend(bg, fg, 0.12f)
            val white = if (light) homeBlend(bg, fg, 0.28f) else homeBlend(fg, bg, 0.14f)
            val brightBlack = homeBlend(bg, fg, 0.45f)
            val brightShift = if (light) 0xff000000.toInt() else 0xffffffff.toInt()
            val brightAmount = if (light) 0.14f else 0.18f

            val ansi = listOf(
                black,
                red,
                green,
                yellow,
                blue,
                magenta,
                cyan,
                white,
                brightBlack,
                homeBlend(red, brightShift, brightAmount),
                homeBlend(green, brightShift, brightAmount),
                homeBlend(yellow, brightShift, brightAmount),
                homeBlend(blue, brightShift, brightAmount),
                homeBlend(magenta, brightShift, brightAmount),
                homeBlend(cyan, brightShift, brightAmount),
                if (light) fg else homeBlend(fg, 0xffffffff.toInt(), 0.22f),
            )

            return TerminalPalette(
                background = bg,
                foreground = fg,
                cursor = cursor,
                barBackground = barBg,
                barBorder = barBorder,
                keySurface = keySurface,
                keyPressed = keyPressed,
                keyText = fg,
                keyHint = keyHint,
                accent = accent,
                accentText = accentText,
                hudBackground = hudBg,
                hudText = fg,
                isLight = light,
                ansi = ansi,
            )
        }
    }
}
