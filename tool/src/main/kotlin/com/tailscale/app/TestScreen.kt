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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class TestViewModel(
    private val controller: TailnetController,
    config: ConfigRepository,
) : LightViewModel<Unit>() {
    val settings: StateFlow<AppConfig> = config.config

    private val _result = MutableStateFlow<String?>(null)
    val result: StateFlow<String?> = _result.asStateFlow()

    private var busy = false

    fun test(destination: String) {
        if (busy) return
        val target = destination.trim()
        val problem = Validation.destination(target)
        if (problem != null) {
            _result.value = problem
            return
        }
        busy = true
        _result.value = "Testing $target..."
        viewModelScope.launch {
            _result.value = controller.reach(target).fold(
                onSuccess = { "Reached $target in $it ms." },
                onFailure = { "Could not reach $target: ${it.message ?: "no answer"}" },
            )
            busy = false
        }
    }
}

/** Answers "can this phone actually get to my server", using the network itself. */
class TestScreen(activity: SealedLightActivity) : LightScreen<Unit, TestViewModel>(activity) {
    override val viewModelClass = TestViewModel::class.java
    override fun createViewModel(): TestViewModel {
        val graph = Graph.from(lightContext)
        return TestViewModel(graph.controller, graph.config)
    }

    @Composable
    override fun Content() {
        val settings by viewModel.settings.collectAsState()
        val result by viewModel.result.collectAsState()

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Test connection"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                InfoText(result ?: "Pick a forward, or enter a device name and port, to check it can be reached.")
                settings.forwards.forEach { forward ->
                    MenuRow("Test ${forward.name}", forward.destination) { viewModel.test(forward.destination) }
                }
                MenuRow("Test another address") {
                    editText(title = "Device and port", text = "", singleLine = true) { r ->
                        if (r is LightTextEditResult.Submitted) viewModel.test(r.text)
                    }
                }
            }
        }
    }
}
