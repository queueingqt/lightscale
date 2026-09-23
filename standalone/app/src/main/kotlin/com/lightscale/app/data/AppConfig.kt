package com.lightscale.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One loopback port that relays to a destination on the network. */
@Serializable
data class ForwardSpec(
    val id: String,
    val name: String,
    /** host:port, as reachable from inside the network. */
    val destination: String,
    val localPort: Int,
)

@Serializable
data class AppConfig(
    val hostname: String = DEFAULT_HOSTNAME,
    /** Empty selects the standard control service. */
    val controlUrl: String = "",
    val forwards: List<ForwardSpec> = emptyList(),
    /** Whether BootReceiver should bring the VPN up on BOOT_COMPLETED. Off by default: turning
     *  this on is the user opting in, not something a fresh install decides for them. */
    val autoConnectOnBoot: Boolean = false,
) {
    companion object {
        const val DEFAULT_HOSTNAME = "lightphone"
    }
}

/**
 * The app's settings, kept only in an encrypted [SecureStore]: device names and
 * server addresses are identifying, so they get the same protection as keys.
 */
class ConfigRepository(private val store: SecureStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val state = MutableStateFlow(read())

    val config: StateFlow<AppConfig> = state.asStateFlow()

    fun update(change: (AppConfig) -> AppConfig) = synchronized(lock) {
        val next = change(state.value)
        store.put(KEY, json.encodeToString(next).toByteArray(Charsets.UTF_8))
        state.value = next
    }

    /** Forgets every setting. */
    fun reset() = synchronized(lock) {
        store.remove(KEY)
        state.value = AppConfig()
    }

    // An entry that cannot be read (for example after the device key was reset) is
    // treated as absent rather than blocking the app: settings can be re-entered.
    private fun read(): AppConfig =
        runCatching {
            store.get(KEY)?.let { json.decodeFromString<AppConfig>(it.toString(Charsets.UTF_8)) }
        }.getOrNull() ?: AppConfig()

    private companion object {
        const val KEY = "app.config"
    }
}
