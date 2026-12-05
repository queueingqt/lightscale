package com.lightscale.app

import com.lightscale.app.data.ConfigRepository
import com.lightscale.app.data.SecureStore
import com.lightscale.app.data.TailnetController
import com.lightscale.app.data.deleteKeystoreKey
import com.lightscale.app.data.keystoreBlobCipher
import com.lightscale.app.lightcompat.SealedLightContext
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File

/**
 * Process-wide wiring. Built once, from whichever screen asks first; the initial
 * screen asks as it is created so the graph exists from launch.
 *
 * Identical in shape to the Light SDK tool's own Graph (../../../../../tool/src/.../Graph.kt) —
 * only SealedLightContext's origin differs (com.lightscale.app.lightcompat, not
 * com.thelightphone.sdk; see lightcompat/LightActivity.kt's doc). nodeVault is also exposed
 * directly here, which the original does not need to: BootReceiver has to check whether a
 * node is signed in before starting the VPN service on boot, with no screen involved to ask
 * TailnetController through.
 */
object Graph {
    class Instance(
        val controller: TailnetController,
        val config: ConfigRepository,
        val nodeVault: SecureStore,
    )

    @Volatile
    private var instance: Instance? = null

    fun from(context: SealedLightContext): Instance =
        instance ?: synchronized(this) {
            instance ?: build(context).also { instance = it }
        }

    private fun build(context: SealedLightContext): Instance {
        val files = context.filesDir
        val cipher = keystoreBlobCipher()
        // Two separate vaults under one key: what the node persists, and what the
        // user configures. Whether a node exists is simply whether the first is empty.
        val nodeVault = SecureStore(File(files, "vault/node"), cipher)
        val settingsVault = SecureStore(File(files, "vault/settings"), cipher)
        val config = ConfigRepository(settingsVault)
        val controller = TailnetController(
            nodeVault = nodeVault,
            configRepo = config,
            scratchDir = File(files, "engine-scratch"),
            destroyVaultKey = { deleteKeystoreKey() },
            dnsServers = { underlyingDnsServers(context.androidContext) },
        )
        return Instance(controller, config, nodeVault)
    }
}

/**
 * The DNS servers of the networks the device is really on, leaving out any VPN's own (this
 * app's included, whose resolver is the node itself). The validated, default network comes first.
 */
internal fun underlyingDnsServers(context: Context): List<String> {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
    val active = cm.activeNetwork
    return cm.allNetworks
        .filter { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@filter false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
        .sortedByDescending { it == active }
        .flatMap { cm.getLinkProperties(it)?.dnsServers.orEmpty() }
        .mapNotNull { it.hostAddress?.substringBefore('%') }
        .distinct()
}
