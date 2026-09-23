package com.lightscale.app

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.lightscale.app.lightcompat.LightQrCodeScanner
import com.lightscale.app.lightcompat.SealedLightActivity
import com.lightscale.app.lightcompat.SimpleLightScreen
import com.thelightphone.sdk.ui.LightThemeTokens

/**
 * Scans a QR code with the camera and returns what it says. The scanned text is a
 * secret: it is handed straight back to the caller and never logged or kept.
 */
class QrScanScreen(activity: SealedLightActivity) : SimpleLightScreen<String>(activity) {

    @Composable
    override fun Content() {
        var scanned by remember { mutableStateOf<String?>(null) }
        TailscaleTheme {
            LightQrCodeScanner(
                title = "Scan auth key",
                onScanned = { scanned = it },
                onBack = { goBack() },
                modifier = Modifier.background(LightThemeTokens.colors.background),
            )
        }
        // Navigation is deferred out of the scan callback, as the scanner requires.
        LaunchedEffect(scanned) {
            scanned?.let { goBack(it) }
        }
    }
}
