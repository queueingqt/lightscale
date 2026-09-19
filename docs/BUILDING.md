# Building

This repository is not buildable on its own. A Light SDK tool is compiled inside a
checkout of the Light SDK, which supplies the version catalog, the `light-sdk` Gradle
plugin and the client libraries. `scripts/sdk.sh` automates the steps below.

## Prerequisites

- Go and gomobile (`go install golang.org/x/mobile/cmd/gomobile@latest`)
- An Android SDK (`ANDROID_HOME` set) with an NDK
- **JDK 21** for Gradle. Newer JDKs break the Android build. `sdk.sh` finds one on
  macOS; otherwise set `JAVA_HOME`.
- A checkout of the Light SDK, or a source to clone one from (`LIGHT_SDK_SOURCE`)
- `adb` and a device or emulator, to install

## Steps

```
scripts/engine.sh test        # the engine's tests, with the race detector
scripts/engine.sh publish     # build the Android library, install it into the local Maven repository

scripts/sdk.sh prepare        # one-time: dev-only edits to the SDK checkout (below)
scripts/sdk.sh test           # sync, then the tool's unit tests
scripts/sdk.sh build          # sync, then the debug APK
scripts/sdk.sh install        # adb install
```

The SDK checkout defaults to a sibling directory of this repository named
`light-sdk-tailscale`. Use `TAILSCALE_SDK_DIR` to put it elsewhere. Keep it separate
from any checkout you build other tools in: `sync` replaces its `tool/` module.

## The dev-only SDK edits

`sdk.sh prepare` makes two edits to the SDK checkout, never to this repository:

1. It adds the engine's Maven coordinate to the SDK's dependency allowlist
   (`LightSdkPlugin.kt`). The SDK's documentation says the allowlists may be edited
   locally for development.
2. It adds `mavenLocal()` to the checkout's repositories so Gradle finds the engine that
   `engine.sh publish` installed.

Both are idempotent. See [SDK-CONSTRAINTS.md](SDK-CONSTRAINTS.md) for why they are
needed.

## Signing

Debug builds are signed with the local debug key, which is enough for `adb install`.
Nothing in this repository holds a signing key or password.
