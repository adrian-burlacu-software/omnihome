package com.phoshdroid.app.settings

import java.net.InetAddress
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NetworkAddressOrderTest {
    private fun address(literal: String): InetAddress = InetAddress.getByName(literal)

    @Test fun `IPv4 sorts by unsigned octets instead of text`() {
        val expected = listOf("192.0.2.2", "192.0.2.10", "192.0.2.128", "192.0.2.254").map(::address)
        assertEquals(expected, expected.reversed().sortedWith(NetworkAddressOrder))
    }

    @Test fun `IPv6 compares the whole address including its lowest bits`() {
        val expected = listOf("2001:db8::f", "2001:db8::10", "2001:db8::100", "2001:db8:1::").map(::address)
        assertEquals(expected, expected.reversed().sortedWith(NetworkAddressOrder))
    }

    @Test fun `compressed expanded and embedded IPv4 forms compare by their bytes`() {
        assertEquals(0, NetworkAddressOrder.compare(address("2001:db8::a"), address("2001:0db8:0:0:0:0:0:000a")))
        assertTrue(NetworkAddressOrder.compare(address("64:ff9b::192.0.2.2"), address("64:ff9b::192.0.2.10")) < 0)
        assertTrue(NetworkAddressOrder.compare(address("2001:db8::7fff"), address("2001:db8::8000")) < 0)
    }

    @Test fun `mixed DNS lists put IPv4 before IPv6 and sort each family`() {
        val input = listOf("2001:db8::2", "192.0.2.10", "2001:db8::1", "192.0.2.2").map(::address)
        val expected = listOf("192.0.2.2", "192.0.2.10", "2001:db8::1", "2001:db8::2").map(::address)
        assertEquals(expected, input.sortedWith(NetworkAddressOrder))
        assertTrue(NetworkAddressOrder.compare(address("255.255.255.255"), address("::1")) < 0)
    }
}
