package dev.omalauncher.wayland

import android.app.GameManager
import android.os.PowerManager
import kotlin.math.abs

/** Throttle presentation, keeping the per-title launch settings intact. Hysteresis
 * avoids alternating frame rates on the boundary between moderate and severe. */
internal class GamePacing {
    private var limited = false
    private var battery = false

    fun updateThermal(status: Int) {
        if (status >= PowerManager.THERMAL_STATUS_SEVERE) limited = true
        if (status in PowerManager.THERMAL_STATUS_NONE..PowerManager.THERMAL_STATUS_LIGHT) limited = false
    }

    fun updateGameMode(mode: Int?) {
        battery = mode == GameManager.GAME_MODE_BATTERY
    }

    fun rate(requested: Int) = when {
        limited || battery -> 30
        requested == 30 || requested == 40 || requested == 45 -> requested
        else -> 60
    }
}

internal class FramePacer(
    rate: Int = 60,
) {
    private val interval = 1_000_000_000L / rate
    private var due = Long.MIN_VALUE / 2

    fun draws(
        vsync: Long,
        period: Long,
    ): Boolean {
        val early = due - vsync
        if (early > period / 2) return false
        due = if (early < -period || abs(early) <= period / 8) vsync + interval else due + interval
        return true
    }
}
