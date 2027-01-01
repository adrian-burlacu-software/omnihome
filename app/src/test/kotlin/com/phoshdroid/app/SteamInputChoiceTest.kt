package com.phoshdroid.app

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SteamInputChoiceTest {
    private val id = SteamWindow.key("292030")
    private val previous = DesktopController.steamInput
    private val previousLayout = DesktopController.layout
    private val settings = mockk<SharedPreferences>()

    @BeforeEach fun reset() {
        val stored = mutableMapOf<String, Boolean>()
        val pending = mutableMapOf<String, Boolean>()
        val editor = mockk<SharedPreferences.Editor>()
        every { settings.contains(any()) } answers { firstArg<String>() in stored }
        every { settings.getBoolean(any(), any()) } answers { stored[firstArg<String>()] ?: secondArg<Boolean>() }
        every { settings.edit() } returns editor
        every { editor.putBoolean(any(), any()) } answers {
            pending[firstArg<String>()] = secondArg<Boolean>()
            editor
        }
        every { editor.apply() } answers { stored.putAll(pending) }
        DesktopController.layout = ControllerLayout.OFF
        DesktopController.restoreSteamInput(settings)
    }

    @AfterEach fun restore() {
        DesktopController.steamInput = previous
        DesktopController.layout = previousLayout
    }

    private fun offer(key: String = id, connected: Boolean = true) =
        DesktopController.offerSteamInput(key, settings) { connected }

    @Test fun `an upgrade with no stored choice asks before starting Steam with a connected pad`() {
        assertFalse(DesktopController.steamInput)
        assertFalse(offer(connected = false))
        assertFalse(offer(SteamWindow.POWDER))
        assertFalse(offer("foot.desktop"))
        assertTrue(offer())
        assertFalse(DesktopController.steamInput)
        for (layout in listOf(ControllerLayout.ARROWS, ControllerLayout.WASD)) {
            DesktopController.layout = layout
            assertFalse(offer())
        }
    }

    @Test fun `opting in reaches the first game after both selection and process restart`() {
        DesktopController.chooseSteamInput(settings, true)
        assertNotNull(SteamPad.forLaunch(id, DesktopController.steamInput))
        DesktopController.steamInput = false
        DesktopController.restoreSteamInput(settings)
        assertFalse(offer())
        assertNotNull(SteamPad.forLaunch(id, DesktopController.steamInput))
    }

    @Test fun `declining the prompt or later disabling Steam Input survives process restart`() {
        for (enabled in listOf(false, true)) {
            if (enabled) DesktopController.chooseSteamInput(settings, true)
            DesktopController.chooseSteamInput(settings, false)
            DesktopController.steamInput = true
            DesktopController.restoreSteamInput(settings)
            assertFalse(offer())
            assertNull(SteamPad.forLaunch(id, DesktopController.steamInput))
        }
    }
}
