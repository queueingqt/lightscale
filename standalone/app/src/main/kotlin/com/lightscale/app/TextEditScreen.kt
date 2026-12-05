package com.lightscale.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.lightscale.app.lightcompat.LightScreen
import com.lightscale.app.lightcompat.LightViewModel
import com.lightscale.app.lightcompat.SealedLightActivity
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
 * callback only runs for a real submission. [password] shows the text as dots (for secrets
 * such as auth keys) and keeps it on one line, never capitalised.
 */
class TextEditScreen(
    activity: SealedLightActivity,
    private val title: String,
    private val initialValue: String,
    private val singleLine: Boolean = true,
    private val password: Boolean = false,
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
                password = password,
            )
        }
    }
}
