package com.tailscale.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import tsengine.Config
import tsengine.Engine
import tsengine.Listener
import tsengine.Tsengine
import java.io.File

enum class Phase {
    /** Never signed in, or signed out. Nothing is running. */
    SignedOut,

    /** Signed in before, but the node is not running right now. */
    Stopped,
    Starting,

    /** Waiting for the user to sign in. */
    NeedsLogin,

    /** Signed in, waiting for an administrator to approve this device. */
    NeedsApproval,
    Connecting,
    Connected,
    Error,
}

data class TailnetUi(
    val phase: Phase,
    /** A message for the user; set for [Phase.Error]. */
    val detail: String = "",
    /** The address to sign in at from another device, while one is pending. */
    val authUrl: String? = null,
    /** True when this device holds a registered node. */
    val hasNode: Boolean = false,
)

data class Snapshot(
    val name: String,
    val address: String,
    val tailnet: String,
    val peers: Int,
    val peersOnline: Int,
)

@Serializable
data class Peer(val name: String, val ip: String, val online: Boolean, val os: String = "")

data class ForwardStatus(val listeningPort: Int? = null, val error: String? = null)

/**
 * Owns the tailnet node for the life of the process.
 *
 * Screens come and go and each gets a fresh view model, so everything that has to
 * outlive a screen lives here. Nothing sensitive is kept beyond the call that
 * needs it: an auth key is handed to the engine and dropped, and everything the
 * node persists goes through [nodeVault], which is encrypted.
 */
class TailnetController(
    private val nodeVault: SecureStore,
    private val configRepo: ConfigRepository,
    private val scratchDir: File,
    private val destroyVaultKey: () -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    // Runs the clean-up for a rejected sign-in: engine callbacks may not call back
    // into the engine, so they hand the work to this scope instead.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var running = false

    // True from the start of a first sign-in with a key until it connects. A key the
    // network rejects is reported after the engine has already started, so this is
    // what lets that failure be cleaned up like any other failed first sign-in.
    @Volatile
    private var freshKeyAttempt = false

    // Only read or written with [mutex] held.
    private var pendingFresh = false
    private val applied = mutableMapOf<String, ForwardSpec>()

    private val _ui = MutableStateFlow(idleUi())
    val ui: StateFlow<TailnetUi> = _ui.asStateFlow()

    private val _forwards = MutableStateFlow<Map<String, ForwardStatus>>(emptyMap())
    val forwards: StateFlow<Map<String, ForwardStatus>> = _forwards.asStateFlow()

    private val listener = object : Listener {
        override fun onState(state: String, detail: String) {
            _ui.update { current ->
                val phase = when (state) {
                    Tsengine.StateStarting -> Phase.Starting
                    Tsengine.StateNeedsLogin -> Phase.NeedsLogin
                    Tsengine.StateNeedsApproval -> Phase.NeedsApproval
                    Tsengine.StateConnecting -> Phase.Connecting
                    Tsengine.StateConnected -> Phase.Connected
                    Tsengine.StateError -> Phase.Error
                    else -> idlePhase()
                }
                val pending = when (phase) {
                    Phase.NeedsLogin, Phase.Starting, Phase.Connecting, Phase.NeedsApproval -> current.authUrl
                    else -> null
                }
                TailnetUi(phase, if (phase == Phase.Error) detail else "", pending, hasNode())
            }
            when (state) {
                Tsengine.StateConnected -> freshKeyAttempt = false
                Tsengine.StateError -> if (freshKeyAttempt) abandonFreshKeySignIn(detail)
            }
        }

        override fun onAuthURL(url: String) {
            _ui.update { it.copy(authUrl = url) }
        }
    }

    private val engine: Engine by lazy {
        Engine(EngineSecretStore(nodeVault), listener).also { it.setNetworkSource(AndroidNetworkSource()) }
    }

    private fun hasNode() = !nodeVault.isEmpty()
    private fun idlePhase() = if (hasNode()) Phase.Stopped else Phase.SignedOut
    private fun idleUi() = TailnetUi(idlePhase(), hasNode = hasNode())

    // --- Signing in ------------------------------------------------------------

    /**
     * Signs in with an auth key, entered or scanned in the app. Returns a message
     * if the key was rejected before anything started; problems the network reports
     * afterwards arrive through [ui].
     */
    suspend fun signInWithKey(key: String): String? {
        Validation.authKey(key)?.let { return it }
        return mutex.withLock {
            pendingFresh = !hasNode()
            freshKeyAttempt = pendingFresh
            val problem = startLocked(key.trim())
            if (problem != null) freshKeyAttempt = false
            problem
        }
    }

    /**
     * Undoes a first sign-in whose key the network rejected: stops the engine and
     * erases the node state it had already begun to write, so the user is back at the
     * sign-in choices with the reason shown and nothing left on the phone.
     */
    private fun abandonFreshKeySignIn(reason: String) {
        scope.launch {
            mutex.withLock {
                // Rejections repeat; only the first one has anything left to undo.
                if (!freshKeyAttempt) return@withLock
                freshKeyAttempt = false
                stopLocked()
                nodeVault.clear()
                _ui.value = TailnetUi(Phase.Error, reason.ifEmpty { "Sign-in failed." }, null, hasNode = false)
            }
        }
    }

    /**
     * Starts a sign-in that is completed on another device. The address to use
     * arrives through [ui] as [TailnetUi.authUrl].
     */
    suspend fun beginOtherDeviceSignIn(): String? = mutex.withLock {
        pendingFresh = !hasNode()
        startLocked(null)
    }

    /** Abandons a sign-in that has not completed, leaving nothing behind. */
    suspend fun cancelSignIn() = mutex.withLock {
        if (_ui.value.phase == Phase.Connected) return@withLock
        stopLocked()
        if (pendingFresh) nodeVault.clear()
        _ui.value = idleUi()
    }

    /** Reconnects a device that has signed in before. Does nothing otherwise. */
    suspend fun resumeIfNeeded() = mutex.withLock {
        if (!running && hasNode()) {
            pendingFresh = false
            startLocked(null)
        }
    }

    /** Restarts the node from its stored state, for recovering from an error. */
    suspend fun retry(): String? = mutex.withLock {
        pendingFresh = !hasNode()
        startLocked(null)
    }

    private suspend fun startLocked(authKey: String?): String? = withContext(Dispatchers.IO) {
        if (running) runCatching { engine.stop() }
        running = false
        applied.clear()
        _forwards.value = emptyMap()

        val settings = configRepo.config.value
        val config = Config().apply {
            setDir(scratchDir.absolutePath)
            setHostname(settings.hostname)
            setControlURL(settings.controlUrl)
            setAuthKey(authKey.orEmpty())
        }
        try {
            engine.start(config)
            running = true
            reconcileForwardsLocked()
            null
        } catch (e: Exception) {
            if (pendingFresh) nodeVault.clear()
            _ui.value = TailnetUi(Phase.Error, e.message ?: "Could not start.", null, hasNode())
            e.message ?: "Could not start."
        }
    }

    private suspend fun stopLocked() = withContext(Dispatchers.IO) {
        freshKeyAttempt = false
        if (running) runCatching { engine.stop() }
        running = false
        applied.clear()
        _forwards.value = emptyMap()
    }

    /** Disconnects without signing out. */
    suspend fun disconnect() = mutex.withLock {
        stopLocked()
        _ui.value = idleUi()
    }

    /**
     * Removes this device from the network and erases everything held on this
     * phone: node keys, settings and the encryption key itself. Returns a notice
     * for the user if the network could not be told.
     */
    suspend fun signOut(): String? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val couldNotDeregister = when {
                running -> runCatching { engine.logout() }.isFailure
                else -> hasNode()
            }
            freshKeyAttempt = false
            if (running) runCatching { engine.stop() }
            running = false
            applied.clear()
            _forwards.value = emptyMap()
            nodeVault.clear()
            configRepo.reset()
            destroyVaultKey()
            _ui.value = TailnetUi(Phase.SignedOut)
            if (couldNotDeregister) {
                "Signed out here. Remove this device in your admin console to finish."
            } else {
                null
            }
        }
    }

    // --- Forwards --------------------------------------------------------------

    suspend fun saveForward(spec: ForwardSpec) {
        configRepo.update { config ->
            val others = config.forwards.filterNot { it.id == spec.id }
            config.copy(forwards = (others + spec).sortedBy { it.name.lowercase() })
        }
        applyForwards()
    }

    suspend fun deleteForward(id: String) {
        configRepo.update { config -> config.copy(forwards = config.forwards.filterNot { it.id == id }) }
        applyForwards()
    }

    private suspend fun applyForwards() = mutex.withLock {
        withContext(Dispatchers.IO) { reconcileForwardsLocked() }
    }

    /** Makes the running forwards match the configured ones. Needs [mutex] held. */
    private fun reconcileForwardsLocked() {
        if (!running) return
        val desired = configRepo.config.value.forwards.associateBy { it.id }
        for ((id, spec) in applied.toMap()) {
            if (desired[id] != spec) {
                runCatching { engine.unforward(id) }
                applied.remove(id)
            }
        }
        val statuses = _forwards.value.toMutableMap()
        statuses.keys.retainAll(desired.keys)
        for ((id, spec) in desired) {
            if (applied[id] == spec) continue
            try {
                val port = engine.forward(id, spec.destination, spec.localPort.toLong())
                applied[id] = spec
                statuses[id] = ForwardStatus(listeningPort = port.toInt())
            } catch (e: Exception) {
                statuses[id] = ForwardStatus(error = e.message ?: "Could not listen.")
            }
        }
        _forwards.value = statuses
    }

    // --- Looking around --------------------------------------------------------

    suspend fun snapshot(): Snapshot? = withContext(Dispatchers.IO) {
        if (!running) return@withContext null
        runCatching { engine.status() }.getOrNull()?.let { s ->
            Snapshot(
                name = s.getName(),
                address = s.getIPv4(),
                tailnet = s.getTailnet(),
                peers = s.getPeers().toInt(),
                peersOnline = s.getPeersOnline().toInt(),
            )
        }
    }

    suspend fun peers(): List<Peer>? = withContext(Dispatchers.IO) {
        if (!running) return@withContext null
        runCatching {
            json.decodeFromString(ListSerializer(Peer.serializer()), engine.peersJSON())
        }.getOrNull()
    }

    /** Opens and closes a connection to [destination] across the network, returning how long it took. */
    suspend fun reach(destination: String): Result<Long> = withContext(Dispatchers.IO) {
        if (!running) return@withContext Result.failure(IllegalStateException("Not connected."))
        runCatching { engine.reach(destination, REACH_TIMEOUT_MILLIS) }
    }

    private companion object {
        const val REACH_TIMEOUT_MILLIS = 5_000L
    }
}
