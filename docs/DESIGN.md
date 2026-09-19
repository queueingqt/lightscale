# Design

## Shape

Three layers, each with one job.

**Engine** (`engine/`, Go). A userspace Tailscale node built on Tailscale's embeddable
library and packaged for Android with gomobile. It runs inside the host process and
needs no VPN service. Its surface is small: `Start`, `Stop`, `Logout`, `Status`,
`PeersJSON`, `Reach`, `Forward`, `Unforward`, plus two callbacks the host implements:

- `Listener.OnState(state, detail)`: `stopped`, `starting`, `needs_login`,
  `needs_approval`, `connecting`, `connected`, `error`.
- `Listener.OnAuthURL(address)`: the sign-in address, when one is pending.

and one storage interface:

- `SecretStore.Load/Save`: the **only** place the engine persists anything.

**Controller** (`src/.../data/TailnetController.kt`). Owns the engine for the life of
the process. Screens come and go and each gets a fresh view model, so anything that must
outlive a screen lives here. It enforces the lifecycle rules below.

**Screens** (`src/.../*Screen.kt`). Home, auth key entry, QR scan, sign-in from another
device, advanced settings, devices, forwards, forward editor, connection test. Every
screen except Home has an on-screen back control, because the Light Phone III has no
gesture navigation.

## Signing in without a browser

The Light Phone III has no browser and a tool cannot open one, so the policy is:

1. **On the phone first.** An auth key, typed into a masked field or scanned from a QR
   code with the phone's camera. This is the default path and it is the only fully
   on-device method Tailscale offers: its identity providers are browser-based.
2. **Another device only when necessary**, and only when the user chooses it: there is
   no key, the identity provider needs a browser, or an administrator has to approve the
   device. The tool shows the sign-in address as a QR code and as plain text. It never
   tries to open a link.

Lifecycle rules the controller enforces:

- On a fresh install **nothing starts** until the user picks a method, so the tool
  never requests a sign-in address nobody asked for.
- A failed or cancelled **first** sign-in wipes any node state it created, so a mistyped
  key leaves nothing behind. A wrong key is only reported after the engine has started,
  by which point the library has already written a machine key; the controller stops the
  engine and erases that state when the rejection arrives. This path compiles but has not
  been exercised: it needs the native engine, which the JVM unit tests cannot load.
- A device that has signed in before reconnects whenever the tool opens, from its
  stored state, with no new sign-in.
- **Sign out** removes the device from the network, erases the vault and the settings,
  and deletes the encryption key. If the network cannot be reached, it still erases
  everything here and says the device must be removed in the admin console.
- Device name and control server are fixed while signed in; changing them means signing
  out first, because they decide how the device registers.

## Data at rest

| Data | Where | Protection |
|---|---|---|
| Node keys and profile | `vault/node/` | AES-256-GCM, key held in the Android Keystore, each entry bound to its own name |
| Settings: device name, control server, forwards | `vault/settings/` | same |
| Auth key | nowhere | Handed to the engine once and dropped. A test registers with a distinctive key and scans every stored entry for it. |
| Sign-in address | memory | Shown on screen, not logged, not persisted. See the note below. |
| Logs | nowhere | The library's log upload is switched off and both of its log callbacks are discarded. |
| Engine scratch directory | `engine-scratch/` | Disposable. Wiped on start and on stop; its log buffers are also deleted as soon as a login completes. |

Vault entries are named by a hash, so the names of stored items are not visible either,
and writes are atomic. A tampered entry, or one copied over another, fails
authentication instead of being accepted. Tests cover all of this, including a scan of
the stored files for the plaintext of a secret.

**Transient plaintext.** The node library keeps a log buffer in its scratch directory,
and that buffer can hold the sign-in address and peer names while a login is in
progress. The log buffers are deleted as soon as the login completes, and the whole
directory is wiped whenever the engine starts or stops. If the process is killed
mid-login, the leftovers remain until the next start wipes them. The library's log
identity file stays in the directory while the engine runs.

**Not protected.** Process memory (a JVM string cannot be zeroed, so an auth key lives
until it is collected); the screen while a key or address is showing; and forwards,
which are reachable by every app on the phone while they exist.

## Forwards

A forward listens on `127.0.0.1` at a chosen port and relays each connection to one
configured `host:port` on the network. It is bound to loopback only and to one
destination only. Loopback is shared by every app, so any app can use a forward while it
exists; the tool says so on the Forwards screen.

## Process lifetime

The node exists only while the tool's process does. The Light SDK's only foreground
service is the one behind audio playback, so a tool cannot keep itself alive in the
background any other way, and Android may pause or end the process. The tool reconnects
from stored state whenever it opens, without a new sign-in.

## What is tested

Automated, and passing:

- **Engine**, against a local control server, relay and STUN server, so nothing touches a
  real network: interactive sign-in through to a restart that needs no second sign-in;
  persistence only through the store, with no plaintext state file on disk; scratch
  directory wiped on stop; auth-key registration with no sign-in prompt shown; a wrong
  key reported as an explicit error; bytes carried through a forward between two nodes;
  reachability and peer listing; the auth key absent from stored state; input
  validation. All under the race detector.
- **Tool**: vault encryption, tamper and swap detection, no plaintext on disk, settings
  persistence, and input validation.

**Not yet verified:** behaviour on a device, screen rendering, the camera scan path,
and behaviour against the real control service. The engine and the tool both build
against the Light SDK and pass its policy checks, which is a compile-time result, not a
run-time one.
