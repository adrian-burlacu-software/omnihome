package com.phoshdroid.app.ai

import java.util.Locale

/**
 * The masthead's live clock line.
 *
 * Pure and JVM-testable: the panel formats the right-hand label through a string resource and
 * hands it only the `HH:MM` this returns, so the padding rule is covered without an instrumented
 * test.
 */
object TensorFoldMasthead {
    /** 24-hour clock, zero-padded, minutes only — `21:04`, `09:05`, `00:00`. */
    fun clock(hour24: Int, minute: Int): String {
        require(hour24 in 0..23) { "hour out of range: $hour24" }
        require(minute in 0..59) { "minute out of range: $minute" }
        return String.format(Locale.US, "%02d:%02d", hour24, minute)
    }
}
