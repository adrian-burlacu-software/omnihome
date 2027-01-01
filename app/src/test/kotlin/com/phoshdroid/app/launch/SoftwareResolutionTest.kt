package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SoftwareResolutionTest {

    @Test
    fun `software at scale 2 undocked halves`() {
        assertTrue(SoftwareResolution.shouldScaleHalf(GpuMode.SOFTWARE, scale = 2, docked = false))
    }

    @Test
    fun `kgsl at scale 2 undocked stays native`() {
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.KGSL, scale = 2, docked = false))
    }

    @Test
    fun `software at scale 1 undocked stays native`() {
        // A 1080p phone at scale 1 has no spare pixels to give back.
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.SOFTWARE, scale = 1, docked = false))
    }

    @Test
    fun `software at scale 2 docked stays native`() {
        // The monitor is a real target and the dock path stays on native at scale 1 (a3).
        assertFalse(SoftwareResolution.shouldScaleHalf(GpuMode.SOFTWARE, scale = 2, docked = true))
    }

    @Test
    fun `a forced software setting counts on an adreno device`() {
        // The user chose software on a phone whose KGSL node is fine: the guest really is on
        // llvmpipe, so the half path applies.
        val gpu = GpuModeRule.resolve(GpuModeRule.SOFTWARE, kgslUsable = true)
        assertEquals(GpuMode.SOFTWARE, gpu)
        assertTrue(SoftwareResolution.shouldScaleHalf(gpu, scale = 2, docked = false))
    }

    @Test
    fun `auto that resolves to software counts`() {
        // No usable Adreno node (Mali, Xclipse, PowerVR): auto lands on the CPU rasteriser.
        val gpu = GpuModeRule.resolve(GpuModeRule.AUTO, kgslUsable = false)
        assertEquals(GpuMode.SOFTWARE, gpu)
        assertTrue(SoftwareResolution.shouldScaleHalf(gpu, scale = 2, docked = false))
    }

    @Test
    fun `auto that resolves to kgsl stays native`() {
        val gpu = GpuModeRule.resolve(GpuModeRule.AUTO, kgslUsable = true)
        assertEquals(GpuMode.KGSL, gpu)
        assertFalse(SoftwareResolution.shouldScaleHalf(gpu, scale = 2, docked = false))
    }

    @Test
    fun `the half path writes scaled at 200 and runs the guest at 1`() {
        val session = SoftwareResolution.forSession(GpuMode.SOFTWARE, scale = 2, docked = false)
        assertTrue(session.halfResolution)
        assertEquals("scaled", session.resolutionMode)
        assertEquals(200, session.displayScale)
        assertEquals(1, session.guestScale)
    }

    @Test
    fun `every other case writes native at 100 and keeps the resolved scale`() {
        listOf(
            SoftwareResolution.forSession(GpuMode.KGSL, scale = 2, docked = false),
            SoftwareResolution.forSession(GpuMode.SOFTWARE, scale = 1, docked = false),
            SoftwareResolution.forSession(GpuMode.SOFTWARE, scale = 2, docked = true),
        ).forEach { session ->
            assertFalse(session.halfResolution)
            assertEquals("native", session.resolutionMode)
            assertEquals(100, session.displayScale)
        }
        assertEquals(
            2,
            SoftwareResolution.forSession(GpuMode.KGSL, scale = 2, docked = false).guestScale,
        )
        assertEquals(
            1,
            SoftwareResolution.forSession(GpuMode.SOFTWARE, scale = 1, docked = false).guestScale,
        )
        assertEquals(
            2,
            SoftwareResolution.forSession(GpuMode.SOFTWARE, scale = 2, docked = true).guestScale,
        )
    }

    @Test
    fun `the predicted root halves each axis`() {
        // The tablet's real root is 3200x1971; LorieView's width * 100 / 200 gives the same
        // 985, so the X root the guest starts with is what the scale asks for.
        val half = SoftwareResolution.xRoot(XGeometry(3200, 1971, 0))
        assertEquals(XGeometry(1600, 985, 0), half)
    }

    @Test
    fun `an odd side loses the half pixel, as the surface division does`() {
        assertEquals(XGeometry(1600, 985, 0), SoftwareResolution.xRoot(XGeometry(3201, 1971, 0)))
    }

    @Test
    fun `the half root keeps the bottom gap`() {
        assertEquals(XGeometry(1600, 1068, 7), SoftwareResolution.xRoot(XGeometry(3200, 2136, 7)))
    }

    @Test
    fun `auto halves KGSL on 4 GB tight-memory devices`() {
        assertTrue(
            SoftwareResolution.shouldScaleHalf(
                GpuMode.KGSL,
                scale = 2,
                docked = false,
                preference = SoftwareResolution.PREF_AUTO,
                tightMemory = true,
            ),
        )
    }

    @Test
    fun `explicit half preference enables performance mode on 6 GB KGSL devices`() {
        val session =
            SoftwareResolution.forSession(
                GpuMode.KGSL,
                scale = 2,
                docked = false,
                preference = SoftwareResolution.PREF_HALF,
                tightMemory = false,
            )
        assertTrue(session.halfResolution)
        assertEquals("scaled", session.resolutionMode)
        assertEquals(200, session.displayScale)
        assertEquals(1, session.guestScale)
    }

    @Test
    fun `explicit native preference keeps full resolution even in software mode or tight RAM`() {
        assertFalse(
            SoftwareResolution.shouldScaleHalf(
                GpuMode.SOFTWARE,
                scale = 2,
                docked = false,
                preference = SoftwareResolution.PREF_NATIVE,
                tightMemory = true,
            ),
        )
    }

    @Test
    fun `docked and scale-1 sessions remain native even with half preference`() {
        assertFalse(
            SoftwareResolution.shouldScaleHalf(
                GpuMode.KGSL,
                scale = 2,
                docked = true,
                preference = SoftwareResolution.PREF_HALF,
                tightMemory = true,
            ),
        )
        assertFalse(
            SoftwareResolution.shouldScaleHalf(
                GpuMode.KGSL,
                scale = 1,
                docked = false,
                preference = SoftwareResolution.PREF_HALF,
                tightMemory = true,
            ),
        )
    }

    @Test
    fun `moving between a half-resolution phone and a 1080p monitor recomputes mode, scale and guestScale both ways`() {
        val phone = DisplayInfo(0, isDefault = true, isPrivate = false, isPresentation = false, width = 1440, height = 3200, densityDpi = 480)
        val monitor = DisplayInfo(2, isDefault = false, isPrivate = false, isPresentation = true, width = 1920, height = 1080, densityDpi = 160)
        val undocked = DockState.decide(listOf(phone))
        val docked = DockState.decide(listOf(phone, monitor))

        for ((gpu, pref, tight) in listOf(
            Triple(GpuMode.KGSL, SoftwareResolution.PREF_HALF, false),
            Triple(GpuMode.SOFTWARE, SoftwareResolution.PREF_AUTO, false),
            Triple(GpuMode.KGSL, SoftwareResolution.PREF_AUTO, true),
        )) {
            val onPhone = requireNotNull(
                SoftwareResolution.forHostedDisplay(undocked, 0, "auto", gpu, pref, tight),
            )
            assertTrue(onPhone.session.halfResolution)
            assertEquals("scaled", onPhone.session.resolutionMode)
            assertEquals(200, onPhone.session.displayScale)
            assertEquals(1, onPhone.session.guestScale)

            // Confirmed move to the 1080p monitor switches back to native 100% (1920x1080, not 960x540).
            val onMonitor = requireNotNull(
                SoftwareResolution.forHostedDisplay(docked, 2, "auto", gpu, pref, tight),
            )
            assertFalse(onMonitor.session.halfResolution)
            assertEquals("native", onMonitor.session.resolutionMode)
            assertEquals(100, onMonitor.session.displayScale)
            assertEquals(1, onMonitor.session.guestScale)
            assertEquals(1920, onMonitor.display.width)

            // Rejected move (monitor attached, but X remained on display 0) keeps the phone's layout.
            val rejectedMove = requireNotNull(
                SoftwareResolution.forHostedDisplay(docked, 0, "auto", gpu, pref, tight),
            )
            assertEquals(onPhone.session, rejectedMove.session)
            assertEquals(1440, rejectedMove.display.width)

            // Undocking returns from monitor native 100% back to phone half-resolution.
            val backOnPhone = requireNotNull(
                SoftwareResolution.forHostedDisplay(undocked, 0, "auto", gpu, pref, tight),
            )
            assertEquals(onPhone.session, backOnPhone.session)
        }
    }

    @Test
    fun `mirroring display on a 3200x1971 tablet keeps built-in scale 2 instead of shrinking to scale 1`() {
        val tablet = DisplayInfo(0, isDefault = true, isPrivate = false, isPresentation = false, width = 3200, height = 1971, densityDpi = 320)
        val mirror = DisplayInfo(2, isDefault = false, isPrivate = false, isPresentation = true, width = 1920, height = 1080, densityDpi = 160, canHostTasks = false)
        val dockedMirror = DockState.decide(listOf(tablet, mirror))

        assertNull(dockedMirror.launchDisplayId)
        val hosted = requireNotNull(
            SoftwareResolution.forHostedDisplay(
                status = dockedMirror,
                hostedDisplayId = 0,
                uiScalePreference = "auto",
                gpu = GpuMode.KGSL,
                resolutionPreference = SoftwareResolution.PREF_AUTO,
                tightMemory = false,
            ),
        )
        assertFalse(hosted.status.docked)
        assertEquals(tablet, hosted.display)
        assertEquals("native", hosted.session.resolutionMode)
        assertEquals(100, hosted.session.displayScale)
        assertEquals(2, hosted.session.guestScale)
    }
}
