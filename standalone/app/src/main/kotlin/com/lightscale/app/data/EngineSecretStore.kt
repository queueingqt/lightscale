package com.lightscale.app.data

import tsengine.SecretStore

/**
 * The engine's only persistence path. Everything the node needs to remember,
 * including its private keys, lands in [store] and therefore on disk only as
 * ciphertext.
 */
class EngineSecretStore(private val store: SecureStore) : SecretStore {

    /** An empty result tells the engine there is nothing stored under [key]. */
    override fun load(key: String): ByteArray = store.get(key) ?: ByteArray(0)

    /** An empty or null value deletes the entry. */
    override fun save(key: String, value: ByteArray?) {
        if (value == null || value.isEmpty()) store.remove(key) else store.put(key, value)
    }
}
