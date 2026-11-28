package com.phoshdroid.app.ime

/** What the host does with the soft keyboard after one [TextFocus] record. */
enum class ImeAction {
    /** A text field has focus and nothing rules the keyboard out: put it up. */
    SHOW,

    /** No text field has focus, or a real keyboard makes it pointless: take it down. */
    HIDE,

    /** Not this mechanism's business: the keyboard keeps whatever state it has. */
    LEAVE,
}

/**
 * The one rule behind the keyboard following text focus, pure.
 *
 * Inputs: what the guest's state file says ([TextFocus]), the user's preference
 * ([com.phoshdroid.app.settings.PhoshdroidPreferences.keyboardFollowsFocus]), whether a hardware
 * keyboard is *in use* ([HardwareKeyboardUse]: one that has typed recently, not one merely
 * attached), whether the session is docked to an external display, and Termux:X11's own
 * `showIMEWhileExternalConnected` preference, which is the exception the hardware-keyboard rule
 * already honours in the submodule.
 *
 * The table, in order:
 *
 * | preference | docked | text field | hardware keyboard in use | action |
 * |------------|--------|------------|--------------------------|--------|
 * | off        | any    | any        | any                      | LEAVE  |
 * | on         | yes    | any        | any                      | LEAVE  |
 * | on         | no     | no         | any                      | HIDE   |
 * | on         | no     | yes        | yes, not allowed         | HIDE   |
 * | on         | no     | yes        | no, or allowed           | SHOW   |
 *
 * _Docked leaves everything alone, rather than hiding: on a monitor the soft keyboard is not
 * the natural input, and hiding on every focus change would fight the user's own toggle on
 * the extra-keys bar. `showIMEWhileExternalConnected` turning the hardware-keyboard rule off
 * is exactly Termux:X11's existing behaviour ([com.termux.x11.MainActivity.setExternalKeyboardConnected]
 * sets `setShowSoftInputOnFocus` from the same pair), so the two never disagree.
 */
object ImeFocusRule {
    fun decide(
        focus: TextFocus,
        keyboardFollowsFocus: Boolean,
        hardwareKeyboard: Boolean,
        docked: Boolean,
        keyboardWithHardwareKeyboard: Boolean = false,
    ): ImeAction =
        when {
            !keyboardFollowsFocus -> ImeAction.LEAVE
            docked -> ImeAction.LEAVE
            !focus.field -> ImeAction.HIDE
            hardwareKeyboard && !keyboardWithHardwareKeyboard -> ImeAction.HIDE
            else -> ImeAction.SHOW
        }
}
