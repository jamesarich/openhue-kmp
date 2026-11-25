# Security Policy

## Reporting a vulnerability

Report security issues privately by email to **contact@openhue.io**. Do not open a public issue
for a vulnerability. Include the library version, the platform and target, and the steps to
reproduce. Never include a real app key, client key, bridge id or IP address; redact them.

## Supported versions

Only the latest commit on `main` receives security fixes until a first release is published.

## Scope

These are security bugs in this library:

- `HueClient`, `pair` or `events()` accepting a TLS certificate that does not chain to one of the
  embedded Hue root CAs (`root-bridge` and `Hue Root CA 01`).
- A client pinned to a bridge id accepting a certificate whose CN is a different bridge id.
- An app key or client key appearing in logs, exception messages or `toString()` output. Library
  logging goes only to a `HueLogger` you supply, with keys masked; `AppCredentials`,
  `StoredBridge` and `HueEnvironment` redact keys in `toString()`.
- A credential store from `openhue-kmp-credentials` writing keys where other users or apps can
  read them, or falling back to weaker storage instead of throwing.
- A `BridgeTrustException` raised for something other than a TLS rejection by the library's own
  trust check, or a TLS rejection reported as anything else.
- The DTLS client in `openhue-kmp-entertainment` completing a handshake whose server Finished does
  not verify, acting on a record that does not authenticate, or reusing a nonce under one key.

Out of scope:

- `resolveBridgeId`, and `pair` or `HueClient` given an address without a bridge id, check the
  chain only on the first connection and then pin the CN they saw. A different bridge that also
  chains to a Hue root CA can answer that first connection. Pass the id from discovery when you
  have it.
- A `HueClient` built with a custom `HttpClientEngine` (as `FakeHueBridge` does) configures no TLS
  trust. Supplying an engine opts out of pinning.
- The bridge itself, the Hue cloud discovery service and the openhue-api specification. Report
  specification issues to [openhue-api](https://github.com/openhue/openhue-api).
- Keys your application stores outside `HueCredentialStore`. `FileCredentialStore` relies on file
  system permissions and does not encrypt.
- Environment variables. `OPENHUE_APP_KEY` is visible to the process owner in
  `/proc/<pid>/environ` and to child processes; use `OPENHUE_APP_KEY_FILE`.

## Credentials

- The app key authorizes every CLIP v2 call to the bridge until it is removed from the bridge.
  After a leak, remove it and pair again.
- The client key is the Entertainment API's DTLS pre-shared key. It cannot be read back from the
  bridge; losing it means pairing again.
- Kotlin strings cannot be wiped from memory, so keys live in memory as long as the objects that
  hold them.
