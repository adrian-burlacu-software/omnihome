package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.SessionKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class EngineMemoryReleaseTest {
    @TempDir
    lateinit var rootfsDir: File

    @Test
    fun `critical trim levels release the AI engine while mild levels and UI hidden do not`() {
        val nonCritical =
            listOf(
                0,
                EngineMemoryRelease.TRIM_MEMORY_RUNNING_MODERATE,
                EngineMemoryRelease.TRIM_MEMORY_RUNNING_LOW,
                EngineMemoryRelease.TRIM_MEMORY_UI_HIDDEN,
            )
        for (level in nonCritical) {
            assertFalse(EngineMemoryRelease.isCriticalLevel(level), "level=$level should not be critical")
            val decision =
                EngineMemoryRelease.decideOnTrimMemory(
                    level = level,
                    sessionRunning = true,
                    sessionKind = SessionKind.AI,
                    nowMs = 10_000L,
                    lastReleaseAtMs = null,
                )
            assertFalse(decision.shouldRelease, "level=$level must not release")
            assertEquals(EngineMemoryRelease.Reason.BELOW_CRITICAL_LEVEL, decision.reason)
            assertNull(decision.nextLastReleaseAtMs)
        }

        val critical =
            listOf(
                EngineMemoryRelease.TRIM_MEMORY_RUNNING_CRITICAL,
                EngineMemoryRelease.TRIM_MEMORY_BACKGROUND,
                EngineMemoryRelease.TRIM_MEMORY_MODERATE,
                EngineMemoryRelease.TRIM_MEMORY_COMPLETE,
            )
        for (level in critical) {
            assertTrue(EngineMemoryRelease.isCriticalLevel(level), "level=$level should be critical")
            val decision =
                EngineMemoryRelease.decideOnTrimMemory(
                    level = level,
                    sessionRunning = true,
                    sessionKind = SessionKind.AI,
                    nowMs = 10_000L,
                    lastReleaseAtMs = null,
                )
            assertTrue(decision.shouldRelease, "level=$level must release")
            assertEquals(EngineMemoryRelease.Reason.RELEASE, decision.reason)
            assertEquals(10_000L, decision.nextLastReleaseAtMs)
        }
    }

    @Test
    fun `memory trim and low memory do nothing when no AI session is running`() {
        val cases =
            listOf(
                false to SessionKind.AI,
                false to null,
                true to SessionKind.DESKTOP,
                true to null,
            )
        for ((running, kind) in cases) {
            val trim =
                EngineMemoryRelease.decideOnTrimMemory(
                    level = EngineMemoryRelease.TRIM_MEMORY_RUNNING_CRITICAL,
                    sessionRunning = running,
                    sessionKind = kind,
                    nowMs = 5_000L,
                    lastReleaseAtMs = null,
                )
            assertFalse(trim.shouldRelease, "running=$running kind=$kind")
            assertEquals(EngineMemoryRelease.Reason.NO_ACTIVE_AI_SESSION, trim.reason)

            val low =
                EngineMemoryRelease.decideOnLowMemory(
                    sessionRunning = running,
                    sessionKind = kind,
                    nowMs = 5_000L,
                    lastReleaseAtMs = null,
                )
            assertFalse(low.shouldRelease, "onLowMemory running=$running kind=$kind")
            assertEquals(EngineMemoryRelease.Reason.NO_ACTIVE_AI_SESSION, low.reason)
        }
    }

    @Test
    fun `critical trim and low memory release at most once per cooldown window`() {
        val cooldown = EngineMemoryRelease.COOLDOWN_MS
        assertEquals(120_000L, cooldown)

        val first =
            EngineMemoryRelease.decideOnTrimMemory(
                level = EngineMemoryRelease.TRIM_MEMORY_RUNNING_CRITICAL,
                sessionRunning = true,
                sessionKind = SessionKind.AI,
                nowMs = 0L,
                lastReleaseAtMs = null,
            )
        assertTrue(first.shouldRelease)
        assertEquals(0L, first.nextLastReleaseAtMs)

        val duringCooldownTrim =
            EngineMemoryRelease.decideOnTrimMemory(
                level = EngineMemoryRelease.TRIM_MEMORY_COMPLETE,
                sessionRunning = true,
                sessionKind = SessionKind.AI,
                nowMs = cooldown - 1L,
                lastReleaseAtMs = first.nextLastReleaseAtMs,
            )
        assertFalse(duringCooldownTrim.shouldRelease)
        assertEquals(EngineMemoryRelease.Reason.IN_COOLDOWN, duringCooldownTrim.reason)
        assertEquals(0L, duringCooldownTrim.nextLastReleaseAtMs)

        val duringCooldownLow =
            EngineMemoryRelease.decideOnLowMemory(
                sessionRunning = true,
                sessionKind = SessionKind.AI,
                nowMs = cooldown - 1L,
                lastReleaseAtMs = first.nextLastReleaseAtMs,
            )
        assertFalse(duringCooldownLow.shouldRelease)
        assertEquals(EngineMemoryRelease.Reason.IN_COOLDOWN, duringCooldownLow.reason)
        assertEquals(0L, duringCooldownLow.nextLastReleaseAtMs)

        val afterCooldown =
            EngineMemoryRelease.decideOnLowMemory(
                sessionRunning = true,
                sessionKind = SessionKind.AI,
                nowMs = cooldown,
                lastReleaseAtMs = first.nextLastReleaseAtMs,
            )
        assertTrue(afterCooldown.shouldRelease)
        assertEquals(EngineMemoryRelease.Reason.RELEASE, afterCooldown.reason)
        assertEquals(cooldown, afterCooldown.nextLastReleaseAtMs)
    }

    @Test
    fun `writeReleaseMarker creates the guest control file atomically`() {
        val marker = EngineMemoryRelease.writeReleaseMarker(rootfsDir, epochSeconds = 1_700_000_000L)

        assertEquals(File(rootfsDir, EngineMemoryRelease.RELEASE_MARKER_PATH), marker)
        assertTrue(marker.isFile)
        assertEquals("1700000000\n", marker.readText())
        assertFalse(File(marker.parentFile, "${marker.name}.tmp").exists())
    }
}
