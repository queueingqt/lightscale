# LightScale

Joins a Light Phone III to a Tailscale or Headscale network, so the phone (and, with
the standalone app below, every app on it) can reach servers there.

Two things live here, because the Light SDK cannot grant a tool a real VPN — see
[docs/lightscale/SDK-CONSTRAINTS.md](docs/lightscale/SDK-CONSTRAINTS.md) for the evidence, and
[docs/lightscale/UPSTREAM-PROPOSAL.md](docs/lightscale/UPSTREAM-PROPOSAL.md) for the request filed over that:

| | Where | Reaches |
|---|---|---|
| **LightScale**, the standalone app | [`standalone/`](standalone/) | Every app on the device, through a real `android.net.VpnService` |
| The Light SDK tool | [`tool/`](tool/) | Only itself and apps using one of its Forwards |

Both embed the same engine ([`engine/`](engine/), Go, built on Tailscale's own
embeddable library) and share its userspace-only mode; the standalone app additionally
hands the engine a real tun interface once it is signed in — see
[docs/lightscale/DESIGN.md](docs/lightscale/DESIGN.md).

The Light Phone III has no browser. Sign-in therefore happens **on the phone**
whenever the identity provider allows it, and on a second device only when it does
not.

## Signing in

| Method | Where it happens | Use it when |
|---|---|---|
| Auth key, typed | on the phone, in a masked field | you have a key (the default path) |
| Auth key, scanned | on the phone, with its camera | the key is on a screen or printout as a QR code |
| Another device | a phone or computer you already use | you have no key, your identity provider needs a browser, or a device needs approval |

On the other-device path the app shows a QR code and the address as plain text. It
never tries to open anything itself.

Nothing starts on a fresh install until you pick a method, so it never asks the
network for a sign-in address you did not ask for.

## What LightScale does once signed in

- **Connect**: brings the tailnet up as a real network interface — every app on the
  device reaches it directly, the same as the official Tailscale app. IPv4 only for
  now; see [`standalone/app/.../TailscaleVpnService.kt`](standalone/app/src/main/kotlin/com/lightscale/app/TailscaleVpnService.kt)'s
  own doc for why.
- **Connect on startup**: optionally brings the VPN up again on boot, once you have
  connected at least once and granted the system's VPN consent — see
  [`BootReceiver.kt`](standalone/app/src/main/kotlin/com/lightscale/app/BootReceiver.kt).
- Shows this device's address and how many other devices on the network are online.
- **Sign out**: removes the device from the network, erases everything the app stores
  on the phone, and destroys the encryption key.

The Light SDK tool (`tool/`) additionally has **Forwards** (relaying a loopback port to
a device and port on the network) and a **Test connection** screen — worth keeping for
Light's own tool ecosystem, or anywhere a userspace-only, no-VPN-permission footprint
is what's wanted instead.

## Limits

Read these before relying on either.

1. **The Light SDK tool is not a system VPN and cannot become one.** Only it, and apps
   using one of its Forwards, can reach the network through it — see
   [docs/lightscale/SDK-CONSTRAINTS.md](docs/lightscale/SDK-CONSTRAINTS.md) for exactly what the Light SDK
   blocks and why. LightScale, the standalone app, exists because of this limit, not
   despite it.
2. **The Light SDK tool's node lives only as long as its process.** Android may pause
   or end a background process, and the SDK offers no way for a tool to prevent that
   other than audio playback. It reconnects, without a new sign-in, whenever it opens.
   LightScale does not have this limit: it is a real foreground `VpnService`.

## Data at rest

Nothing sensitive is written to disk as plaintext, in either app. Node keys, settings
and (for the Light SDK tool) forwards live in an encrypted vault (AES-256-GCM, key held
in the Android Keystore, each entry bound to its own name). Auth keys are never stored.
The library's log upload is disabled and its log output is discarded. The full table,
including what is not protected, is in [docs/lightscale/DESIGN.md](docs/lightscale/DESIGN.md).

## Layout

| Path | What |
|---|---|
| `engine/` | The tailnet engine, in Go, packaged for Android with gomobile. Tested against a local control server, and (androidtun.go) against a real device. Shared by both apps. |
| `standalone/` | **LightScale**, the standalone app: its own Gradle project, independent of any Light SDK checkout. |
| `tool/` | The Light SDK tool: `tool/src/` (screens, the vault, and the controller around the engine), plus its manifest `tool/lighttool.toml` and build file `tool/build.gradle.kts`. |
| `scripts/` | `engine.sh` builds and publishes the engine. |
| `docs/lightscale/` | Design, SDK constraints, build steps, and the upstream proposal. |
| everything else at the root | An unmodified copy of the Light SDK 0.4.2 (`sdk/`, `plugin/`, `signer/`, `builder/`, ...; licence in `LICENSE-light-sdk`), because Light's builder needs the tool inside an SDK tree. Two local edits: `mavenLocal()` in `settings.gradle.kts` and the engine on the plugin's dependency allowlist. |

## Building

See [docs/lightscale/BUILDING.md](docs/lightscale/BUILDING.md).
