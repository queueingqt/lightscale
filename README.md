# Tailscale for the Light Phone III

A Light SDK tool that joins a Light Phone III to a Tailscale or Headscale network,
so the phone can reach servers on it.

The Light Phone III has no browser. Sign-in therefore happens **on the phone**
whenever the identity provider allows it, and on a second device only when it does
not.

## Signing in

| Method | Where it happens | Use it when |
|---|---|---|
| Auth key, typed | on the phone, in a masked field | you have a key (the default path) |
| Auth key, scanned | on the phone, with its camera | the key is on a screen or printout as a QR code |
| Another device | a phone or computer you already use | you have no key, your identity provider needs a browser, or a device needs approval |

On the other-device path the tool shows a QR code and the address as plain text. It
never tries to open anything itself.

Nothing starts on a fresh install until you pick a method, so the tool never asks the
network for a sign-in address you did not ask for.

## What it does once signed in

- Shows this device's address and the other devices on the network.
- **Forwards**: relays a loopback port on the phone to a device and port on the
  network, so an app that only speaks to a local address can reach a server there.
- **Test connection**: opens and closes a real connection to a device and port and
  reports how long it took.
- **Sign out**: removes the device from the network, erases everything this tool stores
  on the phone, and destroys the encryption key.

## How it works

The tool embeds a userspace Tailscale node (`engine/`, built on Tailscale's embeddable
library). It needs no VPN service and no permission beyond network access and the
camera: the node runs inside the tool's own process, and the network is exposed to that
process only.

See [docs/DESIGN.md](docs/DESIGN.md) for the architecture and
[docs/SDK-CONSTRAINTS.md](docs/SDK-CONSTRAINTS.md) for what the Light SDK does and does
not allow, with the evidence.

## Limits

Read these before relying on it.

1. **It is not a system VPN.** Only this tool, and apps that use a forward, can reach
   the network. A system VPN needs a capability the Light SDK does not offer.
2. **The node lives as long as the tool's process.** Android may pause or end a
   background process, and the SDK offers no way for a tool to prevent that other than
   audio playback. The tool reconnects, without a new sign-in, whenever it opens.
3. **Forwards are shared.** Loopback is open to every app on the phone, so any app can
   use a forward while it exists. A forward only ever reaches the one destination you
   configured.
4. **Building needs a local edit to the SDK's dependency allowlist.** That is allowed
   for development. Distributing through Light's own build and signing pipeline needs
   the engine allowlisted upstream; see [docs/UPSTREAM-PROPOSAL.md](docs/UPSTREAM-PROPOSAL.md).

## Data at rest

Nothing sensitive is written to disk as plaintext. Node keys, settings and forwards live
in an encrypted vault (AES-256-GCM, key held in the Android Keystore, each entry bound
to its own name). Auth keys are never stored. The library's log upload is disabled and
its log output is discarded. The full table, including what is not protected, is in
[docs/DESIGN.md](docs/DESIGN.md).

## Layout

| Path | What |
|---|---|
| `engine/` | The tailnet engine, in Go, packaged for Android with gomobile. Tested against a local control server. |
| `src/` | The tool: screens, the vault, and the controller around the engine. |
| `lighttool.toml`, `build.gradle.kts` | The tool's manifest and build file. |
| `scripts/` | `engine.sh` builds and publishes the engine; `sdk.sh` drives a Light SDK checkout. |
| `docs/` | Design, SDK constraints, build steps, and the upstream proposal. |

## Building

See [docs/BUILDING.md](docs/BUILDING.md).
