package com.phoshdroid.app.ime

/**
 * "Only when it is needed": is a hardware keyboard in use right now?
 *
 * The obvious reading — *is a keyboard attached?* — is the one this class exists to replace. It is
 * wrong in both directions on real devices:
 *
 * - A foldable's pogo keyboard can type without Android's configuration naming a keyboard at all
 *   (`Configuration.keyboard` keeps reporting no keys), so "nothing attached" shows a soft
 *   keyboard over hands that are already typing on it.
 * - A stale Bluetooth pairing stays reported as attached while it sits in a drawer, so "something
 *   attached" denies the soft keyboard for a keyboard nobody is touching.
 *
 * What both failure modes agree on is the signal that matters: whether a hardware keyboard has
 * *produced a key* recently. [android.content.res.Configuration] therefore only ever gets to rule a
 * keyboard out (no keys reported and nothing ever typed), never in — the outcome rests on the
 * key-down reading, which [com.termux.x11.utils.HardwareKeyWatch] takes from the keys that reach
 * the desktop (`MainActivity.lastHardwareKeyDownUptime()`).
 *
 * The rule fails open: a keyboard that is attached but has never typed since the session started
 * does not keep the soft keyboard away. A soft keyboard the user does not want is one tap away
 * from gone; a suppressed one cannot be reached at all.
 */
object HardwareKeyboardUse {
    /**
     * `android.content.res.Configuration.KEYBOARD_NOKEYS`, repeated here so the rule stays a pure
     * class with no Android import (its tests run on the JVM).
     */
    const val KEYBOARD_NOKEYS = 1

    /**
     * How long one key press keeps the soft keyboard away. Long enough that typing a sentence on a
     * physical keyboard never has a soft keyboard appear between keystrokes, short enough that a
     * keyboard untouched for this long is not holding the session's input hostage.
     */
    const val RECENT_MS = 5 * 60 * 1000L

    /**
     * @param configKeyboard `Configuration.keyboard` (`KEYBOARD_NOKEYS`, `KEYBOARD_QWERTY`, …)
     * @param lastKeyDownMs  `SystemClock.uptimeMillis()` of the last hardware key-down, 0 if none
     * @param nowMs          `SystemClock.uptimeMillis()` now, the same clock as [lastKeyDownMs]
     * @param recentMs       how long a press counts, [RECENT_MS] unless a test says otherwise
     */
    fun inUse(
        configKeyboard: Int,
        lastKeyDownMs: Long,
        nowMs: Long,
        recentMs: Long = RECENT_MS,
    ): Boolean =
        when {
            // Nothing is attached and nothing has ever typed: there is no keyboard to weigh.
            configKeyboard == KEYBOARD_NOKEYS && lastKeyDownMs <= 0 -> false
            // A real keyboard typed within the window: in use, whatever the configuration claims.
            lastKeyDownMs > 0 && nowMs >= lastKeyDownMs && nowMs - lastKeyDownMs <= recentMs -> true
            // A clock that went backwards is a caller's mistake, not a key press from the future;
            // counting it as recent keeps the soft keyboard away rather than popping it up.
            lastKeyDownMs > nowMs && nowMs > 0 -> true
            // Attached but silent for the window (or never typed this session): not in use.
            else -> false
        }
}
