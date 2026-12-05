package com.tailscale.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.tailscale.app.data.ForwardSpec
import com.tailscale.app.data.TailnetController
import com.tailscale.app.data.Validation
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightModalManager
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class ForwardEditViewModel(
    private val controller: TailnetController,
    private val existing: ForwardSpec?,
    private val others: List<ForwardSpec>,
) : LightViewModel<Unit>() {
    val name = MutableStateFlow(existing?.name.orEmpty())
    val destination = MutableStateFlow(existing?.destination.orEmpty())
    val port = MutableStateFlow(existing?.localPort?.toString().orEmpty())

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Saves the forward; [onDone] runs after it has been applied. */
    fun save(onDone: () -> Unit) {
        val problem = Validation.forwardName(name.value)
            ?: Validation.destination(destination.value)
            ?: Validation.localPort(port.value)
            ?: portTaken()
        _error.value = problem
        if (problem != null) return
        viewModelScope.launch {
            controller.saveForward(
                ForwardSpec(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.value.trim(),
                    destination = destination.value.trim(),
                    localPort = port.value.trim().toInt(),
                ),
            )
            onDone()
        }
    }

    fun delete(onDone: () -> Unit) {
        val target = existing ?: return
        viewModelScope.launch {
            controller.deleteForward(target.id)
            onDone()
        }
    }

    private fun portTaken(): String? =
        if (others.any { it.localPort == port.value.trim().toInt() }) {
            "Another forward already uses that port."
        } else {
            null
        }
}

/** Adds a forward, or edits or deletes an existing one. */
class ForwardEditScreen(
    activity: SealedLightActivity,
    private val existing: ForwardSpec?,
) : LightScreen<Unit, ForwardEditViewModel>(activity) {
    override val viewModelClass = ForwardEditViewModel::class.java
    override fun createViewModel(): ForwardEditViewModel {
        val graph = Graph.from(lightContext)
        val others = graph.config.config.value.forwards.filterNot { it.id == existing?.id }
        return ForwardEditViewModel(graph.controller, existing, others)
    }

    @Composable
    override fun Content() {
        val name by viewModel.name.collectAsState()
        val destination by viewModel.destination.collectAsState()
        val port by viewModel.port.collectAsState()
        val error by viewModel.error.collectAsState()

        TailscaleScaffold(
            topBar = {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(icon = LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text(if (existing == null) "Add forward" else "Edit forward"),
                )
            },
        ) {
            LightScrollView(modifier = Modifier.fillMaxWidth()) {
                error?.let { InfoText(it) }
                MenuRow("Name", name.ifEmpty { "Tap to set" }) {
                    editText(title = "Name", text = name, singleLine = true) { r ->
                        if (r is LightTextEditResult.Submitted) viewModel.name.value = r.text.trim()
                    }
                }
                MenuRow("Destination", destination.ifEmpty { "Tap to set: a device name and port" }) {
                    editText(title = "Destination", text = destination, singleLine = true) { r ->
                        if (r is LightTextEditResult.Submitted) viewModel.destination.value = r.text.trim()
                    }
                }
                MenuRow("Local port", port.ifEmpty { "Tap to set: 1024 to 65535" }) {
                    editText(title = "Local port", text = port, singleLine = true) { r ->
                        if (r is LightTextEditResult.Submitted) viewModel.port.value = r.text.trim()
                    }
                }
                MenuRow("Save") { viewModel.save { goBack() } }
                if (existing != null) {
                    MenuRow("Delete") {
                        LightModalManager.show(
                            ConfirmModal(
                                title = "Delete forward?",
                                message = "Apps using it will no longer reach that server.",
                                confirmContentDescription = "Delete",
                                onConfirm = { viewModel.delete { goBack() } },
                            ),
                            duration = 30.seconds,
                        )
                    }
                }
            }
        }
    }
}
