package com.lightscale.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tsengine.NetworkSource
import java.net.NetworkInterface
import java.util.Collections

@Serializable
data class NetInterface(
    val name: String,
    val index: Int,
    val mtu: Int,
    val up: Boolean,
    val loopback: Boolean,
    val pointToPoint: Boolean,
    val multicast: Boolean,
    /** Each address as `ip/prefix`, with no zone suffix. */
    val addrs: List<String>,
)

@Serializable
data class NetSnapshot(
    /** The interface most likely to carry the default route, or empty. */
    @SerialName("default") val defaultInterface: String,
    val interfaces: List<NetInterface>,
    /** The device's own DNS servers, never the VPN's, for names the tailnet cannot answer. */
    val dns: List<String> = emptyList(),
)

/**
 * The network interfaces the engine sees. Android no longer lets an app list them
 * through the routing socket the engine's runtime uses, so the node library cannot
 * start without being told. Java's own interface lookup still works, and this hands
 * its answer over.
 */
class AndroidNetworkSource(
    private val dnsServers: () -> List<String> = { emptyList() },
) : NetworkSource {
    private val json = Json

    override fun interfaces(): String = json.encodeToString(snapshot())

    internal fun snapshot(): NetSnapshot {
        val found = NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
        val list = found.map { ni ->
            NetInterface(
                name = ni.name,
                index = ni.index,
                mtu = ni.mtu,
                up = ni.isUp,
                loopback = ni.isLoopback,
                pointToPoint = ni.isPointToPoint,
                multicast = ni.supportsMulticast(),
                addrs = ni.interfaceAddresses.mapNotNull { ia ->
                    val host = ia.address?.hostAddress ?: return@mapNotNull null
                    "${host.substringBefore('%')}/${ia.networkPrefixLength}"
                },
            )
        }
        return NetSnapshot(chooseDefaultInterface(list), list, dnsServers())
    }
}

/**
 * The interface most likely to carry the default route: up, not loopback, not a
 * tunnel (a VPN's interface is point to point), and holding a usable address.
 * Wi-Fi is preferred when several qualify.
 */
fun chooseDefaultInterface(interfaces: List<NetInterface>): String {
    val candidates = interfaces.filter {
        it.up && !it.loopback && !it.pointToPoint && it.addrs.any(::isUsableAddress)
    }
    return (candidates.firstOrNull { it.name.startsWith("wlan") } ?: candidates.firstOrNull())
        ?.name.orEmpty()
}

private fun isUsableAddress(cidr: String): Boolean {
    val ip = cidr.substringBefore('/')
    if (':' in ip) {
        val lower = ip.lowercase()
        return lower != "::1" && !lower.startsWith("fe80")
    }
    val parts = ip.split('.')
    if (parts.size != 4 || parts.any { it.toIntOrNull() == null }) return false
    return !(ip.startsWith("127.") || ip.startsWith("169.254.") || ip == "0.0.0.0")
}
