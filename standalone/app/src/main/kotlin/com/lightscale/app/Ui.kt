package com.lightscale.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/** The common frame for every screen: a top bar over a body that fills the rest. */
@Composable
fun TailscaleScaffold(
    topBar: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    TailscaleTheme {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LightThemeTokens.colors.background),
        ) {
            topBar()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                content = content,
            )
        }
    }
}

/** A tappable row: a heading, with an optional lighter line beneath it. */
@Composable
fun MenuRow(label: String, detail: String? = null, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(vertical = 1f.gridUnitsAsDp(), horizontal = 1f.gridUnitsAsDp()),
    ) {
        LightText(text = label, variant = LightTextVariant.Heading)
        if (detail != null) {
            LightText(text = detail, variant = LightTextVariant.Fine, lighten = true)
        }
    }
}

/**
 * An on/off switch row: the state in words with the Light toggle icon at its left. Tapping anywhere on the row flips it. [onClick] is null while it cannot be flipped.
 */
@Composable
fun ToggleRow(on: Boolean, label: String, onClick: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(enabled = onClick != null) { onClick?.invoke() }
            .padding(vertical = 1f.gridUnitsAsDp(), horizontal = 1f.gridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LightIcon(
            icon = if (on) LightIcons.TOGGLE_STATE_ON else LightIcons.TOGGLE_STATE_OFF,
            size = 2f,
            contentDescription = if (on) "On" else "Off",
        )
        Spacer(modifier = Modifier.width(1f.gridUnitsAsDp()))
        Column(modifier = Modifier.weight(1f)) {
            LightText(text = label, variant = LightTextVariant.Heading, lighten = onClick == null)
        }
    }
}

/** A row that shows a value and does nothing when tapped. */
@Composable
fun ValueRow(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 0.5f.gridUnitsAsDp(), horizontal = 1f.gridUnitsAsDp()),
    ) {
        LightText(text = label, variant = LightTextVariant.Fine, lighten = true)
        LightText(text = value, variant = LightTextVariant.Copy)
    }
}

/** A paragraph of explanation or status. */
@Composable
fun InfoText(text: String, modifier: Modifier = Modifier, align: TextAlign? = null) {
    LightText(
        text = text,
        variant = LightTextVariant.Detail,
        align = align,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.5f.gridUnitsAsDp()),
    )
}
