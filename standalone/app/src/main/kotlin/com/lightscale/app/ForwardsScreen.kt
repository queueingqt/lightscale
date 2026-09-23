package com.lightscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.lightscale.app.data.AppConfig
import com.lightscale.app.data.ForwardStatus
import com.lightscale.app.data.TailnetController
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import kotlinx.coroutines.flow.StateFlow

class ForwardsViewModel(
    controller: TailnetController,
    config: com.lightscale.app.data.ConfigRepository,
) : LightViewModel<Unit>() {
    val settings: StateFlow<AppConfig> = config.config
    val statuses: StateFlow<Map<String, ForwardStatus>> = controller.forwards
}

/**
 * Forwards make a server on the network available to apps on this phone at a local
 * address: point an app at 127.0.0.1 and the chosen port.
 */
class ForwardsScreen(activity: SealedLightActivity) : LightScreen<Unit, ForwardsViewModel>(activity) {
    override val viewModelClass = ForwardsViewModel::class.java
    override fun createViewModel(): ForwardsViewModel {
        val graph = Graph.from(lightContext)
        return ForwardsViewModel(graph.controller, graph.config)
    }

    @Composable
    override fun Content() {
        val settings by viewModel.settings.collectAsState()
        val statuses by viewModel.statuses.collectAsState()

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Forwards"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                InfoText(
                    "A forward makes a server on your network available to apps on this phone. " +
                        "Point the app at 127.0.0.1 and the port you choose. Any app on this phone " +
                        "can use a forward while it exists.",
                )
                settings.forwards.forEach { forward ->
                    val status = statuses[forward.id]
                    val state = when {
                        status?.error != null -> status.error
                        status?.listeningPort != null -> "listening"
                        else -> "waiting to connect"
                    }
                    MenuRow(
                        label = forward.name,
                        detail = "127.0.0.1:${forward.localPort} to ${forward.destination}, $state",
                    ) {
                        navigateTo({ a -> ForwardEditScreen(a, forward) })
                    }
                }
                MenuRow("Add a forward") {
                    navigateTo({ a -> ForwardEditScreen(a, null) })
                }
            }
        }
    }
}
