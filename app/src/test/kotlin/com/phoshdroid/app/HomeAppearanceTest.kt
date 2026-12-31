package com.phoshdroid.app

import java.io.File
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HomeAppearanceTest {
    @Test fun `old wallpaper indexes survive without rewriting the legacy key`() {
        listOf("0-winding-road.webp", "3-sunset-lake.webp", "4-omakub.webp").forEachIndexed { index, name ->
            val appearance = HomeAppearance.read(mapOf("wallpaper" to index, "pins" to "camera"))
            assertEquals(name, appearance.wallpaper)
            assertEquals(HomeMode.NIGHT, appearance.mode)
            assertFalse("wallpaper" in appearance.values())
            assertFalse("pins" in appearance.values())
            val overrides = appearance.themed(HomeAppearance.themes.last())
            assertEquals(overrides, HomeAppearance.read(overrides.values() + ("wallpaper" to index)))
        }
    }

    @Test fun `fresh launcher follows Android but a saved Preview 3 appearance stays dark until changed`() {
        val fresh = HomeAppearance.read(emptyMap<String, Any>())
        assertEquals(HomeMode.SYSTEM, fresh.mode)
        assertFalse(fresh.systemWallpaper)
        val old = HomeAppearance.read(mapOf(
            "theme" to "gruvbox", "homePaper" to "", "density" to "SMALL", "labels" to false,
        ))
        assertEquals(HomeMode.NIGHT, old.mode)
        assertSame(old.theme, old.palette(systemNight = false))
        assertEquals("gruvbox", old.theme.id)
        assertEquals("", old.wallpaper)
        assertEquals(DrawerDensity.SMALL, old.density)
        assertFalse(old.labels)
        val changed = old.copy(mode = HomeMode.SYSTEM)
        assertEquals(changed, HomeAppearance.read(changed.values()))
        assertEquals(fresh, HomeAppearance.read(mapOf("homeMode" to "unknown", "systemWallpaper" to "yes")))
    }

    @Test fun `day and night stay fixed and system tracks Android without changing the selected theme`() {
        for (night in HomeAppearance.themes) {
            val day = night.forDay(true)
            assertEquals(night.id, day.id)
            assertEquals(night.name, day.name)
            assertEquals(night.wallpaper, day.wallpaper)
            assertSame(night, day.forDay(false))
            val follow = HomeAppearance(theme = night)
            assertSame(day, follow.palette(systemNight = false))
            assertSame(night, follow.palette(systemNight = true))
            for (systemNight in listOf(false, true)) {
                assertSame(day, follow.copy(mode = HomeMode.DAY).palette(systemNight))
                assertSame(night, follow.copy(mode = HomeMode.NIGHT).palette(systemNight))
            }
        }
    }

    @Test fun `Android wallpaper keeps the prior local choice through mode and theme changes`() {
        for (mode in HomeMode.entries) {
            for ((paper, _) in HomeAppearance.papers) {
                val local = HomeAppearance(wallpaper = paper, mode = mode, prewarm = false)
                val system = local.copy(systemWallpaper = true)
                val theme = HomeAppearance.themes.last()
                val result = HomeAppearance.read(system.themed(theme.forDay(true)).values())
                assertEquals(system.copy(theme = theme), result)
                assertEquals(local.copy(theme = theme), result.copy(systemWallpaper = false))
            }
        }
    }

    @Test fun `day palettes keep text and badge colors readable on both surfaces`() {
        for (night in HomeAppearance.themes) {
            val day = night.forDay(true)
            for (surface in listOf(day.background, day.panel)) {
                for (ink in day.swatches + day.yellow + day.foreground) {
                    val ratio = (luminance(surface) + 0.05) / (luminance(ink) + 0.05)
                    assertTrue(ratio >= 4.5, "${day.id} color ${ink.toUInt().toString(16)} contrast $ratio")
                }
            }
        }
    }

    @Test fun `square panel headings and inverted workspace numbers stay readable in every mode`() {
        for (variants in HomeAppearance.variants.values) {
            for (palette in listOf(variants.day, variants.night)) {
                val base = luminance(palette.background) + 0.05
                val active = luminance(palette.accent) + 0.05
                val ratio = maxOf(base, active) / minOf(base, active)
                assertTrue(ratio >= 4.5, "${palette.name} accent contrast $ratio")
                for (surface in listOf(palette.background, palette.panel)) {
                    val paper = luminance(surface) + 0.05
                    val text = luminance(palette.foreground) + 0.05
                    assertTrue(maxOf(paper, text) / minOf(paper, text) >= 4.5, palette.name)
                }
            }
        }
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = ((color ushr shift) and 255) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    @Test fun `only known wallpaper assets are accepted and each ships with the launcher`() {
        val papers = HomeAppearance.papers.map { it.first }
        assertEquals(papers.size, papers.distinct().size)
        val assets = listOf(File("src/homePreview/assets"), File("app/src/homePreview/assets")).first { it.isDirectory }
        papers.filter { it.isNotEmpty() }.forEach { path ->
            assertTrue(File(assets, path).isFile, path)
        }
        assertEquals(HomeAppearance(), HomeAppearance.read(mapOf(
            "theme" to "unknown", "homePaper" to "../../secret", "wallpaper" to -1,
            "clock" to "oops", "labels" to "false", "density" to 10,
        )))
    }

    @Test fun `each theme selects a matching background and keeps custom layout choices`() {
        val settings = HomeAppearance(
            clock = HomeClock.HIDDEN, density = DrawerDensity.SMALL, labels = false,
            swipeSearch = true, prewarm = false,
        )
        for (palette in HomeAppearance.themes) {
            val next = settings.themed(palette)
            assertEquals(palette.wallpaper, next.wallpaper)
            assertEquals(HomeClock.HIDDEN, next.clock)
            assertEquals(next, HomeAppearance.read(next.values()))
            val solid = next.copy(wallpaper = "")
            assertEquals(solid, HomeAppearance.read(solid.values()))
        }
    }

    @Test fun `grid fits a cover screen and adds columns when unfolded`() {
        for (density in DrawerDensity.entries) {
            assertTrue(density.columns(750) > density.columns(336))
            for (width in 260..1600) {
                assertTrue(density.columns(width) in 1..12)
                assertTrue(density.columns(width) * 56 <= width - if (width >= 600) 72 else 32)
            }
        }
        assertEquals(3, DrawerDensity.LARGE.columns(390))
        assertEquals(4, DrawerDensity.AUTO.columns(390))
        assertEquals(5, DrawerDensity.SMALL.columns(390))
    }

    @Test fun `moving a pin preserves all app identities and changes only their order`() {
        val pins = HomeLibrary.dock
        val swapped = pins.reordered(1, 2)
        assertEquals(listOf("desktop", "agent", "terminal", "games"), swapped.map { it.key })
        assertEquals(pins, swapped.reordered(2, 1))
    }

    @Test fun `custom photo wallpaper persists through theme switches and rejects raw paths or URIs`() {
        val photo = HomeAppearance(wallpaper = HomeAppearance.CUSTOM_PHOTO, mode = HomeMode.NIGHT)
        assertTrue(photo.isCustomPhoto)
        assertEquals(photo, HomeAppearance.read(photo.values()))

        val rethemed = photo.themed(HomeAppearance.themes.last().forDay(true))
        assertTrue(rethemed.isCustomPhoto)
        assertEquals(HomeAppearance.CUSTOM_PHOTO, rethemed.wallpaper)
        assertEquals(HomeAppearance.themes.last().id, rethemed.theme.id)
        assertEquals(rethemed, HomeAppearance.read(rethemed.values()))

        val systemOverPhoto = rethemed.copy(systemWallpaper = true)
        assertFalse(systemOverPhoto.isCustomPhoto)
        assertEquals(HomeAppearance.CUSTOM_PHOTO, systemOverPhoto.wallpaper)
        assertEquals(systemOverPhoto, HomeAppearance.read(systemOverPhoto.values()))

        for (bad in listOf("file:///etc/passwd", "content://media/external/images/1", "@custom-photo/../x", "/sdcard/pic.jpg")) {
            val parsed = HomeAppearance.read(mapOf("homePaper" to bad))
            assertEquals(HomeAppearance().wallpaper, parsed.wallpaper, "Should reject $bad")
            assertFalse(parsed.isCustomPhoto)
        }
    }

    @Test fun `all 24 Omarchy 4_6 themes are exposed with lookup normalization and desktop sync preference`() {
        val expectedIds = setOf(
            "anduril-bluechip", "catppuccin", "catppuccin-latte", "ethereal",
            "everforest", "flexoki-light", "gruvbox", "hackerman",
            "jade-horse", "kanagawa", "last-horizon", "lumon",
            "lupine", "matte-black", "miasma", "nord",
            "retro-82", "ristretto", "rose-pine", "solitude",
            "starship", "tokyo-night", "vantablack", "white",
        )
        assertEquals(24, HomeAppearance.themes.size)
        assertEquals(expectedIds, HomeAppearance.themes.map { it.id }.toSet())
        assertEquals("tokyo-night", HomeAppearance.themeById("Tokyo Night")?.id)
        assertEquals("rose-pine", HomeAppearance.themeById("Rose Pine")?.id)
        assertEquals("anduril-bluechip", HomeAppearance.themeById("anduril-bluechip")?.id)
        assertNull(HomeAppearance.themeById("../tokyo-night"))

        val defaults = HomeAppearance.read(emptyMap<String, Any>())
        assertTrue(defaults.syncDesktopTheme)
        val disabled = defaults.copy(syncDesktopTheme = false)
        assertFalse(HomeAppearance.read(disabled.values()).syncDesktopTheme)
    }
}
