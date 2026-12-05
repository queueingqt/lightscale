# Proposal for the Light SDK

A draft to file with the SDK's maintainers. It has two requests: one small and
immediate, one larger.

## Why

Many people who self-host reach their servers over Tailscale, Headscale or a similar
private network. A Light Phone III has no browser and tools cannot run a VPN service, so
a tool that talks to a private server (a music player, for instance) has no way to
reach it unless the server is public.

A working reference exists: a Light SDK tool that joins a Tailscale or Headscale network
in userspace, with sign-in on the phone or on a second device. It builds against the
current SDK with two local edits (see [SDK-CONSTRAINTS.md](SDK-CONSTRAINTS.md)).

## Request 1: allowlist a userspace network engine

Add one dependency to `LightSdkPlugin.ALLOWED_DEPENDENCIES`: a network engine packaged
as an AAR and published to a public Maven repository.

| | |
|---|---|
| What it is | Tailscale's embeddable node library, packaged with gomobile |
| Licence | BSD 3-Clause |
| Size | About 8 MB as an AAR; one native library, about 21 MB unpacked, for arm64 only |
| Permissions needed | None beyond INTERNET (and CAMERA, for the QR scan) |
| Precedent | The allowlist already carries a native engine (an Anki backend) |
| Reproducibility | The engine is a small Go module with a pinned dependency graph; the AAR can be rebuilt from source with the repository's script |

Security properties of the reference tool, each covered by an automated test unless
noted:

- The node runs inside the tool's process. It cannot see or route any other app's
  traffic.
- Persistence goes only through an interface the tool implements on top of encrypted
  storage, so node keys are never written in plaintext.
- Auth keys are never persisted.
- The library's log upload is disabled and its log callbacks are discarded.
- Forwards bind to loopback only and to one configured destination.

**Verified on one Light Phone III** (debug build installed with adb): the engine starts
inside a tool's process, reaches the control service and obtains a sign-in address, and a
wrong key is rejected and cleaned up. The phone's owner then completed a sign-in from
another device. Getting there took two things from the host that an
Android app does not have by default: the list of network interfaces (Android blocks the
routing socket the Go runtime uses, so the tool passes Java's list instead) and a directory
for the library's log state. Both are handled inside the tool and need nothing from the SDK.
**Not yet verified:** signing in with a key.

## Request 2 (larger): a `vpn` capability

A tool cannot be a system VPN today. A capability modelled on `detached-audio` would
allow one without opening the manifest to arbitrary services:

- The Gradle plugin generates the VPN service declaration and marker, as it does for the
  audio service, so a tool never writes manifest entries.
- The SDK owns the service and the system consent dialog. The tool gets a narrow API:
  request permission, connect, disconnect, observe status.
- The tool supplies the tunnel implementation, or the SDK supplies an engine, which would
  make Request 1 unnecessary for tools that only need a VPN.

This is a sketch. It changes what LightOS lets a third-party tool do to the network, and
that is the maintainers' decision to shape.
