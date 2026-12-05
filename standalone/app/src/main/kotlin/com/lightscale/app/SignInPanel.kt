package com.lightscale.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp

/**
 * Sign-in, shown right on the home screen. The identity provider needs a browser, which this
 * phone does not have, so the address is shown as a QR code, as text and as the short code the
 * sign-in page accepts, and the user finishes on another device. The phone connects on its own
 * once they do.
 *
 * Meant for a column that centres its children and does not reserve a scrollbar gutter (a
 * gutter pushes centred text off the screen's centre). Small enough that the whole panel,
 * with a couple of rows under it, fits on one screen.
 */
@Composable
fun SignInPanel(address: String?, problem: String?) {
    when {
        problem != null -> InfoText(problem, align = TextAlign.Center)
        address == null -> InfoText("Requesting a sign-in address...", align = TextAlign.Center)
        else -> {
            InfoText(
                "On another device, scan the QR code, open the address, or enter the code, then sign in.",
                align = TextAlign.Center,
            )
            signInCode(address)?.let { code ->
                LightText(
                    text = code,
                    variant = LightTextVariant.Heading,
                    align = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp()),
                )
            }
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 0.5f.gridUnitsAsDp()),
                contentAlignment = Alignment.Center,
            ) {
                QrCode(content = address, modifier = Modifier.fillMaxWidth(0.28f))
            }
            LightText(
                text = address,
                variant = LightTextVariant.Fine,
                align = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 1f.gridUnitsAsDp()),
            )
        }
    }
}

/**
 * The short code in a Tailscale sign-in address (`https://login.tailscale.com/a/<code>`), which
 * the sign-in page's "enter code" box accepts in place of the full address. Null for any other
 * kind of address, such as a self-hosted control server's.
 */
internal fun signInCode(address: String): String? =
    Regex("""^https?://[^/]+/a/([A-Za-z0-9]+)/?$""").matchEntire(address.trim())?.groupValues?.get(1)
