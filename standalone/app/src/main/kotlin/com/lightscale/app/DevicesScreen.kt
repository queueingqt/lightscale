package com.lightscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.lightscale.app.data.Peer
import com.lightscale.app.data.TailnetController
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
import com.lightscale.app.lightcompat.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class DevicesViewModel(private val controller: TailnetController) : LightViewModel<Unit>() {
    private val _peers = MutableStateFlow<List<Peer>?>(null)
    val peers: StateFlow<List<Peer>?> = _peers.asStateFlow()
    private var poll: Job? = null

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        poll?.cancel()
        poll = viewModelScope.launch {
            while (true) {
                _peers.value = controller.peers()
                delay(REFRESH_MILLIS)
            }
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        poll?.cancel()
    }

    private companion object {
        const val REFRESH_MILLIS = 5_000L
    }
}

/** The other devices on the network, refreshed while this screen is showing. */
class DevicesScreen(activity: SealedLightActivity) : LightScreen<Unit, DevicesViewModel>(activity) {
    override val viewModelClass = DevicesViewModel::class.java
    override fun createViewModel() = DevicesViewModel(Graph.from(lightContext).controller)

    @Composable
    override fun Content() {
        val peers by viewModel.peers.collectAsState()

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Devices"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                val list = peers
                when {
                    list == null -> InfoText("Not connected.")
                    list.isEmpty() -> InfoText("No other devices on this network yet.")
                    else -> list.forEach { peer ->
                        ValueRow(
                            label = peer.name,
                            value = "${peer.ip}  ${if (peer.online) "online" else "offline"}",
                        )
                    }
                }
            }
        }
    }
}
