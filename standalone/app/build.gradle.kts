// LightScale: a real android.net.VpnService joining a Light Phone III to a Tailscale or
// Headscale network, unlike ../../tool/src (the Light SDK tool this supersedes for anything that
// needs system-wide reach), which cannot declare one — see ../../docs/lightscale/SDK-CONSTRAINTS.md.
//
// The tsengine version below is hand-kept in sync with ../../engine/VERSION for now
// (0.2.0) — ../../scripts/engine.sh publish must be run after any engine/ change,
// before this app will pick it up. Worth scripting the substitution the way
// ../../tool/build.gradle.kts's own @ENGINE_VERSION@ placeholder does, once this app's
// build has settled down.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.lightscale.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lightscale.app"
        minSdk = 34 // the engine AAR is gomobile-built with -androidapi 34 (see ../../scripts/engine.sh); matches the Light SDK tool's own minSdk too.
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        // The tailnet engine ships a native library for arm64 only (see engine/VERSION and
        // scripts/engine.sh's gomobile invocation).
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Debug-signed on purpose: this app is sideloaded (adb install), the same as every
    // other build this whole project has produced so far, not distributed through a
    // store. See ../../docs/lightscale/BUILDING.md.
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // sdk:ui (light-sdk's own :sdk:ui:publishToMavenLocal) — every ported screen
    // (../../tool/src's own HomeScreen.kt etc., copied in unchanged) is built against this. It
    // exposes compose-bom/ui/foundation/material3/runtime and light-keyboard as `api`, so
    // none of those need declaring again here.
    implementation("com.thelightphone:sdk-ui:0.4.2")
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.compose.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing.core) // QrCode.kt draws the "sign in from another device" QR itself.
    // The embedded tailnet engine (../../engine), published to the local Maven
    // repository by ../../scripts/engine.sh publish.
    implementation("local.tsengine:tsengine:0.3.2")

    testImplementation(libs.kotlin.test)
}
