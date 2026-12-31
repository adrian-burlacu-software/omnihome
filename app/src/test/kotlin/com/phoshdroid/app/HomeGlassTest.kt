package com.phoshdroid.app

import android.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HomeGlassTest {
    @Test fun `separable blur preserves uniform colours and smooths sharp transitions`() {
        val uniform = IntArray(25) { 0xff3a5f8c.toInt() }
        HomeGlass.blurPixels(uniform, 5, 5, radius = 3, passes = 3, vibrancy = 1f)
        assertTrue(uniform.all { it == 0xff3a5f8c.toInt() })

        val split = IntArray(20 * 10) { i -> if (i % 20 < 10) 0xff102030.toInt() else 0xffe0c0a0.toInt() }
        HomeGlass.blurPixels(split, 20, 10, radius = 3, passes = 3, vibrancy = 1f)
        val seamLeft = (split[5 * 20 + 9] ushr 16) and 0xff
        val seamRight = (split[5 * 20 + 10] ushr 16) and 0xff
        assertTrue(seamLeft in 0x30..0xb0, "Expected softened left seam red=$seamLeft")
        assertTrue(seamRight in 0x40..0xd0, "Expected softened right seam red=$seamRight")
        assertTrue(seamRight >= seamLeft)

        val single = intArrayOf(0xff804020.toInt())
        HomeGlass.blurPixels(single, 1, 1, radius = 7, passes = 3, vibrancy = 1.15f)
        assertEquals(0xff, (single[0] ushr 24) and 0xff)
    }

    @Test fun `every Omarchy theme in day and night uses translucent glass and readable active tabs`() {
        for (variants in HomeAppearance.variants.values) {
            for ((isDay, palette) in listOf(true to variants.day, false to variants.night)) {
                assertEquals(isDay, palette.isLight, palette.name)
                for (tier in HomeGlassTier.entries) {
                    val spec = palette.glassSpec(tier, hasBackdrop = true)
                    val alpha = (spec.fill ushr 24) and 0xff
                    assertTrue(alpha in 120..240, "${palette.name} $tier alpha=$alpha")
                    if (tier == HomeGlassTier.ACTIVE_TAB) {
                        assertEquals(palette.accent, spec.indicator)
                    } else {
                        assertEquals(Color.TRANSPARENT, spec.indicator)
                    }
                }
                val tabSpec = palette.glassSpec(HomeGlassTier.ACTIVE_TAB)
                val tabOpaque = tabSpec.fill or 0xff000000.toInt()
                val contrast = homeContrast(tabOpaque, palette.foreground)
                assertTrue(contrast >= 4.5, "${palette.name} (day=$isDay) active tab contrast=$contrast")
            }
        }
    }

    @Test fun `focus border adapts to filled buttons and stays distinct from fill`() {
        for (variants in HomeAppearance.variants.values) {
            for (palette in listOf(variants.day, variants.night)) {
                assertEquals(palette.accent, homeFocusBorder(palette.panel, palette))
                assertEquals(palette.accent, homeFocusBorder(palette.background, palette))
                for (cta in listOf(palette.accent, palette.green, palette.orange)) {
                    val border = homeFocusBorder(cta, palette)
                    assertNotEquals(Color.TRANSPARENT, border)
                    val contrast = homeContrast(cta, border)
                    assertTrue(contrast >= 2.6, "${palette.name} CTA focus contrast=$contrast")
                }
            }
        }
    }

    @Test fun `tinted glyph tiles keep icon graphics legible in all themes`() {
        for (variants in HomeAppearance.variants.values) {
            for (palette in listOf(variants.day, variants.night)) {
                for (glyphColor in palette.swatches) {
                    val spec = palette.tintedTileSpec(glyphColor, hasBackdrop = false)
                    val surface = spec.fill or 0xff000000.toInt()
                    val contrast = homeContrast(surface, glyphColor)
                    assertTrue(contrast >= 3.0, "${palette.name} glyph contrast=$contrast")
                }
            }
        }
    }
}
