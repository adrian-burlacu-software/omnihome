package com.phoshdroid.app.settings

/** Conversion between the desktop slider and Android's discrete media-volume steps. */
object MediaVolume {
    fun percent(index: Int, maximum: Int): Int? =
        if (maximum <= 0 || index !in 0..maximum) null else (index * 100.0 / maximum).toInt()

    fun index(percent: Int, minimum: Int, maximum: Int): Int {
        require(percent in 0..100 && minimum >= 0 && maximum >= minimum)
        return kotlin.math.round(percent * maximum / 100.0).toInt().coerceIn(minimum, maximum)
    }

    fun requestedPercent(action: String): Int? {
        if (!action.matches(Regex("media-volume:(0|[1-9][0-9]?|100)"))) return null
        return action.substringAfter(':').toInt()
    }
}
