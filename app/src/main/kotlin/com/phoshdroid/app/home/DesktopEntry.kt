package com.phoshdroid.app.home

/**
 * One Linux application from a freedesktop `.desktop` file, as the home screen needs it.
 *
 * [id] is the desktop-file id (`org.gnome.Nautilus.desktop`, `omarchy-webapp-chatgpt.desktop`): the
 * name the guest's launcher and `gtk-launch` use, and the key a launch request carries.
 */
data class DesktopEntry(
    val id: String,
    val name: String,
    val exec: String,
    val icon: String?,
    val comment: String?,
    val categories: List<String>,
    val terminal: Boolean,
    val keywords: List<String>,
)

/**
 * A small, strict reader for the Desktop Entry Specification (version 1.5): only the
 * `[Desktop Entry]` group, unlocalised keys (with an optional `Name[lang]` preference), and the
 * visibility rules a launcher must honour (`Type`, `NoDisplay`, `Hidden`, `OnlyShowIn`, `NotShowIn`).
 */
object DesktopEntryParser {
    /** The desktops a Hyprland session matches in `OnlyShowIn` / `NotShowIn`. */
    private val SESSION_DESKTOPS = setOf("Hyprland", "wlroots")

    fun parse(
        id: String,
        text: String,
        language: String? = null,
    ): DesktopEntry? {
        val keys = mutableMapOf<String, String>()
        var inMain = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[")) {
                inMain = line == "[Desktop Entry]"
                continue
            }
            if (!inMain) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            // The first occurrence wins, as in GLib.
            keys.putIfAbsent(key, unescape(line.substring(eq + 1).trim()))
        }
        if (keys["Type"] != "Application") return null
        if (keys["NoDisplay"].isTrue() || keys["Hidden"].isTrue()) return null
        val only = list(keys["OnlyShowIn"])
        if (only.isNotEmpty() && only.none { it in SESSION_DESKTOPS }) return null
        if (list(keys["NotShowIn"]).any { it in SESSION_DESKTOPS }) return null
        val exec = keys["Exec"]?.takeIf { it.isNotBlank() } ?: return null
        val name = language?.let { localised(keys, "Name", it) } ?: keys["Name"] ?: return null
        return DesktopEntry(
            id = id,
            name = name,
            exec = exec,
            icon = keys["Icon"]?.takeIf { it.isNotBlank() },
            comment = (language?.let { localised(keys, "Comment", it) } ?: keys["Comment"])?.takeIf { it.isNotBlank() },
            categories = list(keys["Categories"]),
            terminal = keys["Terminal"].isTrue(),
            keywords = list(keys["Keywords"]),
        )
    }

    private fun localised(
        keys: Map<String, String>,
        key: String,
        language: String,
    ): String? {
        // lang_COUNTRY, then lang (spec section "Localized values for keys").
        val lang = language.substringBefore('_').substringBefore('-')
        val country = language.replace('-', '_')
        return keys["$key[$country]"] ?: keys["$key[$lang]"]
    }

    private fun String?.isTrue() = this == "true"

    private fun list(value: String?): List<String> = value?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    private fun unescape(value: String): String {
        if ('\\' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val n = value[i + 1]) {
                    's' -> out.append(' ')
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    '\\' -> out.append('\\')
                    else -> out.append('\\').append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
