package com.lightscale.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Authenticated encryption for everything this tool writes to disk. [aad] binds a
 * blob to the name it is stored under, so one entry cannot be swapped for another.
 */
interface BlobCipher {
    fun encrypt(aad: ByteArray, plaintext: ByteArray): ByteArray
    fun decrypt(aad: ByteArray, blob: ByteArray): ByteArray
}

/**
 * AES-256-GCM over whatever key [key] supplies. Output is
 * `version | iv | ciphertext+tag`, with a fresh random IV for every encryption.
 *
 * The key source is the only thing that differs between the device and the unit
 * tests, so the framing and the authentication are exercised by the tests as they
 * really run.
 */
class GcmBlobCipher(private val key: () -> SecretKey) : BlobCipher {

    override fun encrypt(aad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return byteArrayOf(FORMAT_V1) + cipher.iv + ciphertext
    }

    override fun decrypt(aad: ByteArray, blob: ByteArray): ByteArray {
        require(blob.size > HEADER_BYTES + TAG_BYTES && blob[0] == FORMAT_V1) {
            "unrecognised vault entry"
        }
        val iv = blob.copyOfRange(1, HEADER_BYTES)
        val ciphertext = blob.copyOfRange(HEADER_BYTES, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT_V1: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val TAG_BYTES = TAG_BITS / 8
        const val HEADER_BYTES = 1 + IV_BYTES
    }
}

private const val KEYSTORE_PROVIDER = "AndroidKeyStore"

private const val DEFAULT_ALIAS = "tailscale_vault_key"

/** A [BlobCipher] whose key is generated in, and never leaves, the Android Keystore. */
fun keystoreBlobCipher(alias: String = DEFAULT_ALIAS): BlobCipher =
    GcmBlobCipher { keystoreKey(alias) }

/**
 * Destroys the Keystore key. Anything still on disk that was encrypted with it,
 * including copies the filesystem has not overwritten, becomes unreadable. The
 * next use creates a new key.
 */
fun deleteKeystoreKey(alias: String = DEFAULT_ALIAS) {
    val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
}

private fun keystoreKey(alias: String): SecretKey {
    val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
    (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }

    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
    generator.init(
        KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build(),
    )
    return generator.generateKey()
}
