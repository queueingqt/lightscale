package com.lightscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.lightscale.app.data.TailnetController
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AuthKeyViewModel(private val controller: TailnetController) : LightViewModel<Unit>() {
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Signs in with [key]; [onStarted] runs once the sign-in is under way. */
    fun submit(key: String, onStarted: () -> Unit) {
        _error.value = null
        viewModelScope.launch {
            val problem = controller.signInWithKey(key)
            if (problem == null) onStarted() else _error.value = problem
        }
    }
}

/**
 * Sign-in that happens entirely on this phone: an auth key typed into a masked
 * field, or scanned from a QR code. The key is used once and never saved.
 */
class AuthKeyScreen(activity: SealedLightActivity) : LightScreen<Unit, AuthKeyViewModel>(activity) {
    override val viewModelClass = AuthKeyViewModel::class.java
    override fun createViewModel() = AuthKeyViewModel(Graph.from(lightContext).controller)

    @Composable
    override fun Content() {
        val error by viewModel.error.collectAsState()

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Auth key"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                InfoText(
                    "Create an auth key in your admin console, then type it here or scan it " +
                        "as a QR code. It is used once to register this phone and is never saved.",
                )
                error?.let { InfoText(it) }
                MenuRow("Type the key") {
                    navigateTo({ a -> TextEditScreen(a, "Auth key", "", password = true) }) { key ->
                        viewModel.submit(key) { goBack() }
                    }
                }
                MenuRow("Scan a QR code") {
                    navigateTo(::QrScanScreen) { key ->
                        viewModel.submit(key) { goBack() }
                    }
                }
            }
        }
    }
}
