package com.phoshdroid.app.ime

/**
 * One record of the guest's text-focus state file: `/run/user/1000/omdroid-text-focus`
 * in the guest, `<prefix>/tmp/omarchy-runtime/omdroid-text-focus` on the host (the same
 * directory [com.phoshdroid.app.proot.ProotCommandBuilder.runtimeDir] names).
 *
 * The guest writes `1 <content_hint> <content_purpose>` when a text field takes focus and
 * `0` when it loses it, replacing the file atomically. Anything else — a missing file, an
 * empty or half-written record, an unknown shape — parses to [NONE]: "no text field" is the
 * only safe default, because every other answer would leave the keyboard up over a desktop
 * nobody is typing into.
 */
data class TextFocus(
    val field: Boolean,
    val hint: String = "",
    val purpose: String = "",
) {
    companion object {
        /** No text field has focus; also the answer for a record the parser cannot read. */
        val NONE = TextFocus(field = false)

        fun parse(text: String?): TextFocus {
            val parts = text?.trim()?.split(WHITESPACE).orEmpty()
            if (parts.firstOrNull() != "1") return NONE
            return TextFocus(
                field = true,
                hint = parts.getOrNull(1).orEmpty(),
                purpose = parts.getOrNull(2).orEmpty(),
            )
        }

        private val WHITESPACE = Regex("""\s+""")
    }
}
