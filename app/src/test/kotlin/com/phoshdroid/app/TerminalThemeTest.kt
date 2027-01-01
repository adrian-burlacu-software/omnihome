package com.phoshdroid.app

import com.termux.terminal.TerminalColorScheme
import com.termux.terminal.TextStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TerminalThemeTest {
    @Test fun `every Omarchy theme produces a valid high-contrast terminal color scheme for night and day`() {
        val scheme = TerminalColorScheme()
        for (variant in HomeAppearance.variants.values) {
            for (theme in listOf(variant.night, variant.day)) {
                val palette = TerminalPalette.from(theme)
                val props = palette.toColorSchemeProperties()
                assertEquals(19, props.size, "Expected bg + fg + cursor + 16 ANSI colors for ${theme.id}")
                scheme.updateWith(props)

                assertEquals(palette.background, scheme.mDefaultColors[TextStyle.COLOR_INDEX_BACKGROUND])
                assertEquals(palette.foreground, scheme.mDefaultColors[TextStyle.COLOR_INDEX_FOREGROUND])
                assertEquals(palette.cursor, scheme.mDefaultColors[TextStyle.COLOR_INDEX_CURSOR])
                assertTrue(
                    homeContrast(palette.background, palette.cursor) >= 2.8,
                    "Cursor contrast too low for ${theme.id} (light=${palette.isLight})",
                )
                assertTrue(
                    homeContrast(palette.accent, palette.accentText) >= 2.8,
                    "Accent button text contrast too low for ${theme.id} (light=${palette.isLight})",
                )
            }
        }
    }
}
