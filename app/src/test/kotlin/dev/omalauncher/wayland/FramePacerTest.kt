package dev.omalauncher.wayland

import android.app.GameManager
import android.os.PowerManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FramePacerTest {
    private val second = 1_000_000_000L

    private fun drawnVsyncs(
        hz: Double,
        seconds: Int = 10,
        fps: Int = 60,
        jitter: (Int) -> Long = { 0L },
    ): List<Long> {
        val pacer = FramePacer(fps)
        val period = (second / hz).toLong()
        val start = 5 * second
        return (0 until (hz * seconds).toInt())
            .map { start + (it * second / hz).toLong() + jitter(it) }
            .filter { pacer.draws(it, period) }
    }

    private fun assertPaced(
        hz: Double,
        drawn: List<Long>,
    ) {
        val seconds = (drawn.last() - drawn.first()).toDouble() / second
        val fps = (drawn.size - 1) / seconds
        assertTrue(fps in 59.0..60.6, "$hz Hz drew at $fps fps")
        val period = second / hz
        val gaps = drawn.zipWithNext { a, b -> b - a }
        assertTrue(gaps.max() <= second / 60 + period + 1, "$hz Hz left a gap of ${gaps.max()} ns")
        for (i in drawn.indices) {
            val inASecond = drawn.subList(i, drawn.size).takeWhile { it < drawn[i] + second }.size
            assertTrue(inASecond <= 61, "$hz Hz drew $inASecond frames in a second")
        }
    }

    @Test fun `game limits keep an even cadence on divisible refresh rates`() {
        for ((hz, fps) in listOf(120 to 40, 90 to 45, 60 to 30, 120 to 30, 90 to 30)) {
            val frames = drawnVsyncs(hz.toDouble(), fps = fps)
            assertEquals(10 * fps, frames.size)
            assertTrue(frames.zipWithNext().all { (a, b) -> (b - a) in second / fps..second / fps + 1 })
        }
    }

    @Test fun `game limits still apply when Android declines the refresh rate hint`() {
        for (hz in listOf(60.0, 90.0, 120.0, 144.0)) {
            for (fps in listOf(30, 40, 45, 60)) {
                val frames = drawnVsyncs(hz, fps = fps)
                assertTrue(frames.size in fps * 10 - 1..fps * 10 + 1, "$hz Hz, $fps FPS gave ${frames.size} frames")
            }
        }
    }

    @Test fun `severe thermal pressure backs off until the phone cools`() {
        val pacing = GamePacing()
        pacing.updateThermal(PowerManager.THERMAL_STATUS_MODERATE)
        assertEquals(40, pacing.rate(40))
        for (status in listOf(PowerManager.THERMAL_STATUS_SEVERE, PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_MODERATE)) {
            pacing.updateThermal(status)
            for (cap in listOf(30, 40, 45, 60)) assertEquals(30, pacing.rate(cap))
        }
        pacing.updateThermal(PowerManager.THERMAL_STATUS_LIGHT)
        assertEquals(45, pacing.rate(45))
        assertEquals(30, pacing.rate(30))
        assertEquals(60, pacing.rate(0))
        assertEquals(60, pacing.rate(Int.MAX_VALUE))
    }

    @Test fun `battery game mode caps presentation at 30 FPS while severe heat still overrides performance mode`() {
        val pacing = GamePacing()
        pacing.updateGameMode(GameManager.GAME_MODE_BATTERY)
        for (cap in listOf(30, 40, 45, 60)) assertEquals(30, pacing.rate(cap))
        pacing.updateGameMode(GameManager.GAME_MODE_PERFORMANCE)
        assertEquals(40, pacing.rate(40))
        assertEquals(60, pacing.rate(60))
        pacing.updateThermal(PowerManager.THERMAL_STATUS_SEVERE)
        assertEquals(30, pacing.rate(60))
        pacing.updateThermal(PowerManager.THERMAL_STATUS_NONE)
        assertEquals(45, pacing.rate(45))
        pacing.updateGameMode(null)
        assertEquals(40, pacing.rate(40))
    }

    @Test fun sixtyHertzDrawsEveryVsync() {
        val drawn = drawnVsyncs(60.0)
        assertEquals(600, drawn.size)
        assertPaced(60.0, drawn)
    }

    @Test fun ninetyHertzAlternatesOneAndTwoVsyncs() {
        val drawn = drawnVsyncs(90.0)
        assertPaced(90.0, drawn)
        val period = second / 90.0
        val steps = drawn.zipWithNext { a, b -> Math.round((b - a) / period).toInt() }
        assertEquals(setOf(1, 2), steps.toSet())
        assertTrue(steps.zipWithNext().none { (a, b) -> a == b })
    }

    @Test fun oneTwentyHertzDrawsEverySecondVsync() {
        val drawn = drawnVsyncs(120.0)
        assertPaced(120.0, drawn)
        val period = second / 120.0
        assertEquals(setOf(2), drawn.zipWithNext { a, b -> Math.round((b - a) / period).toInt() }.toSet())
    }

    @Test fun oneFortyFourHertzStaysAtSixty() = assertPaced(144.0, drawnVsyncs(144.0))

    @Test fun jitteredVsyncsStayPaced() {
        val random = java.util.Random(1)
        for (hz in listOf(60.0, 90.0, 120.0, 144.0)) {
            assertPaced(hz, drawnVsyncs(hz) { random.nextInt(2_000_000).toLong() - 1_000_000 })
        }
    }

    @Test fun displaysSlightlyOffSixtyStillDrawEveryVsync() {
        for (hz in listOf(59.9, 60.1)) {
            val drawn = drawnVsyncs(hz)
            assertEquals(drawn.size, (hz * 10).toInt())
        }
    }

    @Test fun firstFrameAfterIdleDrawsAtOnce() {
        val pacer = FramePacer()
        val period = second / 90
        assertTrue(pacer.draws(10 * second, period))
        assertTrue(pacer.draws(20 * second, period))
        assertTrue(pacer.draws(20 * second + period, period))
        assertTrue(!pacer.draws(20 * second + 2 * period, period))
    }

    @Test fun aSlowClientIsNotCaughtUpWithABurst() {
        val pacer = FramePacer()
        val period = second / 120
        val drawn = (0 until 1200).map { it * period }.filterIndexed { i, v -> (i % 8 == 0 || i > 600) && pacer.draws(v, period) }
        val fast = drawn.filter { it > 600 * period }
        assertTrue(fast.zipWithNext { a, b -> b - a }.drop(1).all { it == 2 * period })
    }
}
