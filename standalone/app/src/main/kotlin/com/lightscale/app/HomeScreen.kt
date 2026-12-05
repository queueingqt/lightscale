package com.lightscale.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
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

    private val _signInError = MutableStateFlow<String?>(null)
    val signInError: StateFlow<String?> = _signInError.asStateFlow()

    private var poll: Job? = null

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        // A device that has signed in before reconnects whenever the tool opens; one that
        // has not asks for a sign-in address straight away, which the home screen shows.
        viewModelScope.launch {
            controller.resumeIfNeeded()
            beginSignInIfNeeded()
        }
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

    /** Asks for a sign-in address when there is no node to bring back and none is under way. */
    fun beginSignInIfNeeded() {
        val now = controller.ui.value
        if (!now.hasNode && now.phase == Phase.SignedOut) {
            viewModelScope.launch { _signInError.value = controller.beginOtherDeviceSignIn() }
        }
    }

    fun retrySignIn() {
        viewModelScope.launch { _signInError.value = controller.beginOtherDeviceSignIn() }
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

        val signInError by viewModel.signInError.collectAsState()
        val signingIn = ui.phase == Phase.SignedOut || ui.phase == Phase.NeedsLogin ||
            (ui.phase == Phase.Error && !ui.hasNode)

        // Root screen: no back button.
        TailscaleScaffold(
            topBar = { LightTopBar(center = LightTopBarCenter.Text("LightScale")) },
        ) {
            if (signingIn) {
                // A plain column, not LightScrollView: that reserves a gutter for its scrollbar,
                // which pushes centred text left of the screen's centre. It scrolls if it must.
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    notice?.let { InfoText(it, align = TextAlign.Center) }
                    val problem = signInError
                        ?: ui.detail.takeIf { ui.phase != Phase.NeedsLogin && it.isNotEmpty() }
                    SignInPanel(address = ui.authUrl, problem = problem)
                    if (ui.phase == Phase.Error) MenuRow("Try again") { viewModel.retrySignIn() }
                    MenuRow("Advanced") { navigateTo(::AdvancedScreen) }
                }
            } else {
                LightScrollView(modifier = Modifier.fillMaxWidth()) {
                    VpnToggleRow(ui)
                    notice?.let { InfoText(it) }
                    when (ui.phase) {
                        Phase.Stopped -> {
                            ConnectOnStartupRow(config.autoConnectOnBoot)
                            SignOutRow()
                        }
                        Phase.Starting, Phase.Connecting -> {
                            if (ui.hasNode) SignOutRow()
                        }
                        Phase.NeedsApproval -> {
                            InfoText("Waiting for approval. An administrator has to approve this device in the admin console.")
                            SignOutRow()
                        }
                        Phase.Connected -> ConnectedRows(snapshot, ui.isVpn, config.autoConnectOnBoot)
                        Phase.Error -> ErrorRows(ui)
                        Phase.SignedOut, Phase.NeedsLogin -> Unit // shown above
                    }
                }
            }
        }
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
        ConnectOnStartupRow(autoConnectOnBoot)
        MenuRow("Devices") { navigateTo(::DevicesScreen) }
        MenuRow("Forwards") { navigateTo(::ForwardsScreen) }
        MenuRow("Test connection") { navigateTo(::TestScreen) }
        SignOutRow()
    }

    /**
     * The on/off switch for connecting every app on the phone to the network, at the top of the
     * page under the bar. Shown once the phone has signed in. While the node is coming up it
     * cannot be pressed, so a second press cannot race the first.
     */
    @Composable
    private fun VpnToggleRow(ui: TailnetUi) {
        val on = ui.phase == Phase.Connected && ui.isVpn
        when (ui.phase) {
            Phase.Stopped, Phase.Connected -> ToggleRow(
                on = on,
                label = if (on) "On" else "Off",
                onClick = { if (on) activity.disconnectVpn() else activity.requestVpnConnect() },
            )
            Phase.Starting, Phase.Connecting -> ToggleRow(
                on = false,
                label = "Connecting...",
                onClick = null,
            )
            else -> Unit
        }
    }

    /** Whether the VPN comes up by itself when the phone starts. Shown whether or not it is on now. */
    @Composable
    private fun ConnectOnStartupRow(on: Boolean) {
        ToggleRow(on = on, label = "Connect on startup", onClick = { viewModel.toggleAutoConnectOnBoot() })
    }

    @Composable
    private fun ErrorRows(ui: TailnetUi) {
        InfoText(ui.detail.ifEmpty { "Something went wrong." })
        MenuRow("Try again") { viewModel.retry() }
        SignOutRow()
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
