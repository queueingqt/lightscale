package com.lightscale.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.lightscale.app.lightcompat.SealedLightContext

/**
 * Brings the VPN up on boot, but only when the user has turned that on ("Connect on startup" —
 * see [com.lightscale.app.data.AppConfig.autoConnectOnBoot]): declaring this receiver is not
 * itself a promise to connect on every boot, and a device that has never signed in has nothing
 * to reconnect regardless.
 *
 * Does not start the service if VPN consent was never granted: [VpnService.prepare] returns
 * non-null in that case, same as it would for an Activity, and a BroadcastReceiver has no way
 * to show the system consent dialog that would resolve it. The user starting Connect once from
 * [com.lightscale.app.lightcompat.LightActivity] is what grants consent going forward — after
 * that, boots don't need it again.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val graph = Graph.from(SealedLightContext(context.applicationContext))
        val config = graph.config.config.value
        if (!config.autoConnectOnBoot) return
        if (graph.nodeVault.isEmpty()) return
        if (VpnService.prepare(context) != null) return // consent not (or no longer) granted

        ContextCompat.startForegroundService(context, Intent(context, TailscaleVpnService::class.java))
    }
}
