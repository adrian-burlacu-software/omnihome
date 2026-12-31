package com.phoshdroid.app

/** Space below the search field, after Android's IME and gesture insets. */
internal class HomeDrawerSpace(availableDp: Int, adding: Boolean) {
    companion object {
        const val TAB_HEIGHT = 48
        const val TAB_GAP = 8
        const val HINT_HEIGHT = 36
        private const val TAB_ROW = TAB_HEIGHT + 2 * TAB_GAP
        private const val FIRST_RESULT = 56
    }

    val tabs = availableDp >= TAB_ROW + FIRST_RESULT
    val hint = adding && availableDp >= (if (tabs) TAB_ROW else 0) + HINT_HEIGHT + FIRST_RESULT
}
