package com.lightscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.lightscale.app.data.Phase
import com.lightscale.app.data.TailnetController
import com.lightscale.app.data.TailnetUi
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
import com.lightscale.app.lightcompat.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class OtherDeviceViewModel(private val controller: TailnetController) : LightViewModel<Unit>() {
    val ui: StateFlow<TailnetUi> = controller.ui

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        // A sign-in already under way is left alone, so coming back to this screen
        // does not throw away the address the user is in the middle of using.
        if (controller.ui.value.phase in IDLE) {
            viewModelScope.launch { _error.value = controller.beginOtherDeviceSignIn() }
        }
    }

    /** Abandons the sign-in, leaving nothing behind, then runs [onDone]. */
    fun cancel(onDone: () -> Unit) {
        viewModelScope.launch {
            controller.cancelSignIn()
            onDone()
        }
    }

    private companion object {
        val IDLE = setOf(Phase.SignedOut, Phase.Stopped, Phase.Error)
    }
}

/**
 * Sign-in for when the identity provider needs a browser, which this phone does
 * not have: the address is shown here, as a QR code and as text, and the user
 * finishes on another device. The phone connects on its own once they do.
 */
class OtherDeviceScreen(activity: SealedLightActivity) : LightScreen<Unit, OtherDeviceViewModel>(activity) {
    override val viewModelClass = OtherDeviceViewModel::class.java
    override fun createViewModel() = OtherDeviceViewModel(Graph.from(lightContext).controller)

    @Composable
    override fun Content() {
        val ui by viewModel.ui.collectAsState()
        val error by viewModel.error.collectAsState()

        LaunchedEffect(ui.phase) {
            if (ui.phase == Phase.Connected) goBack()
        }

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { viewModel.cancel { goBack() } },
                    ),
                    center = LightTopBarCenter.Text("Another device"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                val problem = error ?: ui.detail.takeIf { ui.phase == Phase.Error && it.isNotEmpty() }
                val address = ui.authUrl
                when {
                    problem != null -> InfoText(problem)
                    ui.phase == Phase.NeedsApproval ->
                        InfoText("Signed in. An administrator still has to approve this device in the admin console.")
                    address == null -> InfoText("Requesting a sign-in address...")
                    else -> {
                        InfoText(
                            "On another device, scan this code or open the address below, then sign in. " +
                                "This phone connects on its own when you finish.",
                        )
                        QrCode(
                            content = address,
                            modifier = Modifier
                                .padding(horizontal = 2f.gridUnitsAsDp(), vertical = 1f.gridUnitsAsDp())
                                .fillMaxWidth(),
                        )
                        LightText(
                            text = address,
                            variant = LightTextVariant.Fine,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 1f.gridUnitsAsDp()),
                        )
                    }
                }
            }
        }
    }
}
