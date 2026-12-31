package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HomeWindowActivityTest {
    @Test fun `Show Steam only offers the private display during a Steam launch or handoff`() {
        val game = SteamWindow.key("292030")
        assertFalse(canShowSteam(game, null))
        for (phase in SteamWindow.Phase.entries) {
            assertFalse(canShowSteam("omacalc.desktop", phase))
            assertFalse(canShowSteam(SteamWindow.POWDER, phase))
            assertFalse(canShowSteam("steam:0", phase))
            assertEquals(phase in setOf(SteamWindow.Phase.WAITING, SteamWindow.Phase.TRANSITION,
                SteamWindow.Phase.COMPAT, SteamWindow.Phase.PROFILE, SteamWindow.Phase.STANDARD, SteamWindow.Phase.OPTION),
                canShowSteam(game, phase))
        }
    }

    @Test fun `interactive Foot entries open the keyboard automatically while display-only ones wait for a tap`() {
        assertTrue(autoShowsTerminalKeyboard("foot.desktop"))
        assertTrue(autoShowsTerminalKeyboard("nvim.desktop"))
        for (id in listOf("btop.desktop", "lstopo.desktop", "Disk Usage.desktop", "Docker.desktop", "omacalc.desktop")) {
            assertFalse(autoShowsTerminalKeyboard(id), id)
        }
    }
}
