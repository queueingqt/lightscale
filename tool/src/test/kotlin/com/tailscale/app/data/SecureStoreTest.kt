package com.tailscale.app.data

import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecureStoreTest {
    private val dir: File = Files.createTempDirectory("vault-test").toFile()
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun newStore() = SecureStore(dir, GcmBlobCipher { key })

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun roundTrips() {
        val store = newStore()
        store.put("node", "hello".toByteArray())
        assertContentEquals("hello".toByteArray(), store.get("node"))
    }

    @Test
    fun missingEntryIsNull() {
        assertNull(newStore().get("absent"))
    }

    @Test
    fun overwriteReplacesTheValue() {
        val store = newStore()
        store.put("k", "one".toByteArray())
        store.put("k", "two".toByteArray())
        assertContentEquals("two".toByteArray(), store.get("k"))
    }

    @Test
    fun secretsAreNeverWrittenInPlaintext() {
        val secret = "unit-test-secret-value-0123456789".toByteArray()
        val name = "profile-private-name"
        newStore().put(name, secret)

        val files = dir.listFiles()!!
        assertTrue(files.isNotEmpty())
        for (file in files) {
            assertFalse(contains(file.readBytes(), secret), "plaintext value found in ${file.name}")
            assertFalse(file.name.contains(name), "entry name visible in file name ${file.name}")
        }
        assertTrue(files.all { it.name.matches(Regex("[0-9a-f]{64}\\.vault")) })
    }

    @Test
    fun equalValuesEncryptDifferently() {
        val store = newStore()
        store.put("a", "same".toByteArray())
        store.put("b", "same".toByteArray())
        val blobs = dir.listFiles()!!.map { it.readBytes().toList() }
        assertEquals(2, blobs.size)
        assertFalse(blobs[0] == blobs[1])
    }

    @Test
    fun tamperingIsDetected() {
        val store = newStore()
        store.put("k", "value".toByteArray())
        val file = File(dir, store.fileName("k"))
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertFailsWith<Exception> { store.get("k") }
    }

    @Test
    fun anEntryCannotBeSwappedForAnother() {
        val store = newStore()
        store.put("a", "first".toByteArray())
        store.put("b", "second".toByteArray())
        File(dir, store.fileName("a")).copyTo(File(dir, store.fileName("b")), overwrite = true)
        assertFailsWith<Exception> { store.get("b") }
    }

    @Test
    fun wrongKeyCannotRead() {
        newStore().put("k", "value".toByteArray())
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val stranger = SecureStore(dir, GcmBlobCipher { other })
        assertFailsWith<Exception> { stranger.get("k") }
    }

    @Test
    fun removeAndClear() {
        val store = newStore()
        assertTrue(store.isEmpty())
        store.put("a", "1".toByteArray())
        store.put("b", "2".toByteArray())
        assertFalse(store.isEmpty())
        store.remove("a")
        assertNull(store.get("a"))
        assertContentEquals("2".toByteArray(), store.get("b"))
        store.clear()
        assertTrue(store.isEmpty())
        assertNull(store.get("b"))
    }

    @Test
    fun survivesReopeningWithTheSameKey() {
        newStore().put("k", "persisted".toByteArray())
        assertContentEquals("persisted".toByteArray(), newStore().get("k"))
    }

    @Test
    fun noTemporaryFilesAreLeftBehind() {
        val store = newStore()
        repeat(5) { store.put("k", "v$it".toByteArray()) }
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        for (i in 0..haystack.size - needle.size) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }
}
