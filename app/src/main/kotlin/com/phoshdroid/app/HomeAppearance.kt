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
        ).associateBy { it.night.id }
        val themes = variants.values.map { it.night }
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
            )
        }
    }

    fun values() = mapOf(
        "theme" to theme.id, "homePaper" to wallpaper, "density" to density.name,
        "clock" to clock.name, "labels" to labels, "swipeSearch" to swipeSearch, "prewarm" to prewarm,
        "homeMode" to mode.name, "systemWallpaper" to systemWallpaper,
    )
}

internal fun List<HomeItem>.reordered(from: Int, to: Int): List<HomeItem> =
    toMutableList().apply { add(to, removeAt(from)) }
