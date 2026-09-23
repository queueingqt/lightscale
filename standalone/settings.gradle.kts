pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // engine/'s AAR (../scripts/engine.sh publish) and sdk:ui (light-sdk's own
        // :sdk:ui:publishToMavenLocal) — see app/build.gradle.kts.
        mavenLocal()
        // sdk:ui depends on light-keyboard, published here, not to Maven Central.
        maven { name = "JitPack"; url = uri("https://jitpack.io") }
    }
}

rootProject.name = "lightscale"

include(":app")
