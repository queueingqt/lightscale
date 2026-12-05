package com.lightscale.app.lightcompat

// A replacement for com.thelightphone.sdk's own LightQrCodeScanner wrapper (see
// light-sdk/sdk/client/.../LightClientUiUtils.kt) — it checks/requests the CAMERA permission
// through Light's own remote-service permission broker (LightServiceMethod.GetPermission),
// tied to the tool-hosting model this app does not use. This app already declares CAMERA in
// its own AndroidManifest.xml and can ask for it the ordinary Android way. The actual scanning
// UI underneath (com.thelightphone.sdk.ui.LightCodeScanner) is used entirely unchanged.

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.thelightphone.sdk.ui.LightBarcodeFormats
import com.thelightphone.sdk.ui.LightCodeScanner

@Composable
fun LightQrCodeScanner(
    onScanned: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Scan QR Code",
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }

    LightCodeScanner(
        onBack = onBack,
        modifier = modifier,
        title = title,
        checkCameraPermission = { Result.success(granted) },
        launchCameraPermissionRequest = { launcher.launch(Manifest.permission.CAMERA) },
        formats = LightBarcodeFormats.QR_ONLY,
        onScannedBarcode = { scanned ->
            if (scanned.format == LightBarcodeFormats.QR) onScanned(scanned.value)
        },
    )
}
