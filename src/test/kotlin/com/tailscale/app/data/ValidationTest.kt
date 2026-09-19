package com.tailscale.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ValidationTest {

    @Test
    fun hostnames() {
        listOf("phone", "light-phone", "a", "a1", "0abc", "x".repeat(63)).forEach {
            assertNull(Validation.hostname(it), it)
        }
        listOf("", "Phone", "-phone", "phone-", "a.b", "a b", "x".repeat(64), "under_score").forEach {
            assertNotNull(Validation.hostname(it), it)
        }
    }

    @Test
    fun controlUrls() {
        listOf("", "https://control.example", "http://control.example:8080", "https://control.example/path")
            .forEach { assertNull(Validation.controlUrl(it), it) }
        listOf("control.example", "ftp://control.example", "https://", "not a url", "https:///x")
            .forEach { assertNotNull(Validation.controlUrl(it), it) }
    }

    @Test
    fun authKeys() {
        listOf(
            "unit-test-key-abcdefgh1234-placeholder",
            "0123456789abcdef0123456789abcdef0123456789abcdef", // hex pre-auth key
            "  unit-test-key-abcdefgh1234-placeholder  ",
        ).forEach { assertNull(Validation.authKey(it), it) }
        listOf("", "short", "has space inside12345", "bad/char/1234567", "x".repeat(257))
            .forEach { assertNotNull(Validation.authKey(it), it) }
    }

    @Test
    fun forwardNames() {
        assertNull(Validation.forwardName("Music"))
        assertNotNull(Validation.forwardName(""))
        assertNotNull(Validation.forwardName("   "))
        assertNotNull(Validation.forwardName("x".repeat(33)))
    }

    @Test
    fun destinations() {
        assertEquals("media-server" to 4533, Validation.splitDestination("media-server:4533"))
        assertEquals("100.64.0.7" to 80, Validation.splitDestination(" 100.64.0.7:80 "))
        assertEquals("[fd7a::1]" to 443, Validation.splitDestination("[fd7a::1]:443"))
        listOf("", "host", ":80", "host:", "host:0", "host:65536", "host:abc", "ho st:80", "a/b:80")
            .forEach {
                assertNull(Validation.splitDestination(it), it)
                assertNotNull(Validation.destination(it), it)
            }
        assertNull(Validation.destination("media-server:4533"))
    }

    @Test
    fun localPorts() {
        listOf("1024", "4533", "65535", " 8080 ").forEach { assertNull(Validation.localPort(it), it) }
        listOf("", "80", "1023", "65536", "abc", "-1", "12.5").forEach {
            assertNotNull(Validation.localPort(it), it)
        }
    }
}
