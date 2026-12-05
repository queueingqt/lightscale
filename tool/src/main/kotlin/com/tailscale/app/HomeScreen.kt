package com.tailscale.app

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
import com.tailscale.app.data.Phase
import com.tailscale.app.data.Snapshot
import com.tailscale.app.data.TailnetController
import com.tailscale.app.data.TailnetUi
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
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

class HomeViewModel(private val controller: TailnetController) : LightViewModel<Unit>() {
    val ui: StateFlow<TailnetUi> = controller.ui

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

    private companion object {
        const val REFRESH_MILLIS = 3_000L
    }
}

@InitialScreen
class HomeScreen(activity: SealedLightActivity) : LightScreen<Unit, HomeViewModel>(activity) {
    override val viewModelClass = HomeViewModel::class.java

    // Building the graph here is what starts it at launch: this is the first screen.
    override fun createViewModel() = HomeViewModel(Graph.from(lightContext).controller)

    @Composable
    override fun Content() {
        val ui by viewModel.ui.collectAsState()
        val snapshot by viewModel.snapshot.collectAsState()
        val notice by viewModel.notice.collectAsState()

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
                    notice?.let { InfoText(it) }
                    when (ui.phase) {
                        Phase.Stopped -> {
                            InfoText("Not connected.")
                            MenuRow("Connect") { viewModel.retry() }
                            SignOutRow()
                        }
                        Phase.Starting, Phase.Connecting -> {
                            InfoText("Connecting...")
                            if (ui.hasNode) SignOutRow()
                        }
                        Phase.NeedsApproval -> {
                            InfoText("Waiting for approval. An administrator has to approve this device in the admin console.")
                            SignOutRow()
                        }
                        Phase.Connected -> ConnectedRows(snapshot)
                        Phase.Error -> ErrorRows(ui)
                        Phase.SignedOut, Phase.NeedsLogin -> Unit // shown above
                    }
                }
            }
        }
    }

    @Composable
    private fun ConnectedRows(snapshot: Snapshot?) {
        if (snapshot == null) {
            InfoText("Connected.")
        } else {
            ValueRow("Address", snapshot.address)
            if (snapshot.name.isNotEmpty()) ValueRow("This device", snapshot.name.trimEnd('.'))
            if (snapshot.tailnet.isNotEmpty()) ValueRow("Network", snapshot.tailnet)
            ValueRow("Devices", "${snapshot.peersOnline} of ${snapshot.peers} online")
        }
        MenuRow("Devices") { navigateTo(::DevicesScreen) }
        MenuRow("Forwards") { navigateTo(::ForwardsScreen) }
        MenuRow("Test connection") { navigateTo(::TestScreen) }
        SignOutRow()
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
