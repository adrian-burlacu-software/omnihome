package com.phoshdroid.app.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class TensorFoldBrandingTest {
    private val repoRoot: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/AndroidManifest.xml").isFile }

    private fun parseXml(relativePath: String) =
        DocumentBuilderFactory
            .newInstance()
            .apply { isNamespaceAware = true }
            .newDocumentBuilder()
            .parse(File(repoRoot, relativePath))

    private fun parseColorXml(relativePath: String): Map<String, Int> {
        val doc = parseXml(relativePath)
        val nodes = doc.getElementsByTagName("color")
        return buildMap {
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                val name = el.getAttribute("name")
                val hex = el.textContent.trim().removePrefix("#")
                require(hex.length == 6) { "Expected 6-digit hex for $name, got #$hex" }
                put(name, (0xFF000000L or hex.toLong(16)).toInt())
            }
        }
    }

    private fun parseStringsXml(relativePath: String): Map<String, String> {
        val doc = parseXml(relativePath)
        val nodes = doc.getElementsByTagName("string")
        return buildMap {
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                put(el.getAttribute("name"), el.textContent)
            }
        }
    }

    private fun expectedColorMap(colors: TensorFoldColors): Map<String, Int> =
        mapOf(
            "tf_background" to colors.background,
            "tf_surface" to colors.surface,
            "tf_surface_variant" to colors.surfaceVariant,
            "tf_primary" to colors.primary,
            "tf_on_primary" to colors.onPrimary,
            "tf_primary_container" to colors.primaryContainer,
            "tf_on_primary_container" to colors.onPrimaryContainer,
            "tf_accent" to colors.accent,
            "tf_accent_ink" to colors.accentText,
            "tf_on_surface" to colors.onSurface,
            "tf_on_surface_variant" to colors.onSurfaceVariant,
            "tf_outline" to colors.outline,
            "tf_error_surface" to colors.errorSurface,
            "tf_on_error_surface" to colors.onErrorSurface,
        )

    private fun hex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

    /** Everything except the system prompt's own source span: the prompt may name an endpoint for the
     *  agent to curl, the served page must load nothing remote. */
    private fun withoutSystemPrompt(source: String): String {
        val start = source.indexOf("AGENT_SYSTEM_PROMPT = (")
        if (start < 0) return source
        val end = source.indexOf("\n)\n", start).let { if (it < 0) source.length else it }
        return source.substring(0, start) + source.substring(end)
    }

    @Test
    fun `WCAG contrast calculator matches known reference ratios`() {
        assertEquals(21.0, WcagContrast.ratio(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.01)
        assertEquals(1.0, WcagContrast.ratio(0xFFF2EFE9.toInt(), 0xFFF2EFE9.toInt()), 0.001)
        // Paper and ink: the pair the whole panel is built on
        assertEquals(16.54, WcagContrast.ratio(TensorFoldPalette.LIGHT.onSurface, TensorFoldPalette.LIGHT.background), 0.05)
        // The accent as text needs its darker cut on paper; the raw vermilion does not clear AA
        assertEquals(5.17, WcagContrast.ratio(TensorFoldPalette.LIGHT.accentText, TensorFoldPalette.LIGHT.background), 0.05)
        assertEquals(3.72, WcagContrast.ratio(TensorFoldPalette.LIGHT.accent, TensorFoldPalette.LIGHT.background), 0.05)
        // Charcoal and bone
        assertEquals(15.89, WcagContrast.ratio(TensorFoldPalette.DARK.onSurface, TensorFoldPalette.DARK.background), 0.05)
    }

    @Test
    fun `every dark-theme UI pair meets the WCAG contrast gate`() {
        val failures = mutableListOf<String>()
        for (pair in TensorFoldPalette.uiContrastPairs(TensorFoldPalette.DARK)) {
            val ratio = WcagContrast.ratio(pair.foreground, pair.background)
            if (ratio < pair.minimumRatio) {
                failures.add(
                    "${pair.name}: ${hex(pair.foreground)} on ${hex(pair.background)} = " +
                        String.format(Locale.US, "%.2f:1 (need >= %.1f:1)", ratio, pair.minimumRatio),
                )
            }
        }
        assertTrue(failures.isEmpty(), "Dark-theme contrast failures:\n${failures.joinToString("\n")}")
    }

    @Test
    fun `every light-theme UI pair meets the WCAG contrast gate`() {
        val failures = mutableListOf<String>()
        for (pair in TensorFoldPalette.uiContrastPairs(TensorFoldPalette.LIGHT)) {
            val ratio = WcagContrast.ratio(pair.foreground, pair.background)
            if (ratio < pair.minimumRatio) {
                failures.add(
                    "${pair.name}: ${hex(pair.foreground)} on ${hex(pair.background)} = " +
                        String.format(Locale.US, "%.2f:1 (need >= %.1f:1)", ratio, pair.minimumRatio),
                )
            }
        }
        assertTrue(failures.isEmpty(), "Light-theme contrast failures:\n${failures.joinToString("\n")}")
    }

    @Test
    fun `light and dark XML colour resources match TensorFoldPalette tokens`() {
        assertEquals(
            expectedColorMap(TensorFoldPalette.LIGHT),
            parseColorXml("app/src/main/res/values/colors_tensorfold.xml"),
        )
        assertEquals(
            expectedColorMap(TensorFoldPalette.DARK),
            parseColorXml("app/src/main/res/values-night/colors_tensorfold.xml"),
        )
    }

    @Test
    fun `chat page stays dependency-free and declares a colour scheme`() {
        val serverPy = File(repoRoot, "rootfs/overlay/etc/phoshdroid/ai/qwen-demo-server.py").readText()

        assertTrue(serverPy.contains("""<meta name="color-scheme" content="light dark">"""))
        assertTrue(serverPy.contains("color-scheme: light dark;"))
        assertTrue(serverPy.contains("@media (prefers-color-scheme: dark)"))
        assertFalse(
            withoutSystemPrompt(serverPy).contains("https://"),
            "Chat page must stay dependency-free with no remote URLs",
        )
        assertFalse(serverPy.contains("@import"), "Chat page must not fetch external CSS or fonts")
    }

    @Test
    fun `native palette is the chat page's gallery token set`() {
        val styles = File(repoRoot, "rootfs/overlay/etc/phoshdroid/ai/web/src/styles.css").readText()

        // Paper, ink and the one signal — light, then night.
        for (token in listOf("--paper: #f2efe9", "--ink: #12100e", "--accent: #e23d1b")) {
            assertTrue(styles.contains(token), "Expected the web skin to carry `$token`")
        }
        for (token in listOf("--paper: #0c0c0d", "--ink: #ede7dc", "--accent: #ff5a36")) {
            assertTrue(styles.contains(token), "Expected the web skin's night tokens to carry `$token`")
        }
        // The native tokens agree exactly, so the panel and the page it hosts never drift apart.
        assertEquals(0xFFF2EFE9.toInt(), TensorFoldPalette.LIGHT.background)
        assertEquals(0xFF12100E.toInt(), TensorFoldPalette.LIGHT.onSurface)
        assertEquals(0xFFE23D1B.toInt(), TensorFoldPalette.LIGHT.accent)
        assertEquals(0xFF0C0C0D.toInt(), TensorFoldPalette.DARK.background)
        assertEquals(0xFFEDE7DC.toInt(), TensorFoldPalette.DARK.onSurface)
        assertEquals(0xFFFF5A36.toInt(), TensorFoldPalette.DARK.accent)
    }

    @Test
    fun `one resolved appearance value drives both the palette and AppCompat night mode`() {
        val src = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        val appearance = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/ai/Appearance.kt").readText()

        // The regression this guards: the panel and the resources resolving different nights left a
        // night-dark masthead over a paper page. The cure is not to ignore the system bit (the panel
        // now follows it by default) but to resolve it exactly once and feed both consumers from
        // that single value.
        assertEquals(
            1,
            Regex("UI_MODE_NIGHT_MASK").findAll(src).count(),
            "the system night bit may be read in exactly one place (systemNight())",
        )
        assertTrue(
            src.contains("resolveNight(AppearancePreferences.read(this), systemNight())"),
            "the resolved appearance must come from the stored choice plus systemNight()",
        )
        assertTrue(
            src.contains("delegate.localNightMode = appCompatNightMode(paletteIsNight)"),
            "resources must follow the same resolved value as the palette",
        )
        assertTrue(
            src.contains("palette = TensorFoldPalette.forNightMode(paletteIsNight)"),
            "the palette must be built from the same resolved value",
        )
        // Every palette is built from the resolved value or a helper parameter that carries it:
        // never from an inline system read at the call site.
        val paletteArgs =
            Regex("""forNightMode\(([^)]*)\)""").findAll(src).map { it.groupValues[1].trim() }.toList()
        assertTrue(paletteArgs.isNotEmpty(), "the panel must build a palette")
        for (arg in paletteArgs) {
            assertTrue(
                arg in setOf("paletteIsNight", "isNight"),
                "palette built from an unexpected argument: `$arg`",
            )
        }
        val applyThemeArgs =
            Regex("""applyTheme\(([^)]+)\)""").findAll(src).map { it.groupValues[1].trim() }.toList()
        assertTrue(applyThemeArgs.isNotEmpty(), "the panel must apply its theme")
        for (arg in applyThemeArgs) {
            assertTrue(
                arg == "paletteIsNight" || arg == "isNight" || arg.endsWith(": Boolean"),
                "theme applied from an unexpected argument: `$arg`",
            )
        }
        assertFalse(
            src.contains("onConfigurationChanged"),
            "a configuration change must not repaint the panel mid-session",
        )

        // The resolver itself is pure so both directions are unit-tested without Android.
        assertTrue(appearance.contains("fun resolveNight("))
        assertTrue(appearance.contains("enum class Appearance"))
    }

    @Test
    fun `paper is the resolved default and night is only reachable through the preference`() {
        assertFalse(TensorFoldPalette.DEFAULT_IS_NIGHT)
        assertEquals(TensorFoldPalette.LIGHT, TensorFoldPalette.default())
        assertEquals(TensorFoldPalette.DARK, TensorFoldPalette.forNightMode(true))
        assertTrue(
            TensorFoldPalette.LIGHT.background != TensorFoldPalette.DARK.background,
            "The two palettes must stay distinguishable so a split is visible in a screenshot",
        )
    }

    @Test
    fun `the panel renders no gradient and no card drawable`() {
        val panel = parseXml("app/src/main/res/layout/activity_tensorfold.xml")
        assertTrue(panel.getElementsByTagName("gradient").length == 0, "Panel layout must carry no <gradient>")
        val row = parseXml("app/src/main/res/layout/item_tensorfold_model.xml")
        assertTrue(row.getElementsByTagName("gradient").length == 0, "Model row must carry no <gradient>")

        for (removed in listOf("bg_tensorfold_gradient", "bg_model_card", "bg_model_card_selected", "bg_status_badge")) {
            assertFalse(
                File(repoRoot, "app/src/main/res/drawable/$removed.xml").exists(),
                "$removed must be gone from res/drawable",
            )
        }

        val src = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        assertFalse(src.contains("GradientDrawable.Orientation"), "No gradient survives in the panel")
        assertFalse(src.contains("brandGradient"))
    }

    @Test
    fun `flavour string resources give the Omdroid Agent label in Omdroid and standalone flavours`() {
        val mainStrings = parseStringsXml("app/src/main/res/values/strings.xml")
        val tfStrings = parseStringsXml("app/src/tensorfold/res/values/strings.xml")

        assertEquals("Omdroid", mainStrings["app_name"])
        assertEquals("Omdroid Agent", mainStrings["tensorfold_launcher_label"])
        assertEquals("Omdroid Agent", tfStrings["app_name"])
        assertEquals("Omdroid Agent", tfStrings["tensorfold_launcher_label"])

        val desktopTheme = File(repoRoot, "app/src/main/res/values/themes.xml").readText()
        assertTrue(desktopTheme.contains("""name="Theme.Phoshdroid""""))
        assertFalse(desktopTheme.contains("tf_primary"), "Omdroid desktop theme must stay untouched")
    }

    @Test
    fun `standalone tensorfold adaptive icon is unified Agent suite mark, and no gradient survives`() {
        val androidNs = "http://schemas.android.com/apk/res/android"

        // The flavour source set wins over main for these names, so this is what the standalone APK
        // on the phone loads. Every declaration must name the unified Agent triple from main/res.
        val stagedAgent = File(repoRoot, "docs/brand/suite/agent/android/ic_launcher_tensorfold.xml").readText()
        for (mipmap in listOf("ic_launcher.xml", "ic_launcher_round.xml", "ic_launcher_tensorfold.xml")) {
            val path = "app/src/tensorfold/res/mipmap-anydpi-v26/$mipmap"
            val iconDoc = parseXml(path)
            val bg = iconDoc.getElementsByTagName("background").item(0) as Element
            val fg = iconDoc.getElementsByTagName("foreground").item(0) as Element
            val mono = iconDoc.getElementsByTagName("monochrome").item(0) as Element
            assertEquals("@drawable/ic_tensorfold_background", bg.getAttributeNS(androidNs, "drawable"))
            assertEquals("@drawable/ic_tensorfold_foreground", fg.getAttributeNS(androidNs, "drawable"))
            assertEquals("@drawable/ic_tensorfold_monochrome", mono.getAttributeNS(androidNs, "drawable"))
            // The flavour mipmaps are the generator's output verbatim, so they cannot drift from it.
            assertEquals(
                stagedAgent,
                File(repoRoot, path).readText(),
                "$mipmap must be staged by docs/brand/build_brand.py",
            )
        }

        // Unified Tokyo Night obsidian ground + Tokyo Violet rectilinear spark mark, zero gradients.
        val bg = parseXml("app/src/main/res/drawable/ic_tensorfold_background.xml")
        val solid = bg.getElementsByTagName("solid").item(0) as Element
        assertEquals("#1A1B26", solid.getAttributeNS(androidNs, "color").uppercase(Locale.US))
        assertEquals(0, bg.getElementsByTagName("gradient").length)
        val fg = parseXml("app/src/main/res/drawable/ic_tensorfold_foreground.xml")
        val paths = fg.getElementsByTagName("path")
        assertEquals(1, paths.length, "Unified Agent foreground must be one rectilinear mark path")
        assertEquals("#BB9AF7", (paths.item(0) as Element).getAttributeNS(androidNs, "fillColor").uppercase(Locale.US))
        val mono = parseXml("app/src/main/res/drawable/ic_tensorfold_monochrome.xml")
        assertEquals(1, mono.getElementsByTagName("path").length)
        assertEquals("#FFFFFF", (mono.getElementsByTagName("path").item(0) as Element).getAttributeNS(androidNs, "fillColor").uppercase(Locale.US))

        // The retired indigo-to-magenta brand must be gone, not merely unreferenced.
        for (retired in listOf("ic_tensorfold_brand_background.xml", "ic_tensorfold_brand_foreground.xml")) {
            assertFalse(
                File(repoRoot, "app/src/tensorfold/res/drawable/$retired").exists(),
                "$retired was retired; nothing may reintroduce it",
            )
        }
        val flavourColours =
            File(repoRoot, "app/src/tensorfold/res").walkTopDown()
                .filter { it.isFile && it.name.endsWith(".xml") }
                .flatMap { file ->
                    Regex("""#[0-9a-fA-F]{6}""").findAll(file.readText()).map { it.value.uppercase(Locale.US) }
                }.toSet()
        assertTrue(
            flavourColours.none { it == "#4C5BF5" || it == "#E85D9E" },
            "The old TensorFold gradient colours must not survive in the flavour resources: $flavourColours",
        )
    }

    @Test
    fun `unified 4-app Omdroid icon suite is staged verbatim from the generator with real monochrome layers`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val ground = "#1A1B26"

        // All 4 unified suite icons (Omdroid, Desktop, Games, Agent) match docs/brand/suite/* verbatim.
        val stagedPairs =
            listOf(
                "docs/brand/suite/omdroid/android/background.xml" to "app/src/main/res/drawable/ic_launcher_background.xml",
                "docs/brand/suite/omdroid/android/foreground.xml" to "app/src/main/res/drawable/ic_launcher_foreground.xml",
                "docs/brand/suite/omdroid/android/monochrome.xml" to "app/src/main/res/drawable/ic_launcher_monochrome.xml",
                "docs/brand/suite/omdroid/android/tile.xml" to "app/src/main/res/drawable/ic_launcher_tile.xml",
                "docs/brand/suite/desktop/android/background.xml" to "app/src/omdroid/res/drawable/desktop_icon_background.xml",
                "docs/brand/suite/desktop/android/foreground.xml" to "app/src/omdroid/res/drawable/desktop_icon_foreground.xml",
                "docs/brand/suite/desktop/android/monochrome.xml" to "app/src/omdroid/res/drawable/desktop_icon_monochrome.xml",
                "docs/brand/suite/desktop/android/tile.xml" to "app/src/omdroid/res/drawable/ic_launcher_tile.xml",
                "docs/brand/suite/agent/android/background.xml" to "app/src/main/res/drawable/ic_tensorfold_background.xml",
                "docs/brand/suite/agent/android/foreground.xml" to "app/src/main/res/drawable/ic_tensorfold_foreground.xml",
                "docs/brand/suite/agent/android/monochrome.xml" to "app/src/main/res/drawable/ic_tensorfold_monochrome.xml",
                "docs/brand/suite/games/android/background.xml" to "games/src/main/res/drawable/games_background.xml",
                "docs/brand/suite/games/android/foreground.xml" to "games/src/main/res/drawable/gamepad.xml",
                "docs/brand/suite/games/android/monochrome.xml" to "games/src/main/res/drawable/gamepad_monochrome.xml",
            )
        for ((srcRel, dstRel) in stagedPairs) {
            val source = File(repoRoot, srcRel)
            val staged = File(repoRoot, dstRel)
            assertTrue(source.isFile, "Expected generator output $srcRel")
            assertEquals(
                source.readText(),
                staged.readText(),
                "$dstRel must be staged by docs/brand/build_brand.py, not edited by hand",
            )
        }

        // Verify each suite foreground has one 108x108 rectilinear path in its assigned Tokyo Night accent.
        val suiteAccents =
            listOf(
                "app/src/main/res/drawable/ic_launcher_foreground.xml" to "#3DDC84",
                "app/src/omdroid/res/drawable/desktop_icon_foreground.xml" to "#7AA2F7",
                "games/src/main/res/drawable/gamepad.xml" to "#FF9E64",
                "app/src/main/res/drawable/ic_tensorfold_foreground.xml" to "#BB9AF7",
            )
        for ((path, accent) in suiteAccents) {
            val fg = parseXml(path)
            val fgPaths = fg.getElementsByTagName("path")
            assertEquals(1, fgPaths.length, "$path must be one single-colour mark path")
            assertEquals(accent, (fgPaths.item(0) as Element).getAttributeNS(androidNs, "fillColor").uppercase(Locale.US))
            val vector = fg.getElementsByTagName("vector").item(0) as Element
            assertEquals("108", vector.getAttributeNS(androidNs, "viewportWidth"))
            assertEquals("108", vector.getAttributeNS(androidNs, "viewportHeight"))
        }

        // Every monochrome layer is a pure white silhouette.
        for (monoPath in listOf(
            "app/src/main/res/drawable/ic_launcher_monochrome.xml",
            "app/src/omdroid/res/drawable/desktop_icon_monochrome.xml",
            "games/src/main/res/drawable/gamepad_monochrome.xml",
            "app/src/main/res/drawable/ic_tensorfold_monochrome.xml",
        )) {
            val mono = parseXml(monoPath)
            val monoPaths = mono.getElementsByTagName("path")
            assertEquals(1, monoPaths.length, "$monoPath must be a single-colour silhouette")
            assertEquals("#FFFFFF", (monoPaths.item(0) as Element).getAttributeNS(androidNs, "fillColor").uppercase(Locale.US))
        }

        // Every background is flat obsidian (#1A1B26) or flat storm (#24283B on homePreview), zero gradients.
        for (bgPath in listOf(
            "app/src/main/res/drawable/ic_launcher_background.xml",
            "app/src/omdroid/res/drawable/desktop_icon_background.xml",
            "games/src/main/res/drawable/games_background.xml",
            "app/src/main/res/drawable/ic_tensorfold_background.xml",
        )) {
            val bg = parseXml(bgPath)
            val solid = bg.getElementsByTagName("solid").item(0) as Element
            assertEquals(ground, solid.getAttributeNS(androidNs, "color").uppercase(Locale.US))
            assertEquals(0, bg.getElementsByTagName("gradient").length)
        }
        val previewBg = parseXml("app/src/homePreview/res/drawable/ic_launcher_background.xml")
        assertEquals(0, previewBg.getElementsByTagName("gradient").length, "homePreview background must be flat, no gradient")
        assertEquals("#24283B", (previewBg.getElementsByTagName("solid").item(0) as Element).getAttributeNS(androidNs, "color").uppercase(Locale.US))

        // Adaptive icon declarations name all three layers.
        for ((mipmap, prefix) in listOf("ic_launcher" to "ic_launcher_", "ic_launcher_tensorfold" to "ic_tensorfold_")) {
            val doc = parseXml("app/src/main/res/mipmap-anydpi-v26/$mipmap.xml")
            assertEquals(
                "@drawable/${prefix}background",
                (doc.getElementsByTagName("background").item(0) as Element).getAttributeNS(androidNs, "drawable"),
            )
            assertEquals(
                "@drawable/${prefix}foreground",
                (doc.getElementsByTagName("foreground").item(0) as Element).getAttributeNS(androidNs, "drawable"),
            )
            assertEquals(
                "@drawable/${prefix}monochrome",
                (doc.getElementsByTagName("monochrome").item(0) as Element).getAttributeNS(androidNs, "drawable"),
            )
        }
        val desktopIcon = parseXml("app/src/omdroid/res/mipmap-anydpi/ic_launcher_desktop.xml")
        assertEquals("@drawable/desktop_icon_background", (desktopIcon.getElementsByTagName("background").item(0) as Element).getAttributeNS(androidNs, "drawable"))
        assertEquals("@drawable/desktop_icon_foreground", (desktopIcon.getElementsByTagName("foreground").item(0) as Element).getAttributeNS(androidNs, "drawable"))
        assertEquals("@drawable/desktop_icon_monochrome", (desktopIcon.getElementsByTagName("monochrome").item(0) as Element).getAttributeNS(androidNs, "drawable"))
        val gamesIcon = parseXml("games/src/main/res/mipmap-anydpi-v26/games.xml")
        assertEquals("@drawable/games_background", (gamesIcon.getElementsByTagName("background").item(0) as Element).getAttributeNS(androidNs, "drawable"))
        assertEquals("@drawable/gamepad", (gamesIcon.getElementsByTagName("foreground").item(0) as Element).getAttributeNS(androidNs, "drawable"))
        assertEquals("@drawable/gamepad_monochrome", (gamesIcon.getElementsByTagName("monochrome").item(0) as Element).getAttributeNS(androidNs, "drawable"))

        // The launcher screen draws the tile: dark obsidian ground + mark.
        val layout = parseXml("app/src/main/res/layout/activity_launcher.xml")
        val logo = requireNotNull(findById(layout.documentElement, "logo"))
        assertEquals("@drawable/ic_launcher_tile", logo.getAttributeNS(androidNs, "src"))
    }

    @Test
    fun `TensorFoldActivity builds every dialog from the live activity context and guards lifecycle`() {
        val src = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        assertFalse(
            src.contains("createConfigurationContext"),
            "TensorFoldActivity must never pass createConfigurationContext (null window token) to dialogs",
        )
        val builderMatches = Regex("""(?:MaterialAlertDialogBuilder|AlertDialog\.Builder)\(([^)]+)\)""").findAll(src).toList()
        assertTrue(builderMatches.isNotEmpty(), "Expected at least one dialog builder in TensorFoldActivity")
        for (match in builderMatches) {
            val arg = match.groupValues[1].trim()
            assertEquals("this", arg, "Dialog builder must use the live Activity context (`this`), got `$arg`")
        }
        assertTrue(src.contains("if (isFinishing || isDestroyed) return"))
        assertTrue(src.contains("Looper.myLooper() != Looper.getMainLooper()"))
    }

    private fun findById(
        root: Element,
        id: String,
    ): Element? {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val target = "@+id/$id"
        if (root.getAttributeNS(androidNs, "id") == target) return root
        val children = root.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element) {
                findById(child, id)?.let { return it }
            }
        }
        return null
    }

    private fun descendants(root: Element): List<Element> =
        buildList {
            fun walk(el: Element) {
                val children = el.childNodes
                for (i in 0 until children.length) {
                    val child = children.item(i)
                    if (child is Element) {
                        add(child)
                        walk(child)
                    }
                }
            }
            walk(root)
        }

    @Test
    fun `compressed masthead is one bar with a single 44 dp square icon button and a11y descriptions`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val appNs = "http://schemas.android.com/apk/res-auto"
        val panelRoot = parseXml("app/src/main/res/layout/activity_tensorfold.xml").documentElement
        val masthead = requireNotNull(findById(panelRoot, "masthead")) { "Expected masthead in activity_tensorfold.xml" }

        assertEquals("horizontal", masthead.getAttributeNS(androidNs, "orientation"))
        assertEquals(null, findById(masthead, "mastheadRule"), "Internal masthead hairline rule must be removed")
        assertEquals(null, findById(masthead, "ramLine"), "ramLine must move out of masthead into MODELS")
        assertEquals(null, findById(panelRoot, "engineLine"), "Duplicate engineLine must be removed from the layout")

        for (id in listOf("mastheadBrand", "mastheadClock", "statusDot", "statusLine", "mastheadModel", "startStopButton")) {
            assertTrue(findById(masthead, id) != null, "Expected $id inside compressed masthead")
        }

        val buttonsInMasthead = descendants(masthead).filter { it.tagName.endsWith("Button") }
        assertEquals(1, buttonsInMasthead.size, "Masthead must carry exactly one start/stop icon button")
        val button = buttonsInMasthead.single()
        assertEquals("@+id/startStopButton", button.getAttributeNS(androidNs, "id"))
        // 48 dp touch target with 2 dp insets on all sides -> 44 dp visible square hairline icon button
        assertEquals("48dp", button.getAttributeNS(androidNs, "layout_width"))
        assertEquals("48dp", button.getAttributeNS(androidNs, "layout_height"))
        assertEquals("48dp", button.getAttributeNS(androidNs, "minWidth"))
        assertEquals("48dp", button.getAttributeNS(androidNs, "minHeight"))
        assertEquals("2dp", button.getAttributeNS(androidNs, "insetLeft"))
        assertEquals("2dp", button.getAttributeNS(androidNs, "insetTop"))
        assertEquals("2dp", button.getAttributeNS(androidNs, "insetRight"))
        assertEquals("2dp", button.getAttributeNS(androidNs, "insetBottom"))
        assertEquals("1dp", button.getAttributeNS(appNs, "strokeWidth"))
        assertEquals("0dp", button.getAttributeNS(appNs, "cornerRadius"))
        assertEquals("@string/tf_glyph_start", button.getAttributeNS(androidNs, "text"))
        assertEquals("@string/tf_cd_start_session", button.getAttributeNS(androidNs, "contentDescription"))

        val strings = parseStringsXml("app/src/main/res/values/strings.xml")
        assertEquals(TensorFoldMasthead.PLAY_GLYPH, strings["tf_glyph_start"])
        assertEquals(TensorFoldMasthead.STOP_GLYPH, strings["tf_glyph_stop"])
        assertEquals("Start session", strings["tf_cd_start_session"])
        assertEquals("Stop session", strings["tf_cd_stop_session"])
        assertEquals("Starting", strings["tf_state_starting"])

        val src = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        assertTrue(src.contains("TensorFoldMasthead.startStopState("))
        assertTrue(src.contains("startStopButton.contentDescription ="))
        assertTrue(src.contains("ViewCompat.setStateDescription(\n            startStopButton,"))
    }

    @Test
    fun `status row prints one word only and paints ERROR in the accent text colour`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val strings = parseStringsXml("app/src/main/res/values/strings.xml")

        assertEquals("Stopped", strings["tf_status_stopped"])
        assertEquals("Starting", strings["tf_status_starting"])
        assertEquals("Running", strings["tf_status_running"])
        assertEquals("Error", strings["tf_status_error"])
        for (key in listOf("tf_status_stopped", "tf_status_starting", "tf_status_running", "tf_status_error")) {
            val value = requireNotNull(strings[key])
            assertTrue(
                Regex("^[A-Za-z]+$").matches(value),
                "Status string $key must be a single word, got `$value`",
            )
        }
        for (removed in listOf(
            "tf_status_extracting",
            "tf_status_waiting_engine",
            "tf_status_waiting_proxy",
            "tf_status_ready",
            "tf_status_exited",
            "tf_status_timeout",
        )) {
            assertFalse(strings.containsKey(removed), "Old sentence status string $removed must be removed")
        }

        val panelRoot = parseXml("app/src/main/res/layout/activity_tensorfold.xml").documentElement
        val statusLine = requireNotNull(findById(panelRoot, "statusLine"))
        assertEquals("1", statusLine.getAttributeNS(androidNs, "maxLines"))
        assertEquals("@string/tf_status_stopped", statusLine.getAttributeNS(androidNs, "text"))

        // Architectural guard: statusLine.text is assigned in exactly one place (updateSessionBar),
        // exclusively from the 4-value TensorFoldSessionStatus enum, and paints ERROR with accentText.
        val src = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        val assignments = Regex("""\bstatusLine\.text\s*=""").findAll(src).toList()
        assertEquals(1, assignments.size, "statusLine.text must only be written from updateSessionBar")
        assertTrue(src.contains("TensorFoldSessionStatus.STOPPED -> getString(R.string.tf_status_stopped)"))
        assertTrue(src.contains("TensorFoldSessionStatus.STARTING -> getString(R.string.tf_status_starting)"))
        assertTrue(src.contains("TensorFoldSessionStatus.RUNNING -> getString(R.string.tf_status_running)"))
        assertTrue(src.contains("TensorFoldSessionStatus.ERROR -> getString(R.string.tf_status_error)"))
        assertTrue(
            src.contains("statusLine.setTextColor(if (control.isError) colors.accentText else colors.onSurfaceVariant)"),
            "ERROR status must paint statusLine with colors.accentText (AA-compliant vermilion cut)",
        )
    }

    @Test
    fun `MODELS section header is one line with free RAM and Wi-Fi switch and no duplicate model id`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val panelRoot = parseXml("app/src/main/res/layout/activity_tensorfold.xml").documentElement
        val picker = requireNotNull(findById(panelRoot, "pickerContainer"))
        val modelsHeader = requireNotNull(findById(picker, "modelsHeader")) {
            "Expected modelsHeader inside pickerContainer"
        }

        assertEquals("horizontal", modelsHeader.getAttributeNS(androidNs, "orientation"))
        val directChildren =
            (0 until modelsHeader.childNodes.length)
                .map { modelsHeader.childNodes.item(it) }
                .filterIsInstance<Element>()
        assertEquals(
            listOf("@+id/modelsHeading", "@+id/ramLine", "@+id/wifiOnlySwitch"),
            directChildren.map { it.getAttributeNS(androidNs, "id") },
            "MODELS header must be a single line holding only modelsHeading, ramLine, and wifiOnlySwitch",
        )
        assertEquals(
            null,
            findById(modelsHeader, "engineLine"),
            "MODELS header must not duplicate the masthead's model id",
        )
        assertEquals(
            null,
            findById(picker, "engineLine"),
            "pickerContainer must not carry a duplicate model-id view",
        )
        assertTrue(findById(picker, "modelsHeaderDivider") != null, "Expected modelsHeaderDivider inside pickerContainer")

        val strings = parseStringsXml("app/src/main/res/values/strings.xml")
        assertEquals("%1\$.2f GiB free", strings["tf_free_ram"])
        assertFalse(strings.containsKey("tf_engine_line"), "Old verbose tf_engine_line string must be removed")

        val src = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        assertFalse(src.contains("engineLine"), "TensorFoldActivity must not bind or assign removed engineLine")
    }

    @Test
    fun `every previously reachable control and status surface keeps its view id`() {
        val panelRoot = parseXml("app/src/main/res/layout/activity_tensorfold.xml").documentElement
        val requiredPanelIds =
            listOf(
                "rootContainer",
                "masthead",
                "mastheadBrand",
                "mastheadClock",
                "mastheadModel",
                "statusDot",
                "statusLine",
                "startStopButton",
                "headerDivider",
                "contentFrame",
                "pickerContainer",
                "loadingSplash",
                "matrixSplashView",
                "splashStatusDot",
                "splashStatusWord",
                "openChatButton",
                "progressCard",
                "progressRule",
                "progressMessage",
                "progressBar",
                "progressLogTail",
                "errorCard",
                "errorText",
                "errorCopyHint",
                "noModelsCard",
                "noModelsText",
                "modelsHeader",
                "modelsHeading",
                "ramLine",
                "wifiOnlySwitch",
                "modelsHeaderDivider",
                "modelListContainer",
                "voiceSection",
                "voiceRow",
                "voiceHeading",
                "voiceQualityBadge",
                "voiceSummary",
                "voiceChangeHint",
                "voicePoorQualityNotice",
                "voiceTtsSettingsButton",
                "voiceLogLine",
                "voiceSectionDivider",
                "thermalNotice",
                "chatWebView",
            )
        for (id in requiredPanelIds) {
            assertTrue(findById(panelRoot, id) != null, "Expected @$id in activity_tensorfold.xml")
        }

        val rowRoot = parseXml("app/src/main/res/layout/item_tensorfold_model.xml").documentElement
        val requiredRowIds =
            listOf(
                "modelActiveRule",
                "modelRadio",
                "modelName",
                "modelStatus",
                "modelWeights",
                "modelDetails",
                "modelProgressContainer",
                "modelProgressBar",
                "modelProgressText",
                "modelActionsRow",
                "modelSecondaryAction",
                "modelPrimaryAction",
                "modelRowDivider",
            )
        for (id in requiredRowIds) {
            assertTrue(findById(rowRoot, id) != null, "Expected @$id in item_tensorfold_model.xml")
        }
    }

    @Test
    fun `loading splash is layered above chat without focus, has Loading a11y description, and stays inside palette`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val panelRoot = parseXml("app/src/main/res/layout/activity_tensorfold.xml").documentElement
        val contentFrame = requireNotNull(findById(panelRoot, "contentFrame"))
        val directChildren =
            (0 until contentFrame.childNodes.length)
                .map { contentFrame.childNodes.item(it) }
                .filterIsInstance<Element>()
        assertEquals(
            listOf("@+id/pickerContainer", "@+id/chatWebView", "@+id/loadingSplash"),
            directChildren.map { it.getAttributeNS(androidNs, "id") },
            "loadingSplash must sit above chatWebView inside contentFrame so neither picker nor blank WebView flashes",
        )

        val splash = requireNotNull(findById(contentFrame, "loadingSplash"))
        assertEquals("false", splash.getAttributeNS(androidNs, "focusable"))
        val rainView = requireNotNull(findById(splash, "matrixSplashView"))
        assertEquals("com.phoshdroid.app.ai.MatrixSplashView", rainView.tagName)
        assertEquals("@string/tf_splash_loading_cd", rainView.getAttributeNS(androidNs, "contentDescription"))
        assertEquals("yes", rainView.getAttributeNS(androidNs, "importantForAccessibility"))
        assertEquals("false", rainView.getAttributeNS(androidNs, "focusable"))
        assertEquals("false", rainView.getAttributeNS(androidNs, "focusableInTouchMode"))
        assertEquals("false", rainView.getAttributeNS(androidNs, "clickable"))

        for (id in listOf("progressCard", "progressRule", "splashStatusDot", "splashStatusWord", "progressMessage", "progressBar", "progressLogTail")) {
            assertTrue(findById(splash, id) != null, "Expected $id beneath matrixSplashView inside loadingSplash")
        }

        val strings = parseStringsXml("app/src/main/res/values/strings.xml")
        assertEquals("Loading", strings["tf_splash_loading_cd"])

        val splashSrc = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/ai/MatrixSplashView.kt").readText()
        assertTrue(splashSrc.contains("Choreographer.getInstance()"))
        assertTrue(splashSrc.contains("TensorFoldSplashLayout.FRAME_INTERVAL_NS"))
        assertTrue(splashSrc.contains("TensorFoldSplashLayout.FRAME_INTERVAL_MS"))
        assertTrue(splashSrc.contains("Settings.Global.ANIMATOR_DURATION_SCALE"))
        assertTrue(splashSrc.contains("TensorFoldSplashLayout.shouldAnimate("))
        assertTrue(splashSrc.contains("override fun onDetachedFromWindow()"))
        assertTrue(splashSrc.contains("keepScreenOn = false"))
        assertFalse(splashSrc.contains("keepScreenOn = true"), "Splash must never keep the screen awake")
        assertFalse(splashSrc.contains("UI_MODE_NIGHT_MASK"), "Splash must not read the system night bit")
        assertFalse(splashSrc.contains("resources.configuration"), "Splash must not read system configuration")

        val activitySrc = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/TensorFoldActivity.kt").readText()
        assertTrue(activitySrc.contains("matrixSplashView.setActivityResumed(true)"))
        assertTrue(activitySrc.contains("matrixSplashView.setActivityResumed(false)"))
        assertTrue(activitySrc.contains("matrixSplashView.applyPalette(colors)"))
        assertTrue(activitySrc.contains("override fun onPageCommitVisible("))
        assertTrue(activitySrc.contains("override fun onPageFinished("))
    }

    @Test
    fun `splash caption borrows the masthead caps voice in secondary ink and adds no a11y node`() {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val panelRoot = parseXml("app/src/main/res/layout/activity_tensorfold.xml").documentElement

        // The caption is set at the voice the panel already uses for tracked caps: the masthead's
        // 10 sp brand line and 0.12 em tracking.
        val mastheadBrand = requireNotNull(findById(panelRoot, "mastheadBrand"))
        assertEquals("10sp", mastheadBrand.getAttributeNS(androidNs, "textSize"))
        assertEquals("0.12", mastheadBrand.getAttributeNS(androidNs, "letterSpacing"))
        assertEquals(10.0f, TensorFoldSplashLayout.CAPTION_MIN_TEXT_SIZE_DP, 1e-6f)
        assertEquals(0.12f, TensorFoldSplashLayout.CAPTION_TRACKING_EM, 1e-6f)

        val splashSrc = File(repoRoot, "app/src/main/kotlin/com/phoshdroid/app/ai/MatrixSplashView.kt").readText()
        // Decoration-plus-name: painted on the canvas, never a child view, so the splash keeps its
        // single "Loading" description and the panel's focus order is untouched.
        assertFalse(splashSrc.contains("addView("), "The caption must be painted, not a focusable child")
        assertEquals(
            1,
            Regex("""contentDescription\s*=""").findAll(splashSrc).count(),
            "The splash must keep exactly one content description: its own",
        )
        assertTrue(splashSrc.contains("captionColor = colors.onSurfaceVariant"), "Caption ink is the secondary ink")
        assertTrue(splashSrc.contains("captionBaselineY"), "The caption must draw on the layout's reserved baseline")
        assertTrue(
            splashSrc.contains("TensorFoldSplashLayout.CAPTION_TEXT"),
            "The caption text must come from the pure layout's constant",
        )

        // Secondary ink on the page is the AA pair the masthead clock already uses.
        for (colors in listOf(TensorFoldPalette.LIGHT, TensorFoldPalette.DARK)) {
            val ratio = WcagContrast.ratio(colors.onSurfaceVariant, colors.background)
            assertTrue(
                ratio >= WcagContrast.MIN_BODY_TEXT,
                "Caption ink must stay at AA body contrast, got $ratio",
            )
            assertTrue(
                TensorFoldPalette.uiContrastPairs(colors).any {
                    it.name == "status line on page" && it.foreground == colors.onSurfaceVariant
                },
                "The caption's ink/paper pair must stay in the audited contrast list",
            )
        }
    }
}
