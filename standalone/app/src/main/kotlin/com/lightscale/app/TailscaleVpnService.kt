package com.lightscale.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.lightscale.app.data.Phase
import com.lightscale.app.data.TailnetController
import com.lightscale.app.lightcompat.LightActivity
import com.lightscale.app.lightcompat.SealedLightContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A real system VPN: establishes a tun interface via [VpnService.Builder] and hands it to
 * [com.lightscale.app.data.TailnetController.startVpn], so every app on the device reaches the
 * tailnet, not just this one — see ../../../docs/lightscale/DESIGN.md and ../../../tool/src (the Light SDK
 * tool) for the userspace-only alternative this supersedes for anything that needs
 * system-wide reach.
 *
 * Started three ways: [LightActivity.requestVpnConnect] (after the user has granted VPN consent
 * through [VpnService.prepare]'s system dialog, which only an Activity can show), [BootReceiver]
 * on BOOT_COMPLETED when the user has opted into connecting on startup, and Android restarting
 * a sticky service after the process was killed. All three are indistinguishable once here:
 * this service just brings the node up and stays running.
 *
 * IPv4-only for now: Tailscale's 100.64.0.0/10 range is fixed for every tailnet, but a
 * tailnet's own IPv6 ULA prefix is not, and the engine does not currently expose it — see
 * [com.lightscale.app.data.Snapshot]. Nothing about the design prevents adding it once that's
 * surfaced; IPv4 alone is what the app actually needed reachable.
 */
class TailscaleVpnService : VpnService() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + Job())
    private var establishedTun: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundWithNotification(connecting = true)
        scope.launch { connect() }
        return START_STICKY
    }

    override fun onRevoke() {
        // The user pulled VPN consent from system Settings, not from this app: no fd to close
        // (the system already tore the interface down), just stop cleanly.
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        scope.cancel()
        establishedTun?.let { runCatching { it.close() } }
        establishedTun = null
        Graph.from(SealedLightContext(applicationContext)).controller.let { controller ->
            // Fire-and-forget: the process may be going away regardless, but when it is not
            // (a plain disconnect), the engine should not keep the interface open under it.
            CoroutineScope(Dispatchers.IO + Job()).launch { controller.disconnect() }
        }
        super.onDestroy()
    }

    private suspend fun connect() {
        val controller = Graph.from(SealedLightContext(applicationContext)).controller

        // This node's own tailnet address is stable across reconnects once registered, but is
        // only known after the engine has actually talked to the control server — and Builder
        // needs it before establish(). A cheap userspace-only connection (Start, not StartVPN;
        // no VPN permission involved in this half) gets it without needing a persisted cache,
        // then startVpn below tears it down and re-brings the node up on the real interface.
        controller.resumeIfNeeded()
        val address = waitForAddress(controller)
        if (address == null) {
            updateNotification(connecting = false, detail = "Could not reach the control server.")
            stopSelf()
            return
        }

        val tun = try {
            Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(MTU)
                .addAddress(address, 32)
                .addRoute(TAILSCALE_CGNAT_RANGE, TAILSCALE_CGNAT_PREFIX)
                // Every app's lookups go to the node's resolver, the only way to resolve
                // MagicDNS names system-wide. It answers tailnet names itself and hands
                // everything else to the device's own resolvers (engine/dnsproxy.go).
                .addDnsServer(TAILSCALE_MAGIC_DNS_IP)
                .establish()
        } catch (e: Exception) {
            updateNotification(connecting = false, detail = e.message ?: "Could not create the network interface.")
            stopSelf()
            return
        }
        if (tun == null) {
            // establish() returns null when VPN consent was revoked between prepare() and here.
            stopSelf()
            return
        }
        establishedTun = tun

        val fd = tun.detachFd() // ownership below passes to the engine on success, not to this ParcelFileDescriptor anymore.
        val problem = controller.startVpn(fd, MTU)
        if (problem != null) {
            // startVpn does not take ownership on failure: this service still owns fd.
            runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
            establishedTun = null
            updateNotification(connecting = false, detail = problem)
            stopSelf()
            return
        }
        updateNotification(connecting = false, detail = null)
    }

    /** Waits for the node to reach [Phase.Connected] and report an address, or gives up. */
    private suspend fun waitForAddress(controller: TailnetController): String? =
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            controller.ui.first { it.phase == Phase.Connected }
            controller.snapshot()?.address?.takeIf { it.isNotEmpty() }
        }

    // --- Notification ------------------------------------------------------------

    private fun startForegroundWithNotification(connecting: Boolean) {
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification(connecting, detail = null))
    }

    private fun updateNotification(connecting: Boolean, detail: String?) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(connecting, detail))
    }

    private fun buildNotification(connecting: Boolean, detail: String?) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(
                detail
                    ?: if (connecting) getString(R.string.notif_connecting) else getString(R.string.notif_connected),
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, LightActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .addAction(
                0,
                getString(R.string.notif_disconnect),
                PendingIntent.getService(
                    this,
                    0,
                    Intent(this, TailscaleVpnService::class.java).setAction(ACTION_DISCONNECT),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
    }

    companion object {
        const val ACTION_DISCONNECT = "com.lightscale.app.DISCONNECT"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "tailscale-vpn"
        private const val MTU = 1280
        private const val CONNECT_TIMEOUT_MS = 30_000L

        /** Fixed for every tailnet — Tailscale's own globally reserved CGNAT allocation. */
        private const val TAILSCALE_CGNAT_RANGE = "100.64.0.0"
        private const val TAILSCALE_CGNAT_PREFIX = 10

        /** Fixed for every tailnet — Tailscale's own well-known MagicDNS resolver address. */
        private const val TAILSCALE_MAGIC_DNS_IP = "100.100.100.100"
    }
}
