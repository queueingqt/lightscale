package com.tailscale.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.ui.LightTextInputEditor
import com.thelightphone.sdk.ui.defaultKeyboardOptions
import kotlinx.coroutines.flow.MutableStateFlow

class TextEditScreenViewModel(initialValue: String) : LightViewModel<String>() {
    val fieldState = TextFieldState(initialValue)
    val keyboardOptions = MutableStateFlow<KeyboardOptions>(defaultKeyboardOptions())
}

/**
 * Full-screen text entry using the Light keyboard. Submitting returns the text as
 * this screen's result; the back button returns nothing, so a caller's result
 * callback only runs for a real submission.
 */
class TextEditScreen(
    activity: SealedLightActivity,
    private val title: String,
    private val initialValue: String,
    private val singleLine: Boolean = true,
) : LightScreen<String, TextEditScreenViewModel>(activity) {

    override val viewModelClass = TextEditScreenViewModel::class.java
    override fun createViewModel() = TextEditScreenViewModel(initialValue)

    @Composable
    override fun Content() {
        TailscaleTheme {
            LightTextInputEditor(
                title = title,
                state = viewModel.fieldState,
                onSubmit = { text -> goBack(text.toString()) },
                onBack = { goBack() },
                keyboardOptionsFlow = viewModel.keyboardOptions,
                singleLine = singleLine,
            )
        }
    }
}
