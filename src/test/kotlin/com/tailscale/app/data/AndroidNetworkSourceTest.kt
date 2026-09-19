package com.tailscale.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AndroidNetworkSourceTest {
    private fun iface(
        name: String,
        up: Boolean = true,
        loopback: Boolean = false,
        pointToPoint: Boolean = false,
        vararg addrs: String,
    ) = NetInterface(name, 1, 1500, up, loopback, pointToPoint, true, addrs.toList())

    @Test
    fun prefersWifiWithAUsableAddress() {
        val list = listOf(
            iface("lo", loopback = true, addrs = arrayOf("127.0.0.1/8")),
            iface("rmnet_data0", addrs = arrayOf("10.20.30.40/30")),
            iface("wlan0", addrs = arrayOf("fe80::1/64", "192.0.2.5/24")),
        )
        assertEquals("wlan0", chooseDefaultInterface(list))
    }

    @Test
    fun aTunnelIsNeverTheDefaultRoute() {
        val list = listOf(
            iface("tun0", pointToPoint = true, addrs = arrayOf("100.64.0.2/32")),
            iface("wlan0", addrs = arrayOf("192.0.2.5/24")),
        )
        assertEquals("wlan0", chooseDefaultInterface(list))
        assertEquals("", chooseDefaultInterface(list.take(1)))
    }

    @Test
    fun fallsBackToAnyUsableInterfaceAndToNothing() {
        assertEquals(
            "rmnet_data0",
            chooseDefaultInterface(listOf(iface("rmnet_data0", addrs = arrayOf("2001:db8::5/64")))),
        )
        assertEquals("", chooseDefaultInterface(emptyList()))
    }

    @Test
    fun linkLocalDownAndLoopbackAddressesDoNotCount() {
        val list = listOf(
            iface("a", addrs = arrayOf("169.254.10.1/16", "fe80::1/64")),
            iface("b", up = false, addrs = arrayOf("192.0.2.5/24")),
            iface("lo", loopback = true, addrs = arrayOf("127.0.0.1/8", "::1/128")),
        )
        assertEquals("", chooseDefaultInterface(list))
    }

    @Test
    fun theJsonUsesTheKeysTheEngineReads() {
        val text = Json.encodeToString(
            NetSnapshot("wlan0", listOf(iface("wlan0", pointToPoint = false, addrs = arrayOf("192.0.2.5/24")))),
        )
        for (key in listOf("default", "interfaces", "name", "index", "mtu", "up", "loopback", "pointToPoint", "multicast", "addrs")) {
            assertTrue("\"$key\":" in text, "missing key $key in $text")
        }
    }

    @Test
    fun theRealLookupProducesAUsableSnapshotOnThisMachine() {
        val text = AndroidNetworkSource().interfaces()
        val snapshot = Json.decodeFromString<NetSnapshot>(text)
        assertTrue(snapshot.interfaces.isNotEmpty(), "no interfaces found")
        assertEquals(1, snapshot.interfaces.count { it.loopback }, "expected exactly one loopback interface")
        assertTrue(snapshot.interfaces.all { it.name.isNotEmpty() })
        assertTrue(
            snapshot.interfaces.flatMap { it.addrs }.none { '%' in it },
            "a zone suffix leaked into an address",
        )
    }
}
