package com.lightscale.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SignInCodeTest {
    @Test
    fun takesTheCodeFromATailscaleSignInAddress() {
        assertEquals("gec18b8e34f58df28", signInCode("https://login.tailscale.com/a/gec18b8e34f58df28"))
        assertEquals("abc123", signInCode("https://login.tailscale.com/a/abc123/"))
    }

    @Test
    fun hasNoCodeForOtherAddresses() {
        assertNull(signInCode("https://headscale.example.com/register/mkey:abc"))
        assertNull(signInCode("https://login.tailscale.com/admin/machines"))
        assertNull(signInCode(""))
    }
}
