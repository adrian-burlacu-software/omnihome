package com.phoshdroid.app.settings

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class AndroidSnapshotTest {
    @TempDir lateinit var directory: File

    @Test fun `a link at the temporary name cannot redirect the snapshot write`() {
        val victim = File(directory, "victim").also { it.writeText("prefs") }
        Files.createSymbolicLink(File(directory, "state.json.new").toPath(), victim.toPath())
        assertTrue(writeSnapshot(directory, "state.json", """{"schema":2}"""))
        assertEquals("prefs", victim.readText())
        assertEquals("""{"schema":2}""", File(directory, "state.json").readText())
    }

    @Test fun `a bridge directory that is a link is refused`() {
        val real = File(directory, "real").also { it.mkdirs() }
        val link = File(directory, "omdroid-android")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        assertFalse(usableDirectory(link))
        val fresh = File(directory, "fresh")
        assertTrue(usableDirectory(fresh))
        assertTrue(fresh.isDirectory)
    }

    @Test fun `a changed reading rewrites the snapshot at once`() {
        val state = AndroidState()
        assertTrue(state.observe(mapOf("wifiEnabled" to true), 1_000))
        assertFalse(state.observe(mapOf("wifiEnabled" to true), 1_100))
        assertTrue(state.observe(mapOf("wifiEnabled" to false), 1_200))
        assertTrue(state.json(1_200).contains("\"wifiEnabled\":false"))
    }

    @Test fun `a settled reading is written once per refresh window, not once per observation`() {
        val state = AndroidState()
        val values = mapOf("wifiEnabled" to true, "batteryPercent" to 76)
        assertTrue(state.observe(values, 10_000))
        // Nothing changed: the next seven seconds of observations write nothing.
        for (at in 10_001L..10_499L) assertFalse(state.observe(values, at))
        assertFalse(state.observe(values, 10_000 + AndroidState.REFRESH_MS - 1))
        // At the refresh window the reading is re-confirmed, so the guest never expires it.
        assertTrue(state.observe(values, 10_000 + AndroidState.REFRESH_MS))
    }

    @Test fun `periodic refresh keeps a between-tick connection change fresh until the next tick`() {
        val state = AndroidState()
        state.observe(mapOf("wifiEnabled" to true, "wifiConnected" to false), 0)
        val connected = mapOf("wifiEnabled" to true, "wifiConnected" to true)
        state.observe(connected, 4_000)
        // Without refreshing all fields, the 8s tick skips wifiConnected because it is
        // only 4s old. It then expires at 14s, before the next tick at 16s.
        val tick = AndroidState.REFRESH_MS
        assertTrue(state.observe(connected, tick, refreshAll = true))
        val json = state.json(tick)
        val observed = Regex("\\\"wifiConnected\\\":(\\d+)").find(json)!!.groupValues[1].toLong()
        assertTrue(2 * tick - 1 - observed < AndroidState.FIELD_TTL_MS)
        assertFalse(state.observe(connected, tick + 1))
        assertTrue(state.observe(connected, 2 * tick, refreshAll = true))
    }

    @Test fun `every field carries the time it was observed`() {
        val state = AndroidState()
        state.observe(mapOf("wifiEnabled" to true), 5_000)
        state.observe(mapOf("wifiEnabled" to true, "powerSave" to false), 6_000)
        val json = state.json(6_500)
        assertTrue(json.startsWith("""{"schema":2,"timestamp":6500,"observed":{"""))
        assertTrue(json.contains("\"wifiEnabled\":5000"))
        assertTrue(json.contains("\"powerSave\":6000"))
        assertTrue(json.contains("\"wifiEnabled\":true"))
        assertTrue(json.contains("\"powerSave\":false"))
    }

    @Test fun `a failed read is published as null, never as false`() {
        val state = AndroidState()
        state.observe(mapOf("bluetoothEnabled" to null, "batteryPercent" to 76), 1_000)
        assertEquals("""{"schema":2,"timestamp":1000,"observed":{"bluetoothEnabled":1000,"batteryPercent":1000},"bluetoothEnabled":null,"batteryPercent":76}""", state.json(1_000))
    }

    @Test fun `connectivity is unknown until the network callback has reported`() {
        // Before the callback's first report, "no networks known" is not "not connected".
        assertNull(wifiConnected(known = false, transports = emptyList()))
        assertEquals(false, wifiConnected(known = true, transports = emptyList()))
        assertEquals(false, wifiConnected(known = true, transports = listOf(false)))
        assertEquals(true, wifiConnected(known = true, transports = listOf(false, true)))
    }

    @Test fun `network strings cannot break the snapshot JSON`() {
        val state = AndroidState()
        state.observe(mapOf("wifiDns" to "a\"b\\c\n\t\u0001"), 1_000)
        val json = state.json(1_000)
        assertTrue(json.contains("\"wifiDns\":\"a\\\"b\\\\c\\n\\t\\u0001\""))
        assertFalse(json.contains('\n'))
        assertFalse(json.contains('\u0001'))
    }

    @Test fun `network strings are bounded and an unavailable link clears previous details`() {
        val state = AndroidState()
        state.observe(mapOf("wifiAddress" to "a".repeat(300)), 1_000)
        assertTrue(state.json(1_000).contains("\"wifiAddress\":\"${"a".repeat(256)}\""))
        assertTrue(state.observe(mapOf("wifiAddress" to null), 1_100))
        assertTrue(state.json(1_100).contains("\"wifiAddress\":null"))
    }
}
