package com.tailscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.tailscale.app.data.AppConfig
import com.tailscale.app.data.ConfigRepository
import com.tailscale.app.data.TailnetController
import com.tailscale.app.data.Validation
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class AdvancedViewModel(
    controller: TailnetController,
    private val config: ConfigRepository,
) : LightViewModel<Unit>() {
    val settings: StateFlow<AppConfig> = config.config

    /** Both settings are fixed once a device is registered; changing them means signing out first. */
    val locked: StateFlow<Boolean> = controller.ui
        .map { it.hasNode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), controller.ui.value.hasNode)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun setHostname(value: String) {
        _error.value = Validation.hostname(value)
        if (_error.value == null) config.update { it.copy(hostname = value) }
    }

    fun setControlUrl(value: String) {
        _error.value = Validation.controlUrl(value)
        if (_error.value == null) config.update { it.copy(controlUrl = value) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/** The two settings that decide where and as what this phone registers. */
class AdvancedScreen(activity: SealedLightActivity) : LightScreen<Unit, AdvancedViewModel>(activity) {
    override val viewModelClass = AdvancedViewModel::class.java
    override fun createViewModel(): AdvancedViewModel {
        val graph = Graph.from(lightContext)
        return AdvancedViewModel(graph.controller, graph.config)
    }

    @Composable
    override fun Content() {
        val settings by viewModel.settings.collectAsState()
        val locked by viewModel.locked.collectAsState()
        val error by viewModel.error.collectAsState()
        val controlLabel = settings.controlUrl.ifEmpty { "Tailscale (default)" }

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Advanced"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                InfoText(
                    if (locked) {
                        "These are fixed while this phone is signed in. Sign out to change them."
                    } else {
                        "Leave the control server empty to use Tailscale. Enter your own server's " +
                            "address to use a self-hosted one."
                    },
                )
                error?.let { InfoText(it) }
                if (locked) {
                    ValueRow("Device name", settings.hostname)
                    ValueRow("Control server", controlLabel)
                } else {
                    MenuRow("Device name", settings.hostname) {
                        editText(title = "Device name", text = settings.hostname, singleLine = true) { r ->
                            if (r is LightTextEditResult.Submitted) viewModel.setHostname(r.text.trim())
                        }
                    }
                    MenuRow("Control server", controlLabel) {
                        editText(title = "Control server", text = settings.controlUrl, singleLine = true) { r ->
                            if (r is LightTextEditResult.Submitted) viewModel.setControlUrl(r.text.trim())
                        }
                    }
                }
            }
        }
    }
}
