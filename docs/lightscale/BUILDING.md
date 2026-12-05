# Building

This repository is a copy of the Light SDK 0.4.2 tree with the LightScale tool in `tool/`,
the layout Light's tool builder requires (it needs `gradle.properties`, `settings.gradle.kts`
and the SDK modules at the root). The SDK modules are unmodified except for two edits
(below). The standalone VPN app is a separate Gradle build in `standalone/`.

## Prerequisites

- Go and gomobile (`go install golang.org/x/mobile/cmd/gomobile@latest`)
- An Android SDK (`ANDROID_HOME` set) with an NDK
- **JDK 21** for Gradle. Newer JDKs break the Android build.
- `adb` and a device or emulator, to install

## Steps

```
scripts/engine.sh test        # the engine's tests, with the race detector
scripts/engine.sh publish     # build the Android library, install it into the local Maven repository

./gradlew -DlightSdk.toolOnly=true :tool:testDebugUnitTest   # the tool's unit tests
./gradlew -DlightSdk.toolOnly=true :tool:assembleDebug        # the tool's debug APK
adb install -r tool/build/outputs/apk/debug/tool-debug.apk

cd standalone && ./gradlew :app:assembleDebug                 # the standalone VPN app
```

## The two SDK edits

1. `plugin/src/main/resources/com/thelightphone/plugin/allowed-dependencies.txt` lists the
   engine's Maven coordinate (`local.tsengine:tsengine`). Light's own build server does
   not, so a submission fails its dependency check until Light allowlists it.
2. `settings.gradle.kts` adds `mavenLocal()` so Gradle finds the engine that
   `engine.sh publish` installed.

See [SDK-CONSTRAINTS.md](SDK-CONSTRAINTS.md) for why they are needed.

## Signing

Debug builds are signed with the SDK's public dev key. Nothing in this repository holds a
private signing key or password.
