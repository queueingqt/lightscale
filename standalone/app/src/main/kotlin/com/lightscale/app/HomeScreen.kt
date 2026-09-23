package com.lightscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.lightscale.app.data.ConfigRepository
import com.lightscale.app.data.Phase
import com.lightscale.app.data.Snapshot
import com.lightscale.app.data.TailnetController
import com.lightscale.app.data.TailnetUi
import com.lightscale.app.lightcompat.InitialScreen
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
import com.lightscale.app.lightcompat.SimpleLightScreen
import com.thelightphone.sdk.ui.LightModalManager
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

class HomeViewModel(
    private val controller: TailnetController,
    private val configRepo: ConfigRepository,
) : LightViewModel<Unit>() {
    val ui: StateFlow<TailnetUi> = controller.ui
    val config = configRepo.config

    private val _snapshot = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = _snapshot.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private var poll: Job? = null

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        // A device that has signed in before reconnects whenever the tool opens.
        viewModelScope.launch { controller.resumeIfNeeded() }
        poll?.cancel()
        poll = viewModelScope.launch {
            while (true) {
                _snapshot.value = if (controller.ui.value.phase == Phase.Connected) controller.snapshot() else null
                delay(REFRESH_MILLIS)
            }
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        poll?.cancel()
    }

    fun retry() {
        _notice.value = null
        viewModelScope.launch { controller.retry() }
    }

    fun signOut() {
        viewModelScope.launch { _notice.value = controller.signOut() }
    }

    fun toggleAutoConnectOnBoot() {
        configRepo.update { it.copy(autoConnectOnBoot = !it.autoConnectOnBoot) }
    }

    private companion object {
        const val REFRESH_MILLIS = 3_000L
    }
}

@InitialScreen
class HomeScreen(activity: SealedLightActivity) : LightScreen<Unit, HomeViewModel>(activity) {
    override val viewModelClass = HomeViewModel::class.java

    // Building the graph here is what starts it at launch: this is the first screen.
    override fun createViewModel(): HomeViewModel {
        val instance = Graph.from(lightContext)
        return HomeViewModel(instance.controller, instance.config)
    }

    @Composable
    override fun Content() {
        val ui by viewModel.ui.collectAsState()
        val snapshot by viewModel.snapshot.collectAsState()
        val notice by viewModel.notice.collectAsState()
        val config by viewModel.config.collectAsState()

        // Root screen: no back button.
        TailscaleScaffold(
            topBar = { LightTopBar(center = LightTopBarCenter.Text("LightScale")) },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                notice?.let { InfoText(it) }
                when (ui.phase) {
                    Phase.SignedOut -> {
                        if (ui.detail.isNotEmpty()) InfoText(ui.detail)
                        InfoText("Join your Tailscale network so this phone can reach your own servers.")
                        SignInRows()
                    }
                    Phase.Stopped -> {
                        InfoText("Not connected.")
                        MenuRow("Connect", "So every app on this phone can reach the network") {
                            activity.requestVpnConnect()
                        }
                        SignOutRow()
                    }
                    Phase.Starting, Phase.Connecting -> {
                        InfoText("Connecting...")
                        if (ui.hasNode) SignOutRow()
                    }
                    Phase.NeedsLogin -> {
                        InfoText(
                            if (ui.hasNode) "Your sign-in has expired." else "Sign in to continue.",
                        )
                        SignInRows()
                        if (ui.hasNode) SignOutRow()
                    }
                    Phase.NeedsApproval -> {
                        InfoText("Waiting for approval. An administrator has to approve this device in the admin console.")
                        SignOutRow()
                    }
                    Phase.Connected -> ConnectedRows(snapshot, ui.isVpn, config.autoConnectOnBoot)
                    Phase.Error -> ErrorRows(ui)
                }
            }
        }
    }

    @Composable
    private fun SignInRows() {
        MenuRow("Sign in with a key", "Type or scan an auth key") { navigateTo(::AuthKeyScreen) }
        MenuRow("Sign in from another device", "Finish on a phone or computer you already use") {
            navigateTo(::OtherDeviceScreen)
        }
        MenuRow("Advanced", "Device name and control server") { navigateTo(::AdvancedScreen) }
    }

    @Composable
    private fun ConnectedRows(snapshot: Snapshot?, isVpn: Boolean, autoConnectOnBoot: Boolean) {
        if (snapshot == null) {
            InfoText("Connected.")
        } else {
            ValueRow("Address", snapshot.address)
            if (snapshot.name.isNotEmpty()) ValueRow("This device", snapshot.name.trimEnd('.'))
            if (snapshot.tailnet.isNotEmpty()) ValueRow("Network", snapshot.tailnet)
            ValueRow("Devices", "${snapshot.peersOnline} of ${snapshot.peers} online")
        }
        ValueRow("Reach", if (isVpn) "Every app on this phone" else "Only this app")
        if (isVpn) {
            MenuRow("Disconnect") { activity.disconnectVpn() }
            MenuRow("Connect on startup", if (autoConnectOnBoot) "On" else "Off") {
                viewModel.toggleAutoConnectOnBoot()
            }
        } else {
            MenuRow("Connect", "So every app on this phone can reach the network") {
                activity.requestVpnConnect()
            }
        }
        MenuRow("Devices") { navigateTo(::DevicesScreen) }
        MenuRow("Forwards") { navigateTo(::ForwardsScreen) }
        MenuRow("Test connection") { navigateTo(::TestScreen) }
        SignOutRow()
    }

    @Composable
    private fun ErrorRows(ui: TailnetUi) {
        InfoText(ui.detail.ifEmpty { "Something went wrong." })
        if (ui.hasNode) {
            MenuRow("Try again") { viewModel.retry() }
            SignOutRow()
        } else {
            SignInRows()
        }
    }

    @Composable
    private fun SignOutRow() {
        MenuRow("Sign out") {
            LightModalManager.show(
                ConfirmModal(
                    title = "Sign out?",
                    message = "Removes this device from your network and erases everything stored on this phone.",
                    confirmContentDescription = "Sign out",
                    onConfirm = { viewModel.signOut() },
                ),
                duration = 30.seconds,
            )
        }
    }
}
