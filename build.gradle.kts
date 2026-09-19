// Module build file for the Tailscale Light Phone III tool.
//
// This module is not independently buildable: it is the payload that scripts/sdk.sh
// places into a light-sdk checkout as its `tool/` module, so that it can resolve
// `project(":sdk:...")` and the checkout's root Gradle setup (version catalog and the
// `light-sdk` plugin). See docs/BUILDING.md.
//
// `@ENGINE_VERSION@` is replaced by scripts/sdk.sh with the contents of engine/VERSION.

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.light.sdk)
}

android {
    compileSdk = rootProject.ext["compileSdk"] as Int

    defaultConfig {
        // applicationId / versionCode / versionName come from lighttool.toml.
        minSdk = rootProject.ext["minSdk"] as Int
        targetSdk = rootProject.ext["targetSdk"] as Int
        manifestPlaceholders["sdkVersion"] = property("sdkVersion") as String

        // The tailnet engine ships a native library for the Light Phone III's
        // architecture only.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    lint {
        warningsAsErrors = false
        error += "RestrictedApi"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(rootProject.ext["jvmTarget"] as String)
        targetCompatibility = JavaVersion.toVersion(rootProject.ext["jvmTarget"] as String)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(rootProject.ext["jvmTarget"] as String))
    }
}

dependencies {
    implementation(project(":sdk:client"))
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)
    // Draws the sign-in QR code. Allowlisted by the SDK's dependency policy.
    implementation(libs.zxing.core)
    // The embedded tailnet engine (engine/), published to the local Maven repository
    // by scripts/engine.sh.
    implementation("local.tsengine:tsengine:@ENGINE_VERSION@")

    testImplementation(libs.kotlin.test)
}
