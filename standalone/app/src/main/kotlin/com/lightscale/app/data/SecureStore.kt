package com.lightscale.app.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Named binary entries on disk, every one encrypted with [cipher].
 *
 * Nothing about an entry is readable without the key: the contents are
 * authenticated ciphertext, and the file is named by a hash of the entry's name so
 * the names of stored items are not visible either. Each entry is bound to its own
 * name, so copying one file over another is detected rather than accepted.
 * Writes are atomic: an entry is either the old value or the new one.
 */
class SecureStore(private val dir: File, private val cipher: BlobCipher) {
    private val lock = Any()

    init {
        dir.mkdirs()
    }

    /** The decrypted entry, or null if there is none. Throws if it cannot be authenticated. */
    fun get(name: String): ByteArray? = synchronized(lock) {
        val file = fileFor(name)
        if (!file.isFile) null else cipher.decrypt(aad(name), file.readBytes())
    }

    fun put(name: String, value: ByteArray) = synchronized(lock) {
        val blob = cipher.encrypt(aad(name), value)
        dir.mkdirs()
        val temp = File(dir, fileName(name) + TEMP_SUFFIX)
        FileOutputStream(temp).use { out ->
            out.write(blob)
            out.fd.sync()
        }
        Files.move(
            temp.toPath(),
            fileFor(name).toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        Unit
    }

    fun remove(name: String) = synchronized(lock) {
        fileFor(name).delete()
        Unit
    }

    /** Deletes every entry. */
    fun clear() = synchronized(lock) {
        dir.listFiles()?.forEach { it.delete() }
        Unit
    }

    fun isEmpty(): Boolean = synchronized(lock) {
        dir.listFiles { file -> file.name.endsWith(ENTRY_SUFFIX) }.isNullOrEmpty()
    }

    internal fun fileName(name: String): String = sha256Hex(name) + ENTRY_SUFFIX

    private fun fileFor(name: String) = File(dir, fileName(name))

    private fun aad(name: String) = name.toByteArray(Charsets.UTF_8)

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val ENTRY_SUFFIX = ".vault"
        const val TEMP_SUFFIX = ".tmp"
    }
}
