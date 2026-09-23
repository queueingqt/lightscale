package com.lightscale.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
import com.thelightphone.sdk.ui.defaultKeyboardOptions
import kotlinx.coroutines.flow.MutableStateFlow

class MaskedTextEditScreenViewModel(initialValue: String) : LightViewModel<String>() {
    val fieldState = TextFieldState(initialValue)
    val keyboardOptions = MutableStateFlow<KeyboardOptions>(defaultKeyboardOptions())
}

/**
 * [TextEditScreen] for secrets: the same full-screen entry, but the typed text is
 * shown as dots. Used for auth keys.
 */
class MaskedTextEditScreen(
    activity: SealedLightActivity,
    private val title: String,
    private val initialValue: String,
) : LightScreen<String, MaskedTextEditScreenViewModel>(activity) {

    override val viewModelClass = MaskedTextEditScreenViewModel::class.java
    override fun createViewModel() = MaskedTextEditScreenViewModel(initialValue)

    @Composable
    override fun Content() {
        TailscaleTheme {
            MaskedTextInputEditor(
                title = title,
                state = viewModel.fieldState,
                onSubmit = { text -> goBack(text.toString()) },
                onBack = { goBack() },
                keyboardOptionsFlow = viewModel.keyboardOptions,
                singleLine = true,
            )
        }
    }
}
