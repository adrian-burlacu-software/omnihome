package com.phoshdroid.app.ime

/** Which guest producer a text-focus answer came from (the log line says which). */
enum class TextFocusSource(
    val label: String,
) {
    /** `zwp_input_method_manager_v2`: clients that speak the Wayland text-input protocol. */
    INPUT_METHOD("im"),

    /** AT-SPI: the accessibility bus, which is toolkit-level and display-agnostic. */
    ACCESSIBILITY("a11y"),

    /** Both records hold a text field; the accessibility record is the one reported. */
    BOTH("both"),

    /** Neither record holds a text field. */
    NONE("none"),
}

/**
 * The guest's two text-focus records, combined into the one answer the keyboard rule acts on.
 *
 * The guest writes two independent files into [com.phoshdroid.app.proot.ProotCommandBuilder.runtimeDir]:
 *
 * - [TextFocusWatcher.FILE] from `omdroid-text-focus`, a passive `zwp_input_method_manager_v2`
 *   client: it sees exactly the clients that speak the Wayland text-input protocol, which excludes
 *   XWayland applications, terminals and every toolkit that opts out.
 * - [TextFocusWatcher.A11Y_FILE] from `omdroid-text-focus-a11y`, a subscriber to AT-SPI's
 *   `object:state-changed:focused`: every GTK3/GTK4, Qt, Chromium and Electron application
 *   publishes focus there regardless of its display backend, so XWayland is covered too.
 *
 * Text focus is active when **either** says so: one field can be reported by one source and not
 * the other (a Wayland Chromium enables text-input-v3, an XWayland one only AT-SPI), and a
 * keyboard that hid because the other source stayed quiet would be worse than either alone.
 * [focus] is the record to report, preferring the accessibility one when both are active because
 * its purpose is derived from the accessible role (password, terminal) and is therefore the more
 * specific answer; [source] names where it came from and is the `src=` field of the log line.
 *
 * Pure data: [ImeFocusRule] stays the only place the decision lives, and the watcher only
 * assembles this from two files.
 */
data class TextFocusState(
    val inputMethod: TextFocus = TextFocus.NONE,
    val accessibility: TextFocus = TextFocus.NONE,
) {
    /** A text field has focus in at least one source: the question the keyboard rule asks. */
    val field: Boolean
        get() = inputMethod.field || accessibility.field

    /** The record to report: the accessibility one when it is active, else the text-input one. */
    val focus: TextFocus
        get() = if (accessibility.field) accessibility else inputMethod

    val hint: String
        get() = focus.hint

    val purpose: String
        get() = focus.purpose

    val source: TextFocusSource
        get() =
            when {
                inputMethod.field && accessibility.field -> TextFocusSource.BOTH
                accessibility.field -> TextFocusSource.ACCESSIBILITY
                inputMethod.field -> TextFocusSource.INPUT_METHOD
                else -> TextFocusSource.NONE
            }

    companion object {
        /** Nothing has text focus; also the answer when neither file can be read. */
        val NONE = TextFocusState()
    }
}
