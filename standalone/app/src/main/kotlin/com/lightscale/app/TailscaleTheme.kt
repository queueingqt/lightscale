package com.lightscale.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController

/**
 * The SDK renders each screen's content without wrapping it in a theme. Text and
 * icons look right regardless, but anything built on Material components, such as
 * the SDK's text editor, falls back to Material's light colours. Every screen wraps
 * its root in this.
 */
@Composable
fun TailscaleTheme(content: @Composable () -> Unit) {
    val colors by LightThemeController.colors.collectAsState()
    LightTheme(colors = colors, content = content)
}
