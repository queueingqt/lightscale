// Root build file for LightScale, the standalone app.
//
// This project does not depend on a Light SDK checkout at all — see ../README.md for
// why: the Light SDK's own build policy cannot grant a tool the VPN permission or a
// VpnService, which this app needs to reach the tailnet for every app on the device,
// not just itself. It still reuses ../engine unchanged (see ../scripts/engine.sh),
// since that package was already host-agnostic — it never assumed a VPN service or a
// Light SDK host to begin with.
plugins {
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
