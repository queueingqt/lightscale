package com.lightscale.app.lightcompat

// A from-scratch, plain ComponentActivity replacement for com.thelightphone.sdk.LightActivity
// (see LightScreen.kt's doc for why one is needed at all: the real one cannot be constructed
// outside its own module). The navigation-stack logic below (navigateTo/goBack/back-press
// handling) is copied near-verbatim from the real one; what's different is deliberate and
// narrow, matching what the user asked for — reuse everything from the Light SDK this app
// possibly can, diverge only where real VPN capability requires it:
//
//  - Extends a plain androidx.activity.ComponentActivity a normal way, with a real
//    AndroidManifest.xml entry (see ../../../../../../AndroidManifest.xml) — the real
//    LightActivity is instantiated through Light's own registry/KSP machinery, which is part
//    of the constrained tool-build pipeline this app cannot use (see
//    ../../../../../../../docs/lightscale/SDK-CONSTRAINTS.md).
//  - No @InitialScreen registry lookup: the initial screen is just named directly below.
//  - requestVpnConnect/disconnectVpn are new — the one thing an ordinary Light SDK tool has no
//    way to do at all (see ../../../../../../../README.md).
//  - No forwardKeyEventToServer / remote-service device-key handling, no splash screen
//    integration, no recents-screenshot toggle: all tied to Light's own server process, which
//    this app does not talk to. HomeScreen and friends do not depend on any of that.
//  - SealedLightContext here is a superset of the real one: same members (filesDir), plus
//    androidContext exposed directly, since this app's own code (TailscaleVpnService,
//    BootReceiver) legitimately needs a real Context for android.net.VpnService.prepare,
//    startForegroundService and friends — the real SealedLightContext deliberately does not
//    expose this, because an ordinary tool is never supposed to need it.

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.lightscale.app.HomeScreen
import com.lightscale.app.TailscaleVpnService
import com.thelightphone.sdk.ui.LightModalManager
import java.io.File

private class ScreenViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

private class BackStackEntry<T>(
    val screen: SimpleLightScreen<T>,
    val callback: ((T) -> Unit)? = null,
) {
    val viewModelStoreOwner: ViewModelStoreOwner =
        screen as? ViewModelStoreOwner ?: ScreenViewModelStoreOwner()

    fun deliverResult() {
        val result = screen.result ?: return
        callback?.invoke(result)
    }
}

class LightActivity : ComponentActivity() {

    private val backStack = mutableListOf<BackStackEntry<*>>()
    private val currentScreen = mutableStateOf<BackStackEntry<*>?>(null)

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) startVpnService()
    }

    internal fun <T> navigateTo(screen: SimpleLightScreen<T>, resultCallback: ((T) -> Unit)? = null) {
        currentScreen.value?.screen?.notifyWillHide()
        val entry = BackStackEntry(screen, resultCallback)
        backStack.add(entry)
        screen.notifyWillShow()
        currentScreen.value = entry
    }

    internal fun goBack() {
        val current = currentScreen.value ?: return
        val popped = current.screen
        popped.notifyWillHide()
        popped.destroy()
        current.viewModelStoreOwner.viewModelStore.clear()
        backStack.removeAt(backStack.lastIndex)
        if (backStack.isEmpty()) {
            finish()
            return
        }
        val previous = backStack.last()
        previous.screen.notifyWillShow()
        currentScreen.value = previous
        current.deliverResult()
    }

    /** Starts the system VPN-consent flow if needed, then TailscaleVpnService either way. */
    fun requestVpnConnect() {
        val consent = VpnService.prepare(this)
        if (consent != null) vpnConsent.launch(consent) else startVpnService()
    }

    fun disconnectVpn() {
        startService(Intent(this, TailscaleVpnService::class.java).setAction(TailscaleVpnService.ACTION_DISCONNECT))
    }

    private fun startVpnService() {
        ContextCompat.startForegroundService(this, Intent(this, TailscaleVpnService::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val initial = BackStackEntry(HomeScreen(SealedLightActivity(this)))
        backStack.add(initial)
        currentScreen.value = initial

        setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                val entry = currentScreen.value
                if (entry != null) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            CompositionLocalProvider(
                                LocalViewModelStoreOwner provides entry.viewModelStoreOwner,
                                content = { entry.screen.Content() },
                            )
                        }
                    }
                }
                val activeModal by LightModalManager.activeModal.collectAsState()
                activeModal?.Content()
            }
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = goBack()
            },
        )
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        currentScreen.value?.screen?.onKeyDown(keyCode, event) == true || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        currentScreen.value?.screen?.onKeyUp(keyCode, event) == true || super.onKeyUp(keyCode, event)

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean =
        currentScreen.value?.screen?.onKeyMultiple(keyCode, repeatCount, event) == true ||
            super.onKeyMultiple(keyCode, repeatCount, event)

    override fun onPause() {
        super.onPause()
        currentScreen.value?.screen?.notifyAppPause()
    }

    override fun onResume() {
        super.onResume()
        currentScreen.value?.screen?.notifyWillShow()
    }
}

class SealedLightContext(internal val androidContext: Context) {
    val filesDir: File by lazy { androidContext.filesDir }
}

/** Wrapper class to pass around an instance of LightActivity without exposing it to most
 *  screen code — matching the real SDK's own shape so every ported screen compiles unchanged. */
class SealedLightActivity(internal val activity: LightActivity)
