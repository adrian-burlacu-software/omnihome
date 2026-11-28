package com.phoshdroid.app.settings

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BluetoothDeviceModelTest {
    @Test fun `pair requests require an opaque device identity`() {
        assertTrue(BluetoothDeviceModel.validAction("pair", "a".repeat(32)))
        for (id in listOf("", "01:23:45:67:89:AB", "a".repeat(33), "../device", "a".repeat(31) + ";"))
            assertFalse(BluetoothDeviceModel.validAction("pair", id))
        assertFalse(BluetoothDeviceModel.validAction("connect", "a".repeat(32)))
        assertFalse(BluetoothDeviceModel.validAction("manage", "a".repeat(32)))
        assertTrue(BluetoothDeviceModel.validAction("manage", ""))
    }
    @Test fun `names are bounded literal text without controls or direction overrides`() {
        assertEquals("<b>Keyboard</b>", BluetoothDeviceModel.displayName(" <b>Keyboard</b> "))
        assertEquals("Keyboard", BluetoothDeviceModel.displayName("Key\n\u202eboard"))
        assertEquals("", BluetoothDeviceModel.displayName(null))
        assertEquals(128, BluetoothDeviceModel.displayName("a".repeat(1000)).length)
    }
    @Test fun `old and future discoveries cannot be paired`() {
        assertTrue(BluetoothDeviceModel.fresh(1000, 2000))
        assertFalse(BluetoothDeviceModel.fresh(3000, 2000))
        assertFalse(BluetoothDeviceModel.fresh(1000, 121001))
    }
}
