package com.phoshdroid.app.launch

import java.util.Locale

/**
 * The UI-mode rule (r13): the desktop layout needs a physical keyboard **and** a
 * big enough panel. A docked monitor alone is no longer enough.
 *
 * `desktop = keyboardAttached && builtinDiagonalInches >= thresholdInches`
 *
 * The diagonal is the built-in display's own, measured by
 * [DockState.diagonalInches]; an unknown size keeps the mobile layout, because a
 * wrong guess would put a phone-sized panel into desktop mode. The threshold is
 * the user's setting ([DEFAULT_THRESHOLD_INCHES] when unset): high enough that
 * the Fold's cover panel (~6.3") stays mobile, low enough that its inner panel
 * (~7.6-8.0") qualifies.
 *
 * The user's `ui-pin` wins over the rule entirely: a pinned mode means the host
 * writes nothing at all (the guest applies the pin itself).
 */
object UiModePolicy {
    /** The shipped threshold: below this diagonal a keyboard still gets mobile. */
    const val DEFAULT_THRESHOLD_INCHES = 6.5

    /** What the settings screen offers, in inches. */
    val THRESHOLD_CHOICES = listOf(6.0, 6.5, 7.0, 7.5, 8.0)

    /** A stored threshold outside this range is a bad value, not a choice. */
    private const val MIN_THRESHOLD_INCHES = 4.0
    private const val MAX_THRESHOLD_INCHES = 12.0

    /**
     * Whether the guest should show the desktop UI: a physical alphabetic
     * keyboard is attached and the built-in panel's diagonal reaches
     * [thresholdInches]. An unknown diagonal ([diagonalInches] null) is never
     * desktop.
     */
    fun desktop(
        keyboard: Boolean,
        diagonalInches: Double?,
        thresholdInches: Double,
    ): Boolean = keyboard && diagonalInches != null && diagonalInches >= thresholdInches

    /** [desktop] as the mode string the guest reads. */
    fun mode(
        keyboard: Boolean,
        diagonalInches: Double?,
        thresholdInches: Double,
    ): String = if (desktop(keyboard, diagonalInches, thresholdInches)) UiMode.DESKTOP else UiMode.MOBILE

    /**
     * The mode the host must write into `ui`, or null when it must leave the
     * file alone: a pin of `mobile`/`desktop` stops every write, and a file that
     * already holds the rule's answer is not rewritten.
     */
    fun target(
        pin: String?,
        current: String?,
        keyboard: Boolean,
        diagonalInches: Double?,
        thresholdInches: Double,
    ): String? {
        if (UiMode.normalisePin(pin) != UiMode.AUTO) return null
        val target = mode(keyboard, diagonalInches, thresholdInches)
        return if (UiMode.normaliseMode(current) == target) null else target
    }

    /** A stored/app-provided threshold, normalised; garbage falls back to the default. */
    fun normaliseThreshold(raw: String?): Double {
        val value = raw?.trim()?.toDoubleOrNull() ?: return DEFAULT_THRESHOLD_INCHES
        return normaliseThreshold(value)
    }

    /** A threshold value, clamped to the sane range; non-finite falls back to the default. */
    fun normaliseThreshold(value: Double): Double =
        if (value.isFinite() && value in MIN_THRESHOLD_INCHES..MAX_THRESHOLD_INCHES) {
            value
        } else {
            DEFAULT_THRESHOLD_INCHES
        }

    /**
     * The one-decimal form used in the dock log lines (`in=7.8`), or `?` for an
     * unknown diagonal, so a device log shows the measurement the rule used.
     */
    fun formatInches(value: Double?): String =
        if (value == null || !value.isFinite()) "?" else String.format(Locale.US, "%.1f", value)
}
