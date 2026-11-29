package com.phoshdroid.app.settings

/** Android quotes UTF-8 SSIDs and returns other encodings as hexadecimal. Never treat as markup. */
object WifiNetworkName {
    fun display(raw: String?): String? {
        if (raw == null || raw.isEmpty() || raw == "<unknown ssid>" || raw.length > 130) return null
        val name = if (raw.startsWith('"') && raw.endsWith('"') && raw.length >= 2)
            raw.substring(1, raw.length - 1) else raw
        if (name.isEmpty() || name.length > 128) return null
        // Keep spaces, quotes and Unicode names, but prevent hidden controls from rewriting a row.
        return name.map { c ->
            if (c.code in 0..31 || c.code in 127..159 || c.code in 0x202A..0x202E ||
                c.code in 0x2066..0x2069) '\uFFFD' else c
        }.joinToString("")
    }
}
