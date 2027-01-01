package com.phoshdroid.app

/** Original Omarchy night colors and matching light variants share the same theme ID. */
internal data class HomeTheme(
    val id: String, val name: String, val paper: String, val paperName: String,
    val background: Int, val panel: Int, val foreground: Int, val accent: Int,
    val green: Int, val purple: Int, val orange: Int, val yellow: Int,
) {
    val wallpaper get() = if (id == "tokyo-night") paper else "home-themes/$paper"
    val isLight get() = homeLuminance(background) > 0.45
    // Keep alpha accents for hairlines, glass layers and interaction feedback; text stays opaque.
    val rule get() = (accent and 0xffffff) or 0x66000000
    val divider get() = (foreground and 0xffffff) or (if (isLight) 0x26000000 else 0x22000000)
    val selection get() = (accent and 0xffffff) or 0x55000000
    val swatches get() = listOf(accent, green, purple, orange)

    fun forDay(day: Boolean): HomeTheme {
        val variants = HomeAppearance.variants.getValue(id)
        return if (day) variants.day else variants.night
    }
}

internal class HomeVariants(val night: HomeTheme, val day: HomeTheme)

private fun HomeTheme.withDay(
    background: Int, panel: Int, foreground: Int, accent: Int,
    green: Int, purple: Int, orange: Int, yellow: Int,
) = HomeVariants(this, copy(
    background = background, panel = panel, foreground = foreground, accent = accent,
    green = green, purple = purple, orange = orange, yellow = yellow,
))

internal enum class HomeMode(val label: String) {
    SYSTEM("System"), DAY("Day"), NIGHT("Night")
}

internal enum class DrawerDensity(val label: String, val spacing: Int, val offset: Int) {
    LARGE("Large", 108, 8), AUTO("Auto", 86, 0), SMALL("Small", 72, -6);

    // The drawer fills the available space again on rotation or an unfold.
    fun columns(width: Int): Int {
        val usable = width - if (width >= 600) 72 else 32
        val minimum = when (this) {
            LARGE -> 3
            AUTO -> if (width < 360) 3 else 4
            SMALL -> if (width < 360) 4 else 5
        }
        return (usable / spacing).coerceIn(minimum, 12).coerceAtMost((usable / 56).coerceAtLeast(1))
    }
}

internal enum class HomeClock(val label: String) {
    SYSTEM("Auto"), H12("12 h"), H24("24 h"), HIDDEN("Off")
}

internal data class HomeAppearance(
    val theme: HomeTheme = themes.first(),
    val wallpaper: String = theme.wallpaper,
    val density: DrawerDensity = DrawerDensity.AUTO,
    val clock: HomeClock = HomeClock.SYSTEM,
    val labels: Boolean = true,
    val swipeSearch: Boolean = false,
    val prewarm: Boolean = true,
    val mode: HomeMode = HomeMode.SYSTEM,
    val systemWallpaper: Boolean = false,
    val syncDesktopTheme: Boolean = true,
) {
    /** Each layout owns its clock cell. Appearance supplies the shared time format. */
    fun forLayout(layout: HomeLayout?) = when {
        layout == null -> this
        layout[HomeLayout.CLOCK] == null -> copy(clock = HomeClock.HIDDEN)
        clock == HomeClock.HIDDEN -> copy(clock = HomeClock.SYSTEM)
        else -> this
    }

    fun isDay(systemNight: Boolean) = when (mode) {
        HomeMode.SYSTEM -> !systemNight
        HomeMode.DAY -> true
        HomeMode.NIGHT -> false
    }

    fun palette(systemNight: Boolean) = theme.forDay(isDay(systemNight))

    val isCustomPhoto get() = !systemWallpaper && wallpaper == CUSTOM_PHOTO

    // Remember the local paper while Android supplies the wallpaper or a custom photo is active.
    fun themed(palette: HomeTheme) = copy(
        theme = palette.forDay(false),
        wallpaper = if (systemWallpaper || wallpaper == CUSTOM_PHOTO) wallpaper else palette.wallpaper,
    )

    companion object {
        const val CUSTOM_PHOTO = "@custom-photo"
        val variants = listOf(
            HomeTheme("tokyo-night", "Tokyo Night", "0-winding-road.webp", "Winding Road",
                0xff1a1b26.toInt(), 0xff24283b.toInt(), 0xffc0caf5.toInt(), 0xff7aa2f7.toInt(),
                0xff9ece6a.toInt(), 0xffad8ee6.toInt(), 0xffeb927b.toInt(), 0xffe0af68.toInt()).withDay(
                0xfff6f7ff.toInt(), 0xffe6ebfc.toInt(), 0xff202747.toInt(), 0xff2851b8.toInt(),
                0xff276046.toInt(), 0xff7042a4.toInt(), 0xffa63b2a.toInt(), 0xff855500.toInt()),
            HomeTheme("catppuccin", "Catppuccin", "2-waves.webp", "Waves",
                0xff1e1e2e.toInt(), 0xff313244.toInt(), 0xffcdd6f4.toInt(), 0xff89b4fa.toInt(),
                0xffa6e3a1.toInt(), 0xfff5c2e7.toInt(), 0xfff6b6ab.toInt(), 0xfff9e2af.toInt()).withDay(
                0xfffaf9ff.toInt(), 0xffeceaf7.toInt(), 0xff36354b.toInt(), 0xff2056b7.toInt(),
                0xff246546.toInt(), 0xff86388e.toInt(), 0xffa43751.toInt(), 0xff895111.toInt()),
            HomeTheme("everforest", "Everforest", "1-tree-tops.webp", "Tree Tops",
                0xff2d353b.toInt(), 0xff343f44.toInt(), 0xffd3c6aa.toInt(), 0xff7fbbb3.toInt(),
                0xffa7c080.toInt(), 0xffd699b6.toInt(), 0xffe09d7f.toInt(), 0xffdbbc7f.toInt()).withDay(
                0xfffcf9ed.toInt(), 0xffeaeedf.toInt(), 0xff303e37.toInt(), 0xff17605b.toInt(),
                0xff496125.toInt(), 0xff864979.toInt(), 0xff95462b.toInt(), 0xff76550e.toInt()),
            HomeTheme("retro-82", "Retro 82", "2-dusk-guardian.webp", "Dusk Guardian",
                0xff05182e.toInt(), 0xff0a2540.toInt(), 0xfff6dcac.toInt(), 0xfffaa968.toInt(),
                0xff8cbfb8.toInt(), 0xfff85525.toInt(), 0xffe97b3c.toInt(), 0xffe97b3c.toInt()).withDay(
                0xfffff5e7.toInt(), 0xffffe6cc.toInt(), 0xff1b3352.toInt(), 0xff9b420c.toInt(),
                0xff155f61.toInt(), 0xffb02547.toInt(), 0xffa03914.toInt(), 0xff834809.toInt()),
            HomeTheme("nord", "Nord", "0-city-view.webp", "City View",
                0xff2e3440.toInt(), 0xff3b4252.toInt(), 0xffd8dee9.toInt(), 0xff81a1c1.toInt(),
                0xffa3be8c.toInt(), 0xffb48ead.toInt(), 0xffd5967a.toInt(), 0xffebcb8b.toInt()).withDay(
                0xfff7fafe.toInt(), 0xffe6edf5.toInt(), 0xff273043.toInt(), 0xff345881.toInt(),
                0xff405e38.toInt(), 0xff79426d.toInt(), 0xff954729.toInt(), 0xff7b560f.toInt()),
            HomeTheme("gruvbox", "Gruvbox", "5-leaves.jpg", "Leaves",
                0xff282828.toInt(), 0xff3c3836.toInt(), 0xffd4be98.toInt(), 0xff7daea3.toInt(),
                0xffa9b665.toInt(), 0xffd3869b.toInt(), 0xffe1875c.toInt(), 0xffd8a657.toInt()).withDay(
                0xfffff4d8.toInt(), 0xfff3e8c8.toInt(), 0xff3c3836.toInt(), 0xff175e59.toInt(),
                0xff4b5b0a.toInt(), 0xff8f3566.toInt(), 0xff9b3a04.toInt(), 0xff7b5001.toInt()),
            HomeTheme("ethereal", "Ethereal", "1-cosmic.webp", "Cosmic",
                0xff060b1e.toInt(), 0xff131a3a.toInt(), 0xffffcead.toInt(), 0xff7d82d9.toInt(),
                0xff92a593.toInt(), 0xffc89dc1.toInt(), 0xffeb8b54.toInt(), 0xffe9bb4f.toInt()).withDay(
                0xfffcf7ff.toInt(), 0xffeee8fa.toInt(), 0xff26214a.toInt(), 0xff51429d.toInt(),
                0xff336052.toInt(), 0xff804587.toInt(), 0xffa33d20.toInt(), 0xff895117.toInt()),
            HomeTheme("matte-black", "Matte Black", "1-dark-waters.webp", "Dark Waters",
                0xff121212.toInt(), 0xff1e1e1e.toInt(), 0xffbebebe.toInt(), 0xffe68e0d.toInt(),
                0xffffc107.toInt(), 0xffd35f5f.toInt(), 0xffbebebe.toInt(), 0xffffc107.toInt()).withDay(
                0xfffafafa.toInt(), 0xffebebeb.toInt(), 0xff181818.toInt(), 0xff904a00.toInt(),
                0xff705700.toInt(), 0xff9c3434.toInt(), 0xff4c4c4c.toInt(), 0xff775400.toInt()),
            HomeTheme("anduril-bluechip", "Anduril Bluechip", "3-mojave.jpg", "Mojave",
                0xff0a0b0c.toInt(), 0xff1a1c1e.toInt(), 0xffefeeea.toInt(), 0xff3d7bff.toInt(),
                0xff8fa67a.toInt(), 0xff8f8fc4.toInt(), 0xffd08a55.toInt(), 0xffba9f80.toInt()).withDay(
                0xfff8f9f9.toInt(), 0xffeaecee.toInt(), 0xff0a0b0c.toInt(), 0xff0353ff.toInt(),
                0xff5a6c49.toInt(), 0xff5e5eaa.toInt(), 0xff955729.toInt(), 0xff7c6244.toInt()),
            HomeTheme("catppuccin-latte", "Catppuccin Latte", "1-color-fade.webp", "Color Fade",
                0xff10151e.toInt(), 0xff1b2232.toInt(), 0xffeff1f5.toInt(), 0xff417ef7.toInt(),
                0xff40a02b.toInt(), 0xffea76cb.toInt(), 0xffdb5a39.toInt(), 0xffdf8e1d.toInt()).withDay(
                0xffeff1f5.toInt(), 0xffdce0e8.toInt(), 0xff4c4f69.toInt(), 0xff0a52e0.toInt(),
                0xff2b6c1d.toInt(), 0xffae1b87.toInt(), 0xffa83a1f.toInt(), 0xff855511.toInt()),
            HomeTheme("flexoki-light", "Flexoki Light", "1-orb.webp", "Orb",
                0xff10161e.toInt(), 0xff1b2532.toInt(), 0xfffffcf0.toInt(), 0xff3c85d9.toInt(),
                0xff879a39.toInt(), 0xffce5d97.toInt(), 0xffd0772b.toInt(), 0xffd0a215.toInt()).withDay(
                0xfffffcf0.toInt(), 0xffe6e4d9.toInt(), 0xff100f0f.toInt(), 0xff205ea6.toInt(),
                0xff5b6726.toInt(), 0xffaa3370.toInt(), 0xff90521e.toInt(), 0xff795e0c.toInt()),
            HomeTheme("hackerman", "Hackerman", "2-geometric.webp", "Geometric",
                0xff0b0c16.toInt(), 0xff151828.toInt(), 0xffddf7ff.toInt(), 0xff82fb9c.toInt(),
                0xff4fe88f.toInt(), 0xff86a7df.toInt(), 0xff50f7a3.toInt(), 0xff50f7d4.toInt()).withDay(
                0xfff6f7fb.toInt(), 0xffe6e7f2.toInt(), 0xff0b0c16.toInt(), 0xff04741c.toInt(),
                0xff0f7339.toInt(), 0xff3062b7.toInt(), 0xff05733c.toInt(), 0xff05715b.toInt()),
            HomeTheme("jade-horse", "Jade Horse", "03-carved-jade-horse.webp", "Jade Horse",
                0xff142620.toInt(), 0xff203b31.toInt(), 0xfff0faf4.toInt(), 0xff8bcbb1.toInt(),
                0xff8bcbb1.toInt(), 0xffb7a1c8.toInt(), 0xffd2ab8d.toInt(), 0xffc5cc91.toInt()).withDay(
                0xfff7fbf9.toInt(), 0xffe6f2ee.toInt(), 0xff142620.toInt(), 0xff34745a.toInt(),
                0xff34745a.toInt(), 0xff7e5a99.toInt(), 0xff8e5e38.toInt(), 0xff676d33.toInt()),
            HomeTheme("kanagawa", "Kanagawa", "1-kanagawa.jpg", "Kanagawa",
                0xff1f1f28.toInt(), 0xff223249.toInt(), 0xffdcd7ba.toInt(), 0xffdcd7ba.toInt(),
                0xff76946a.toInt(), 0xff957fb8.toInt(), 0xffc17158.toInt(), 0xffc0a36e.toInt()).withDay(
                0xfff8f8f9.toInt(), 0xffe9e9ee.toInt(), 0xff1f1f28.toInt(), 0xff6d6638.toInt(),
                0xff566b4d.toInt(), 0xff73579e.toInt(), 0xff9b5039.toInt(), 0xff7a6135.toInt()),
            HomeTheme("last-horizon", "Last Horizon", "1-eyes-wide.webp", "Eyes Wide",
                0xff0c0b0c.toInt(), 0xff1c1a1c.toInt(), 0xffe2dddc.toInt(), 0xffb59790.toInt(),
                0xff87a9b0.toInt(), 0xffc4d8e2.toInt(), 0xffc38b7b.toInt(), 0xff6b5e73.toInt()).withDay(
                0xfff9f8f9.toInt(), 0xffedebed.toInt(), 0xff0c0b0c.toInt(), 0xff815e56.toInt(),
                0xff4b6c72.toInt(), 0xff406c82.toInt(), 0xff945543.toInt(), 0xff6b5e73.toInt()),
            HomeTheme("lumon", "Lumon", "02-opinions-equally.webp", "Lumon",
                0xff16242d.toInt(), 0xff1b2d40.toInt(), 0xfff2fcff.toInt(), 0xff8bc9eb.toInt(),
                0xff5e95bc.toInt(), 0xff8bc9eb.toInt(), 0xff8bc9eb.toInt(), 0xff6fa4c9.toInt()).withDay(
                0xfff6f9fb.toInt(), 0xffe5edf2.toInt(), 0xff16242d.toInt(), 0xff1a6d99.toInt(),
                0xff3b6b8e.toInt(), 0xff1a6d99.toInt(), 0xff1a6d99.toInt(), 0xff366b91.toInt()),
            HomeTheme("lupine", "Lupine", "04-elegant-blue-wave.webp", "Blue Wave",
                0xff10141e.toInt(), 0xff1b2132.toInt(), 0xfffafafa.toInt(), 0xff527cee.toInt(),
                0xff8573df.toInt(), 0xff9e68de.toInt(), 0xff0580fd.toInt(), 0xff0580fd.toInt()).withDay(
                0xfffafafa.toInt(), 0xfff5f5f5.toInt(), 0xff212121.toInt(), 0xff2d60eb.toInt(),
                0xff4a2fd0.toInt(), 0xff8949d7.toInt(), 0xff026ad3.toInt(), 0xff026ad3.toInt()),
            HomeTheme("miasma", "Miasma", "02-crowned.webp", "Crowned",
                0xff222222.toInt(), 0xff2c2c2c.toInt(), 0xffc2c2b0.toInt(), 0xff859153.toInt(),
                0xff5f875f.toInt(), 0xffbb7744.toInt(), 0xffa5734d.toInt(), 0xffb36d43.toInt()).withDay(
                0xfff9f9f9.toInt(), 0xffececec.toInt(), 0xff222222.toInt(), 0xff636b3e.toInt(),
                0xff4e6e4e.toInt(), 0xff8e5b34.toInt(), 0xff875e3f.toInt(), 0xff915936.toInt()),
            HomeTheme("ristretto", "Ristretto", "3-industrial-moon.webp", "Industrial Moon",
                0xff2c2525.toInt(), 0xff3d2f2a.toInt(), 0xffe6d9db.toInt(), 0xfff38d70.toInt(),
                0xffadda78.toInt(), 0xffa8a9eb.toInt(), 0xfffb9a77.toInt(), 0xfff9cc6c.toInt()).withDay(
                0xfff9f8f8.toInt(), 0xffeeeaea.toInt(), 0xff2c2525.toInt(), 0xffbb3610.toInt(),
                0xff4b701f.toInt(), 0xff5355d8.toInt(), 0xffbb3606.toInt(), 0xff885e06.toInt()),
            HomeTheme("rose-pine", "Rose Pine", "1-funky-shapes.webp", "Funky Shapes",
                0xff101c1e.toInt(), 0xff1b2e32.toInt(), 0xfffaf4ed.toInt(), 0xff56949f.toInt(),
                0xff3790b3.toInt(), 0xff937eab.toInt(), 0xffcf8057.toInt(), 0xffea9d34.toInt()).withDay(
                0xfffaf4ed.toInt(), 0xfff2e9e1.toInt(), 0xff575279.toInt(), 0xff3f6c75.toInt(),
                0xff286983.toInt(), 0xff735b8e.toInt(), 0xff9b522c.toInt(), 0xff90590f.toInt()),
            HomeTheme("solitude", "Solitude", "4-ether.webp", "Ether",
                0xff101315.toInt(), 0xff1d2326.toInt(), 0xffa5aeb4.toInt(), 0xff798186.toInt(),
                0xff9fa5a9.toInt(), 0xffaeaeae.toInt(), 0xff6e777b.toInt(), 0xffd9dbdc.toInt()).withDay(
                0xfff8f9f9.toInt(), 0xffe9ecee.toInt(), 0xff101315.toInt(), 0xff61676c.toInt(),
                0xff61676c.toInt(), 0xff666666.toInt(), 0xff565d60.toInt(), 0xff62676a.toInt()),
            HomeTheme("starship", "Starship", "2-flight14-dawn.webp", "Flight 14 Dawn",
                0xff1c1c1e.toInt(), 0xff2c2c2e.toInt(), 0xffffffff.toInt(), 0xffff9f0a.toInt(),
                0xffff9f0a.toInt(), 0xffff8fa3.toInt(), 0xffff6a3d.toInt(), 0xffffc27a.toInt()).withDay(
                0xfff8f8f9.toInt(), 0xffebebed.toInt(), 0xff1c1c1e.toInt(), 0xff935900.toInt(),
                0xff935900.toInt(), 0xffce0025.toInt(), 0xffc22d00.toInt(), 0xff9b5400.toInt()),
            HomeTheme("vantablack", "Vantablack", "0-dot-hands.webp", "Dot Hands",
                0xff000000.toInt(), 0xff1a1a1a.toInt(), 0xffffffff.toInt(), 0xff8d8d8d.toInt(),
                0xffb6b6b6.toInt(), 0xff9b9b9b.toInt(), 0xffb9b9b9.toInt(), 0xffcecece.toInt()).withDay(
                0xfff9f9f9.toInt(), 0xffececec.toInt(), 0xff000000.toInt(), 0xff666666.toInt(),
                0xff666666.toInt(), 0xff666666.toInt(), 0xff666666.toInt(), 0xff666666.toInt()),
            HomeTheme("white", "White", "1-white.webp", "White",
                0xff141414.toInt(), 0xff222222.toInt(), 0xffffffff.toInt(), 0xff838383.toInt(),
                0xff838383.toInt(), 0xff838383.toInt(), 0xff838383.toInt(), 0xff838383.toInt()).withDay(
                0xffffffff.toInt(), 0xffebebeb.toInt(), 0xff000000.toInt(), 0xff666666.toInt(),
                0xff3a3a3a.toInt(), 0xff2e2e2e.toInt(), 0xff2a2a2a.toInt(), 0xff4a4a4a.toInt()),
        ).associateBy { it.night.id }
        val themes = variants.values.map { it.night }
        fun themeById(raw: String?): HomeTheme? {
            val slug = com.phoshdroid.app.launch.ThemeSyncFile.normalizeSlug(raw) ?: return null
            return variants[slug]?.night
        }
        private val originals = listOf(
            themes.first().wallpaper to "Winding Road",
            "3-sunset-lake.webp" to "Sunset Lake",
            "4-omakub.webp" to "Omakub",
        )
        val papers = originals + themes.drop(1).map { it.wallpaper to it.paperName } + ("" to "Solid")

        fun read(values: Map<String, *>): HomeAppearance {
            val savedTheme = themes.firstOrNull { it.id == values["theme"] }
            val theme = savedTheme ?: themes.first()
            // Old releases used an integer index into the three Tokyo Night wallpapers.
            val paper = when (val value = values["homePaper"] ?: values["wallpaper"]) {
                is Int -> originals.getOrNull(value)?.first
                is String -> value.takeIf { name -> name == CUSTOM_PHOTO || papers.any { it.first == name } }
                else -> null
            }
            // Preview 3 and older always rendered saved themes and wallpapers in night mode.
            val legacy = "homeMode" !in values && (savedTheme != null || paper != null)
            val mode = HomeMode.entries.firstOrNull { it.name == values["homeMode"] }
                ?: if (legacy) HomeMode.NIGHT else HomeMode.SYSTEM
            return HomeAppearance(
                theme, paper ?: theme.wallpaper,
                DrawerDensity.entries.firstOrNull { it.name == values["density"] } ?: DrawerDensity.AUTO,
                HomeClock.entries.firstOrNull { it.name == values["clock"] } ?: HomeClock.SYSTEM,
                values["labels"] as? Boolean ?: true,
                values["swipeSearch"] as? Boolean ?: false,
                values["prewarm"] as? Boolean ?: true,
                mode, values["systemWallpaper"] as? Boolean ?: false,
                values["syncDesktopTheme"] as? Boolean ?: true,
            )
        }
    }

    fun values() = mapOf(
        "theme" to theme.id, "homePaper" to wallpaper, "density" to density.name,
        "clock" to clock.name, "labels" to labels, "swipeSearch" to swipeSearch, "prewarm" to prewarm,
        "homeMode" to mode.name, "systemWallpaper" to systemWallpaper, "syncDesktopTheme" to syncDesktopTheme,
    )
}

internal fun List<HomeItem>.reordered(from: Int, to: Int): List<HomeItem> =
    toMutableList().apply { add(to, removeAt(from)) }
