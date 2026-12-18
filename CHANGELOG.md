# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- The sample CLI can stream local and remote CPU utilization to an entertainment area with `workload`.

- `openhue-kmp-entertainment` and `openhue-kmp-mcp` are experimental, optional modules.
- `openhue-kmp-entertainment`: `FrameSource` and `FrameSink`, `EntertainmentStream.play` and
  `HueConnection.streamFrames` to drive a stream from pluggable colors, and the built-in sources
  `FrameSources.solid`, `perChannel`, `colorCycle` and `breathe`.
- `openhue-kmp-syncbox`: an experimental, optional client for the Hue HDMI Sync Box's local API
  (registration, state, mode, HDMI input and entertainment area), on JVM, Android, iOS and macOS.
  Registration, `state()` and execution updates are verified against an HSB2 on firmware `3.6.0`;
  `selectHueArea` and `withSyncPaused` area release remain unverified.
- `openhue-kmp`: `lightPut` and `groupedLightPut` DSL builders, `HueHome` convenience helpers
  (`turnOn`, `turnOff`, `setColor`, `setColorTemperature`, `groupedLightId`, `setRoomOn`,
  `toggleRoom`, `setRoomBrightness`, `lightByName`, `roomByName`, `zoneByName`, `sceneByName`), and
  `HueApiException` status helpers (`isUnauthorized`, `isNotFound`, `isRateLimited`).

- Models and endpoints generated from openhue-api `1.2+0871765` for every CLIP v2 resource, with open
  enums and a `HueResource` type that decodes unknown resources to `HueResource.Unknown`.
- `HueColor`, converting color names, hex and RGB to Hue xy and clamping to a light's gamut.
- `resourceTypes`, addressing every resource type by its `type` string, with request bodies checked
  against the spec.
- `HueClient`, which trusts only the Hue root CAs and pins the bridge id from the certificate CN
  on JVM, Android, iOS and macOS.
- Bridge discovery over mDNS and `discovery.meethue.com`, `resolveBridgeId`, and link-button
  pairing with `pair`.
- `events()`, the eventstream as a `Flow` that reconnects with backoff, resumes from the last
  event id and emits `ResyncNeeded` when events may have been lost.
- `HueHome`, a convenience layer for rooms, zones, scenes, devices and common light actions.
- `FakeHueBridge` in `openhue-kmp-testing`, an in-memory bridge for unit tests, with pairing,
  `/api/0/config`, `/auth/v1`, key revocation and entertainment `start`/`stop`.
- `openhue-kmp-entertainment`: Entertainment API streaming with `streamEntertainment`, over a
  DTLS 1.2 PSK client in common code, and `HueClient.applicationId()` in the core.
- `connectToBridge`, which picks the bridge, reuses stored credentials or pairs once, checks the
  key and reports progress through `ConnectState`.
- `HueCredentialStore` with in-memory and environment stores, and `openhue-kmp-credentials` with
  Android Keystore, Apple Keychain and owner-only file stores. `verifyCredentialStoreContract`
  checks custom stores.
- `HueEnvironment`, configuration from `OPENHUE_*` variables with `_FILE` variants for keys.
- `HueClientConfig` for timeouts, a test engine and redacted logging through `HueLogger`.
- `HueException`, the base of every library failure, with `BridgeTrustException`,
  `HueTransportException`, `HueProtocolException`, `BridgeNotFoundException` and
  `HueCredentialStoreException`.
- `openhue-kmp-mcp` and `openhue-mcp-server`: an MCP server, on the MCP Kotlin SDK, with full
  control of lights, scenes, smart scenes, rooms, zones, devices, sensors, automations and
  entertainment areas, generic tools for every other resource type, resources kept current from
  the event stream, stdio and token-protected Streamable HTTP on 127.0.0.1.
- Samples: a JVM command-line client (including `syncbox` commands) and an Android app that checks bridge TLS on a device.
