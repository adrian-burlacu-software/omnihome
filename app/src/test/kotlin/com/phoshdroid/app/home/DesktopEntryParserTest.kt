package com.phoshdroid.app.home

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopEntryParserTest {
    private fun parse(
        text: String,
        lang: String? = null,
    ) = DesktopEntryParser.parse("app.desktop", text.trimIndent(), lang)

    @Test
    fun `a plain application entry is read`() {
        val e =
            parse(
                """
                [Desktop Entry]
                Type=Application
                Name=Files
                Comment=Browse files
                Exec=nautilus --new-window %U
                Icon=org.gnome.Nautilus
                Categories=GNOME;Utility;Core;
                Keywords=folder;manager;
                Terminal=false

                [Desktop Action new-window]
                Name=Something else
                Exec=ignored
                """,
            )!!
        assertEquals("Files", e.name)
        assertEquals("nautilus --new-window %U", e.exec)
        assertEquals("org.gnome.Nautilus", e.icon)
        assertEquals(listOf("GNOME", "Utility", "Core"), e.categories)
        assertEquals(listOf("folder", "manager"), e.keywords)
    }

    @Test
    fun `hidden, NoDisplay, links and other desktops are skipped`() {
        assertNull(parse("[Desktop Entry]\nType=Application\nName=A\nExec=a\nNoDisplay=true"))
        assertNull(parse("[Desktop Entry]\nType=Application\nName=A\nExec=a\nHidden=true"))
        assertNull(parse("[Desktop Entry]\nType=Link\nName=A\nURL=https://x"))
        assertNull(parse("[Desktop Entry]\nType=Application\nName=A\nExec=a\nOnlyShowIn=GNOME;KDE;"))
        assertNull(parse("[Desktop Entry]\nType=Application\nName=A\nExec=a\nNotShowIn=Hyprland;"))
        assertNull(parse("[Desktop Entry]\nType=Application\nName=A"))
    }

    @Test
    fun `OnlyShowIn Hyprland is shown`() {
        assertTrue(parse("[Desktop Entry]\nType=Application\nName=A\nExec=a\nOnlyShowIn=Hyprland;") != null)
    }

    @Test
    fun `localised names prefer lang_COUNTRY, then lang, then the plain key`() {
        val text = "[Desktop Entry]\nType=Application\nExec=a\nName=Files\nName[de]=Dateien\nName[pt_BR]=Arquivos"
        assertEquals("Arquivos", parse(text, "pt-BR")!!.name)
        assertEquals("Dateien", parse(text, "de-AT")!!.name)
        assertEquals("Files", parse(text, "fr")!!.name)
    }

    @Test
    fun `escapes and terminal apps`() {
        val e = parse("[Desktop Entry]\nType=Application\nName=Top\\sTool\nExec=btop\nTerminal=true")!!
        assertEquals("Top Tool", e.name)
        assertTrue(e.terminal)
    }
}
