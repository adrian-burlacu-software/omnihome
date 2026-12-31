package com.phoshdroid.app

import android.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sqrt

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

    @Test fun `dp-calibrated box blur radii and viewport crop avoid over-blurring ultrawide wallpapers`() {
        // 16:9 wallpaper (6016x3384) center-cropped to a portrait phone (720x1640) must crop width tightly.
        val crop = HomeGlass.centerCropRect(6016, 3384, 720, 1640)
        assertEquals(3384, crop.height)
        assertTrue(crop.width in 1480..1490, "Unexpected portrait crop width=${crop.width}")
        assertEquals((6016 - crop.width) / 2, crop.left)

        // Verify 3-pass Kovesi radii match requested sigma within 0.4 px across chrome & sheet targets.
        for (targetSigma in listOf(2.0f, 4.2f, 6.4f, 8.0f)) {
            val radii = HomeGlass.boxBlurRadii(targetSigma, passes = 3)
            assertEquals(3, radii.size)
            val achievedSigma = sqrt(radii.sumOf { r -> r * (r + 1) } / 3.0).toFloat()
            assertTrue(
                abs(achievedSigma - targetSigma) < 0.45f,
                "target=$targetSigma achieved=$achievedSigma radii=${radii.toList()}",
            )
        }

        // Simulate a 180x410 viewport working bitmap (0.5 px/dp on 360x820dp phone) with a bright horizon band:
        // blur at sigma=9.5dp must soften the sharp seam while preserving strong macro glow (not flat mud).
        val w = 180
        val h = 410
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w
            if (y in 180..240) 0xffff8855.toInt() else 0xff221838.toInt()
        }
        val radii = HomeGlass.boxBlurRadii(9.5f * 0.5f, passes = 3)
        HomeGlass.blurPixels(pixels, w, h, radii, vibrancy = 1.25f)
        val bandCenterR = (pixels[210 * w + 90] ushr 16) and 0xff
        val farDarkR = (pixels[40 * w + 90] ushr 16) and 0xff
        val seamBeforeR = (pixels[178 * w + 90] ushr 16) and 0xff
        assertTrue(bandCenterR > 210, "Bright band should stay luminous, got red=$bandCenterR")
        assertTrue(farDarkR < 50, "Dark region should stay deep, got red=$farDarkR")
        assertTrue(seamBeforeR in 60..190, "Sharp edge should bloom smoothly, got red=$seamBeforeR")
    }

    @Test fun `every Omarchy theme in day and night uses translucent glass and readable active tabs`() {
        for (variants in HomeAppearance.variants.values) {
            for ((isDay, palette) in listOf(true to variants.day, false to variants.night)) {
                assertEquals(isDay, palette.isLight, palette.name)
                for (tier in HomeGlassTier.entries) {
                    val spec = palette.glassSpec(tier, hasBackdrop = true)
                    val alpha = (spec.fill ushr 24) and 0xff
                    assertTrue(alpha in 90..200, "${palette.name} $tier alpha=$alpha")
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

    @Test fun `sheet glass stays translucent under live system blur and raises opacity when blur is off`() {
        for (variants in HomeAppearance.variants.values) {
            for (palette in listOf(variants.day, variants.night)) {
                val live = palette.glassSpec(HomeGlassTier.SHEET, hasBackdrop = false, crossWindowBlur = true)
                val fallback = palette.glassSpec(HomeGlassTier.SHEET, hasBackdrop = false, crossWindowBlur = false)
                val liveAlpha = (live.fallbackFill ushr 24) and 0xff
                val fallbackAlpha = (fallback.fallbackFill ushr 24) and 0xff
                assertEquals((live.fill ushr 24) and 0xff, liveAlpha, "${palette.name} live sheet alpha")
                assertTrue(fallbackAlpha - liveAlpha >= 45, "${palette.name} fallback=$fallbackAlpha live=$liveAlpha")
                assertTrue(liveAlpha in 135..175, "${palette.name} live alpha=$liveAlpha")
                assertTrue(fallbackAlpha in 200..225, "${palette.name} fallback alpha=$fallbackAlpha")
            }
        }
    }

    @Test fun `live per-view blur radii scale by tier and density for Samsung and Xiaomi backends`() {
        for (density in listOf(2.0f, 2.33f, 2.81f, 3.5f)) {
            for (backend in listOf(LiveViewBlurBackend.SAMSUNG, LiveViewBlurBackend.XIAOMI)) {
                val chrome = HomeGlass.liveBlurRadiusPx(HomeGlassTier.CHROME, density, backend)
                val sheet = HomeGlass.liveBlurRadiusPx(HomeGlassTier.SHEET, density, backend)
                val dialog = HomeGlass.liveBlurRadiusPx(HomeGlassTier.DIALOG, density, backend)
                val ambient = HomeGlass.liveAmbientBlurRadiusPx(density, backend)
                assertTrue(chrome in 32..130, "$backend density=$density chrome=$chrome")
                assertTrue(sheet in 64..220, "$backend density=$density sheet=$sheet")
                assertEquals(sheet, dialog, "$backend density=$density dialog matches sheet")
                assertTrue(sheet > chrome, "$backend sheet ($sheet) must blur more deeply than chrome ($chrome)")
                assertTrue(ambient in 48..180, "$backend density=$density ambient=$ambient")
            }
            assertEquals(0, HomeGlass.liveBlurRadiusPx(HomeGlassTier.CHROME, density, LiveViewBlurBackend.NONE))
            assertEquals(0, HomeGlass.liveAmbientBlurRadiusPx(density, LiveViewBlurBackend.NONE))
        }
    }
}
