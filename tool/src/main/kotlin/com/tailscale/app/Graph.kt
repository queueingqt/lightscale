package com.tailscale.app

import com.tailscale.app.data.ConfigRepository
import com.tailscale.app.data.SecureStore
import com.tailscale.app.data.TailnetController
import com.tailscale.app.data.deleteKeystoreKey
import com.tailscale.app.data.keystoreBlobCipher
import com.thelightphone.sdk.SealedLightContext
import java.io.File

/**
 * Process-wide wiring. Built once, from whichever screen asks first; the initial
 * screen asks as it is created so the graph exists from launch.
 */
object Graph {
    class Instance(
        val controller: TailnetController,
        val config: ConfigRepository,
    )

    @Volatile
    private var instance: Instance? = null

    fun from(context: SealedLightContext): Instance =
        instance ?: synchronized(this) {
            instance ?: build(context.filesDir).also { instance = it }
        }

    private fun build(files: File): Instance {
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
        )
        return Instance(controller, config)
    }
}
