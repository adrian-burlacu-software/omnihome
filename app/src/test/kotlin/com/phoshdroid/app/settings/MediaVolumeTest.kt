package com.phoshdroid.app.settings

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MediaVolumeTest {
    @Test fun `volume steps round trip through the desktop percentage`() {
        for (maximum in listOf(15, 25, 100)) {
            for (index in 0..maximum) {
                val percent = MediaVolume.percent(index, maximum)!!
                assertEquals(index, MediaVolume.index(percent, 0, maximum))
            }
        }
    }

    @Test fun `platform limits are respected and unreadable volume is unknown`() {
        assertEquals(1, MediaVolume.index(0, 1, 15))
        assertEquals(15, MediaVolume.index(100, 1, 15))
        assertNull(MediaVolume.percent(0, 0))
        assertNull(MediaVolume.percent(-1, 15))
        assertNull(MediaVolume.percent(16, 15))
    }

    @Test fun `only bounded canonical media requests enter the mailbox`() {
        for (n in 0..100) assertEquals("media-volume:$n", AndroidControlRequests.parse("media-volume:$n\n"))
        for (action in listOf("media-mute", "media-unmute")) assertEquals(action, AndroidControlRequests.parse(action))
        for (bad in listOf("media-volume:-1", "media-volume:101", "media-volume:5.5", "media-volume:05", "media-volume:1\nsettings", "media-volume:99999999999999", "media-toggle")) {
            assertNull(AndroidControlRequests.parse(bad))
        }
    }
}
