package com.phoshdroid.app.ime

/**
 * Omnihome: how long a text-focus answer waits before the keyboard acts on it.
 *
 * The cursor-shape source only knows that the pointer shows an I-beam. On a touch screen the
 * pointer stays where the last finger lifted, so a surface that slides in under it (the app
 * drawer, whose search field comes to rest where the finger that opened it was) shows the I-beam
 * for a moment and the keyboard came up and went again. An answer that only the cursor holds is
 * therefore acted on once it has held for [CURSOR_ONLY_MS]; every other answer, and any change,
 * acts at once and cancels a pending one. A field the cursor really sits on still gets the
 * keyboard, a moment later; the text-input and accessibility sources are never delayed.
 */
object CursorFocusSettle {
    const val CURSOR_ONLY_MS = 600L

    fun delayMs(state: TextFocusState): Long =
        if (state.field && state.source == TextFocusSource.CURSOR) CURSOR_ONLY_MS else 0L
}
