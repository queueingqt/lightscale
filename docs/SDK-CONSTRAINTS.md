# What the Light SDK allows

Verified by reading the SDK source, against SDK commit `aa3e92e`. Paths are relative to
the SDK repository. Line numbers drift between versions; the file and symbol names are
the durable reference.

## Summary

- A tool **cannot** be a system VPN. The manifest is generated, the VPN permission is
  not allowed, and no capability offers one.
- A tool **can** embed a userspace network node, but only as an allowlisted Maven
  dependency. Developers may edit the allowlist locally; distribution needs the
  dependency allowlisted upstream.
- A tool **cannot** open a browser, so sign-in has to happen on the phone or on a second
  device.

## Details

| Question | Answer | Where |
|---|---|---|
| Can a tool declare a VPN service? | No. A hand-written `src/main/AndroidManifest.xml` fails the build, and the plugin generates the manifest from `lighttool.toml`. | `plugin/.../LightSdkPlugin.kt`, `validateNoUserManifest` |
| Is the VPN permission allowed? | No. The allowlist has 11 entries: INTERNET, ACCESS_NETWORK_STATE, WAKE_LOCK, VIBRATE, POST_NOTIFICATIONS, CAMERA, RECORD_AUDIO, READ_MEDIA_AUDIO, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, NFC. Anything else fails the build. | `plugin/.../LightToolMetadata.kt`, `LightToolPolicy.ALLOWED_PERMISSIONS` |
| Can a capability add a service? | The only capability is `detached-audio`, which adds a media playback service. | `LightToolPolicy.ALLOWED_CAPABILITIES`; `docs/design_decisions/detached_audio.md` |
| Can a tool start or bind services, or use raw platform contexts? | No. `startService`, `bindService`, `getSystemService` and imports of `Context`, `Intent` and `android.app.*` are rejected at build time. | `LightSdkPlugin.kt`, `BLOCKED_IMPORTS`, `BLOCKED_CODE_PATTERNS` |
| Can a tool open a browser? | No: `startActivity` and `Intent` are blocked and no permission covers it. | same |
| Can a tool depend on a native library? | Only as a Maven coordinate on the allowlist. File, jar and AAR dependencies are rejected because they bypass coordinate checks. A native artifact is already allowlisted: an Anki backend. | `LightSdkPlugin.kt`, `validateDeclaredDependencies`, `ALLOWED_DEPENDENCIES` |
| May a developer edit the allowlist? | Locally, yes; the SDK's own documentation says so. Tools that Light signs are compiled against the official plugin. | `docs/repo/README.md`, the `:plugin` section |
| Does a tool get a files directory? | Yes: `filesDir`, a preferences store, file sharing and connectivity state. No raw `Context`. | `sdk/client/.../LightActivity.kt`, `SealedLightContext` |
| Camera and QR scanning? | Yes: `LightQrCodeScanner`, with CAMERA declared. | `sdk/ui/.../LightQrCodeScanner.kt` |
| Background execution? | Only audio playback has a foreground service. A tool's process can otherwise be paused or ended. | `docs/design_decisions/detached_audio.md` |
| Does audio run inside the tool's process? | Yes: the service is declared without a separate process. | same |

## The dev-only edits

`scripts/sdk.sh prepare` makes two edits to an SDK checkout, never to this repository:

1. Adds the engine's coordinate to `ALLOWED_DEPENDENCIES`.
2. Adds `mavenLocal()` to the checkout's repositories, so Gradle finds the engine that
   `scripts/engine.sh publish` installed.

Together these let a development build resolve the engine. They do not make the tool
distributable through Light's pipeline; see [UPSTREAM-PROPOSAL.md](UPSTREAM-PROPOSAL.md).

## Consequences for the design

- **Userspace, not a VPN.** With no way to declare a VPN service, the node runs inside
  the tool's process and exposes the network to that process only.
- **Loopback forwards.** Other apps cannot use the node directly, so a forward relays a
  local port to a destination on the network.
- **Sign-in on the phone or a second device.** There is no browser to hand an address
  to, so the address is shown as a QR code and as text.
- **Two things Android withholds.** Android blocks the routing socket the engine's runtime
  uses to list network interfaces, and an app has no directory the library can find for its
  log state. The tool hands the library Java's interface list and a scratch directory; see
  [DESIGN.md](DESIGN.md), "Running on Android".
- **Reconnect on open.** With no way to stay alive in the background, the tool restores
  its node from encrypted state whenever it starts.
