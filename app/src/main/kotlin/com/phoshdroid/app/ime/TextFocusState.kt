package com.phoshdroid.app.ime

/** Which guest producer a text-focus answer came from (the log line says which). */
enum class TextFocusSource(
    val label: String,
) {
    /** `zwp_input_method_manager_v2`: clients that speak the Wayland text-input protocol. */
    INPUT_METHOD("im"),

    /** AT-SPI: the accessibility bus, which is toolkit-level and display-agnostic. */
    ACCESSIBILITY("a11y"),

    /** Hyprland cursor-shape plugin: I-beam cursor across XWayland and Wayland clients. */
    CURSOR("cursor"),

    /** More than one source holds a text field; the most specific record is reported. */
    BOTH("both"),

    /** No source holds a text field. */
    NONE("none"),
}

/**
 * The guest's three text-focus records, combined into the one answer the keyboard rule acts on.
 *
 * The guest writes three independent files into [com.phoshdroid.app.proot.ProotCommandBuilder.runtimeDir]:
 *
 * - [TextFocusWatcher.FILE] from `omdroid-text-focus`, a passive `zwp_input_method_manager_v2`
 *   client: it sees exactly the clients that speak the Wayland text-input protocol, which excludes
 *   XWayland applications, terminals and every toolkit that opts out.
 * - [TextFocusWatcher.A11Y_FILE] from `omdroid-text-focus-a11y`, a subscriber to AT-SPI's
 *   `object:state-changed:focused`: every GTK3/GTK4, Qt, Chromium and Electron application
 *   publishes focus there regardless of its display backend, so XWayland is covered too.
 * - [TextFocusWatcher.CURSOR_FILE] from `omdroid-text-focus-cursor.so`, a Hyprland plugin that
 *   observes I-beam cursors across `wp_cursor_shape_v1`, XWayland/Wayland SHM cursor surfaces and
 *   XWayland XFixes cursor names, covering X11 applications that reach neither protocol above.
 *
 * Text focus is active when **any** source says so: one field can be reported by one source and not
 * the others, and a `0` in one source must never mask a `1` in another. [focus] reports the most
 * specific active record (accessibility first for role-derived purpose, then text-input for
 * client content hints, then cursor); [source] names where it came from and is the `src=` field
 * of the log line.
 *
 * Pure data: [ImeFocusRule] stays the only place the decision lives, and the watcher only
 * assembles this from the three files.
 */
data class TextFocusState(
    val inputMethod: TextFocus = TextFocus.NONE,
    val accessibility: TextFocus = TextFocus.NONE,
    val cursor: TextFocus = TextFocus.NONE,
) {
    /** A text field has focus in at least one source: the question the keyboard rule asks. */
    val field: Boolean
        get() = inputMethod.field || accessibility.field || cursor.field

    /** The record to report: accessibility, then text-input, then cursor. */
    val focus: TextFocus
        get() =
            when {
                accessibility.field -> accessibility
                inputMethod.field -> inputMethod
                cursor.field -> cursor
                else -> TextFocus.NONE
            }

    val hint: String
        get() = focus.hint

    val purpose: String
        get() = focus.purpose

    val source: TextFocusSource
        get() {
            val activeCount =
                (if (inputMethod.field) 1 else 0) +
                    (if (accessibility.field) 1 else 0) +
                    (if (cursor.field) 1 else 0)
            return when {
                activeCount >= 2 -> TextFocusSource.BOTH
                accessibility.field -> TextFocusSource.ACCESSIBILITY
                inputMethod.field -> TextFocusSource.INPUT_METHOD
                cursor.field -> TextFocusSource.CURSOR
                else -> TextFocusSource.NONE
            }
        }

    /**
     * Omnihome: whether a text field took focus since [previous], the answer acted on before this
     * one: a source that held no field now holds one, or a source's record changed. A field that
     * merely still holds focus is not new. Omarchy's menu field (Qt Quick) never reports losing
     * focus when the menu closes, so its accessibility record stays `1`; the next unrelated change
     * in another source (the menu's own Wayland text input going away) re-sent that `1`, and the
     * keyboard the user had just put down came back a moment after the menu closed. With no
     * [previous] answer (a new session), any field is new.
     */
    fun gainedFocusSince(previous: TextFocusState?): Boolean {
        if (previous == null) return field
        fun gained(before: TextFocus, now: TextFocus) = now.field && (!before.field || before != now)
        return gained(previous.inputMethod, inputMethod) ||
            gained(previous.accessibility, accessibility) ||
            gained(previous.cursor, cursor)
    }

    companion object {
        /** Nothing has text focus; also the answer when no file can be read. */
        val NONE = TextFocusState()
    }
}
