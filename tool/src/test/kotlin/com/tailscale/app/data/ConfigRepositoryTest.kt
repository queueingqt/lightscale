package com.tailscale.app.data

import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfigRepositoryTest {
    private val dir: File = Files.createTempDirectory("config-test").toFile()
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun store() = SecureStore(dir, GcmBlobCipher { key })

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun startsWithDefaults() {
        val config = ConfigRepository(store()).config.value
        assertEquals(AppConfig.DEFAULT_HOSTNAME, config.hostname)
        assertEquals("", config.controlUrl)
        assertTrue(config.forwards.isEmpty())
    }

    @Test
    fun updatesPersistAcrossInstances() {
        val forward = ForwardSpec("f1", "Music", "media-server:4533", 4533)
        ConfigRepository(store()).update {
            it.copy(hostname = "handset", controlUrl = "https://control.example", forwards = listOf(forward))
        }
        val reloaded = ConfigRepository(store()).config.value
        assertEquals("handset", reloaded.hostname)
        assertEquals("https://control.example", reloaded.controlUrl)
        assertEquals(listOf(forward), reloaded.forwards)
    }

    @Test
    fun settingsAreNotStoredInPlaintext() {
        ConfigRepository(store()).update {
            it.copy(controlUrl = "https://private-control.example", hostname = "private-handset")
        }
        for (file in dir.listFiles()!!) {
            val text = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(text.contains("private-control"), "server address visible on disk")
            assertFalse(text.contains("private-handset"), "device name visible on disk")
        }
    }

    @Test
    fun resetForgetsEverything() {
        val repo = ConfigRepository(store())
        repo.update { it.copy(hostname = "handset") }
        repo.reset()
        assertEquals(AppConfig(), repo.config.value)
        assertEquals(AppConfig(), ConfigRepository(store()).config.value)
    }

    @Test
    fun anUnreadableEntryFallsBackToDefaults() {
        ConfigRepository(store()).update { it.copy(hostname = "handset") }
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val unreadable = ConfigRepository(SecureStore(dir, GcmBlobCipher { otherKey }))
        assertEquals(AppConfig(), unreadable.config.value)
    }
}
