# OpenHue KMP

A Kotlin Multiplatform client for the Philips Hue bridge CLIP v2 API, generated from the
[OpenHue API](https://github.com/openhue/openhue-api) specification.

[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Platforms](https://img.shields.io/badge/platforms-JVM%20%7C%20Android%20%7C%20iOS%20%7C%20macOS-lightgrey.svg)](#features)

Status: experimental. Nothing is published to a remote repository yet and the API will change.

## Features

- **Full CLIP v2 coverage.** Models and endpoints are generated from openhue-api `1.2+0871765`
  (`main` after 1.2), one endpoint group per resource type (`client.lights`, `client.scenes`, ...).
- **Lenient decoding.** Unknown enum values, unknown resource types and extra fields decode
  without failing and keep their original values.
- **Pinned TLS on every target.** The client trusts only the Hue root CAs and checks the
  certificate CN against the bridge id. There is no trust-all mode.
- **One-call connect.** `connectToBridge` finds the bridge, reuses stored credentials or pairs
  once, and checks that the key still works.
- **Secure credential storage.** Android Keystore, Apple Keychain and an owner-only file on the
  JVM, behind one `HueCredentialStore` interface.
- **Configuration from the environment.** `OPENHUE_*` variables, with `_FILE` variants that keep
  keys out of the process environment.
- **Safe by default.** Keys never appear in logs, exception messages or `toString`, and every
  failure is a `HueException`.
- **Discovery and pairing.** mDNS and `discovery.meethue.com`, plus link-button pairing.
- **Events as a `Flow`.** The eventstream reconnects, resumes from the last event id and tells
  you when to refetch.
- **`HueHome`.** A thin convenience layer for rooms, zones, scenes and common light actions.
- **`FakeHueBridge`.** An in-memory bridge for your own unit tests.
- **Entertainment streaming (experimental, optional module).** Drive an entertainment area at 50 frames a second over the
  Entertainment API, with a DTLS 1.2 PSK client written in common Kotlin.
- **MCP server (experimental, optional module).** Lets AI assistants read and control lights through the Model Context Protocol.
- **Targets:** `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`.

## Modules

| Module | Artifact | Status | Targets | Purpose |
|---|---|---|---|---|
| `openhue` | `io.openhue:openhue-kmp` | Core | JVM, Android, iOS, macOS | Generated CLIP v2 endpoints & models, `HueClient`, `HueHome`, `HueColor`, discovery, pairing, events |
| `openhue-credentials` | `io.openhue:openhue-kmp-credentials` | Core | JVM, Android, iOS, macOS | `AndroidKeystoreCredentialStore`, `KeychainCredentialStore`, `FileCredentialStore` |
| `openhue-testing` | `io.openhue:openhue-kmp-testing` | Core | JVM, Android, iOS, macOS | `FakeHueBridge` Ktor engine and `verifyCredentialStoreContract` |
| `openhue-entertainment` | `io.openhue:openhue-kmp-entertainment` | Experimental | JVM, Android, iOS, macOS | 50 FPS DTLS 1.2 PSK entertainment streaming and `FrameSource`s |
| `openhue-syncbox` | `io.openhue:openhue-kmp-syncbox` | Experimental | JVM, Android, iOS, macOS | Hue Play HDMI Sync Box local HTTPS API client |
| `openhue-mcp` | `io.openhue:openhue-kmp-mcp` | Experimental | JVM, Android, macOS | Embeddable MCP server over `HueClient` (iOS unsupported by MCP SDK) |
| `openhue-mcp-server` | — (runnable JAR) | Experimental | JVM | Standalone MCP server (stdio / Streamable HTTP) |

## Installation

Requirements: Kotlin 2.5, Android `minSdk` 26, and a Hue bridge reachable on your network.

The library is not on Maven Central yet. Publish it to your local Maven repository from a clone of
this repository:

```sh
./kotlin publish mavenLocal $(scripts/library-modules.sh)
```
With the [Kotlin Toolchain](https://kotlin-toolchain.org), in `module.yaml`:

```yaml
repositories:
  - url: mavenLocal

dependencies:
  - io.openhue:openhue-kmp:0.0.1-SNAPSHOT
  - io.openhue:openhue-kmp-credentials:0.0.1-SNAPSHOT   # optional: secure credential stores
  # - io.openhue:openhue-kmp-entertainment:0.0.1-SNAPSHOT # optional: 50 FPS entertainment streaming
  # - io.openhue:openhue-kmp-syncbox:0.0.1-SNAPSHOT       # optional: Hue HDMI Sync Box control
  # - io.openhue:openhue-kmp-mcp:0.0.1-SNAPSHOT           # optional: embeddable MCP server

test-dependencies:
  - io.openhue:openhue-kmp-testing:0.0.1-SNAPSHOT
```

With Gradle:

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
    google()
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("io.openhue:openhue-kmp:0.0.1-SNAPSHOT")
            implementation("io.openhue:openhue-kmp-credentials:0.0.1-SNAPSHOT") // optional
            // implementation("io.openhue:openhue-kmp-entertainment:0.0.1-SNAPSHOT") // optional
            // implementation("io.openhue:openhue-kmp-syncbox:0.0.1-SNAPSHOT") // optional
            // implementation("io.openhue:openhue-kmp-mcp:0.0.1-SNAPSHOT") // optional
        }
        commonTest.dependencies {
            implementation("io.openhue:openhue-kmp-testing:0.0.1-SNAPSHOT")
        }
    }
}
```

## Quick Start

### Connect

`connectToBridge` does the whole flow: it finds the bridge, reuses the credentials in the store or
pairs and stores new ones, and checks that they work. Show `PressLinkButton` to the user.

```kotlin
val store = KeychainCredentialStore()          // or AndroidKeystoreCredentialStore(context), FileCredentialStore()
connectToBridge(store, deviceType = "my-app#phone", onState = { state ->
    if (state is ConnectState.PressLinkButton) showPrompt("Press the link button on your Hue bridge")
}).use { connection ->
    val lights = connection.client.lights.list()
}
```

With one bridge stored, it connects without discovery. With several bridges on the network, the
ones you have credentials for come first and `selectBridge` picks. A key the bridge revoked is
dropped and paired again once.

### Discover and pair by hand

Press the bridge's link button, then call `pair` within 30 seconds. Keep the keys secret.

```kotlin
val bridge = discoverBridges().first()
val address = BridgeAddress(bridge.host, bridge.port, bridgeId = bridge.id)
val credentials = pair(address, deviceType = "my-app#phone")
```

`discoverBridges` merges mDNS (`_hue._tcp`) and `discovery.meethue.com`. On Android, call
`initHueAndroid(context)` first. For an address typed in by hand, `resolveBridgeId(host)` reads
the bridge id.

### `HueClient`, `HueHome` and builders

`HueClient` trusts only the Hue root CAs and requires the certificate CN to equal the bridge id
(ignoring case). With no id it pins the first bridge it reaches. Every endpoint group is a property.

```kotlin
HueClient(address, credentials.appKey).use { client ->
    val lights = client.lights.list()
    client.lights.update(
        lights.first().id,
        lightPut {
            on = true
            brightness = 40.0
            colorName("amber", gamut = lights.first().color?.gamut)
            transitionDuration = 500.milliseconds
        },
    )

    val home = HueHome(client)
    val kitchen = home.roomByName("Kitchen") ?: error("Kitchen not found")
    home.setRoomOn(kitchen, true)
    home.lightsIn(kitchen).forEach { home.toggle(it.id) }
}
```

`lightPut { ... }` and `groupedLightPut { ... }` populate only the fields you assign, leaving every
other field `null` so omitted settings on the bridge are preserved.

Writes return `HueWriteResult`. When the bridge answers with both `data` and `errors`, the errors
come back as warnings instead of throwing. An error status, or `errors` with no `data`, throws
`HueApiException`. Resource types this spec does not know decode to `HueResource.Unknown` with
their JSON intact.

### Colors (`HueColor`)

`HueColor` converts sRGB and named colors into the CIE 1931 `xy` coordinates the bridge expects,
clamps colors to a light's gamut triangle, and converts between Kelvin and mirek:

```kotlin
val xy = HueColor.fromHex("#ff8800")                  // or HueColor.fromRgb(255, 136, 0), HueColor.named("sky")
val clamped = light.color?.gamut?.let { HueColor.clampToGamut(xy, it) } ?: xy
home.setColor(light, xy)                              // clamps automatically when the light reports a gamut
home.setColorTemperature(light.id, kelvin = 2700)     // or HueColor.kelvinToMirek(2700) / mirekToKelvin(370)
```

### Platform setup

- **Android:** call `initHueAndroid(context)` once (for example in `Application.onCreate()`) before
  calling `discoverBridges()` or `connectToBridge()`. Declare `android.permission.INTERNET`, and
  declare `android.permission.CHANGE_WIFI_MULTICAST_STATE` for mDNS bridge discovery.
- **iOS and macOS:** add `NSLocalNetworkUsageDescription` and `NSBonjourServices` containing
  `_hue._tcp` to `Info.plist` so local mDNS discovery can browse for bridges.

### Events

```kotlin
client.events().collect { event ->
    when (event) {
        is HueEvent.Batch -> event.resources.forEach { println("${event.type.value} ${it.type} ${it.id}") }
        HueEvent.ResyncNeeded -> reloadEverything()
    }
}
```

A dropped stream reconnects with backoff (1 s up to 30 s) and resumes from the last event id.
`ResyncNeeded` comes first on reconnect when there is no event id to resume from yet, or when no
event has arrived for longer than `resyncAfter` (2 minutes) since the first drop, since the bridge
may have dropped events. Any HTTP error status ends the flow with `HueApiException`, and a TLS
rejection (wrong bridge id or untrusted certificate) ends it with `BridgeTrustException`.

## Credentials and configuration

### Stores

| Store | Where | Protection |
|---|---|---|
| `AndroidKeystoreCredentialStore(context)` | Android | AES-256-GCM key in the Android Keystore; file excluded from backups |
| `KeychainCredentialStore()` | iOS, macOS | Keychain item; on iOS readable after first unlock, this device only |
| `FileCredentialStore()` | JVM | Owner-only file (`600` in a `700` directory), not encrypted |
| `InMemoryCredentialStore()` | all | Nothing is persisted |
| `EnvironmentCredentialStore(env)` | all | Read-only, from `HueEnvironment` |

The first three live in `io.openhue:openhue-kmp-credentials`. A store never falls back to weaker
storage: failures throw `HueCredentialStoreException`. Writing your own store? Run
`verifyCredentialStoreContract(store)` from `openhue-kmp-testing` in its tests.

### Environment

For servers, CLIs and CI, `HueEnvironment.fromEnv()` reads `OPENHUE_BRIDGE_HOST`,
`OPENHUE_BRIDGE_PORT`, `OPENHUE_BRIDGE_ID`, `OPENHUE_APP_KEY` and `OPENHUE_CLIENT_KEY`. Prefer
`OPENHUE_APP_KEY_FILE` and `OPENHUE_CLIENT_KEY_FILE`, which name a file holding the key: values
in the process environment are visible in `/proc/<pid>/environ` and to child processes.

```kotlin
val env = checkNotNull(HueEnvironment.fromEnv())
connectToBridge(EnvironmentCredentialStore(env), "my-service#prod", bridge = env.toBridgeAddress())
```

With environment credentials, a revoked key throws instead of pairing again.

### Client settings and logging

```kotlin
HueClient(address, credentials) {
    connectTimeout = 5.seconds
    requestTimeout = 20.seconds
    logger = HueLogger { level, message -> println("[$level] $message") }
    logLevel = HueLogLevel.HEADERS
}
```

Every log line has the app key, the client key and key fields in JSON masked. Bridge ids and hosts
appear only at `HEADERS` and above, and event stream bodies are never logged.

### Errors

Every network, TLS, decoding and credential-store failure is a `HueException`:

- `HueApiException`: the bridge answered with an error (`isUnauthorized`, `isNotFound`, `isRateLimited`).
- `BridgeTrustException`: TLS rejected the bridge, with the expected and presented bridge ids.
- `HueTransportException`: the bridge could not be reached.
- `HueProtocolException`: the bridge's answer could not be decoded.
- `LinkButtonNotPressedException`, `BridgeNotFoundException` and `HueCredentialStoreException`.

Messages never contain keys, bridge ids or hosts.

### Testing with `FakeHueBridge`

`io.openhue:openhue-kmp-testing` provides an in-memory bridge that runs as a Ktor engine.

```kotlin
val bridge = FakeHueBridge(seed = listOf(lightJson))
val client = bridge.client()
client.lights.update(id, LightPut(on = On(on = false)))   // deep-merged into the stored JSON
bridge.emit(batchJson)                                     // reaches client.events()
```

`GET`, `PUT`, `POST` and `DELETE` work on the store, recorded fixtures seed it as they are, and
`bridge.requests` lists every request. It pairs once `pressLinkButton()` is called, and
`revokeKeys()` makes it reject the keys it issued, so `connectToBridge` flows can be tested end to
end. An entertainment area's `start` and `stop` change its `status` as on a real bridge, and
`endStream(id)` ends a stream the way another app would.

## Entertainment streaming

`io.openhue:openhue-kmp-entertainment` streams colors to an entertainment area, the way the Hue
Sync apps do. It needs the client key that `pair` and `connectToBridge` request.

```kotlin
connection.streamEntertainment(areaId) {
    channels.forEach { set(it.id, red = 1.0, green = 0.2, blue = 0.0) }
    delay(5.seconds)                       // lights follow while the block runs
}                                          // then the session closes and the area stops
```

The library sends every channel's latest color 50 times a second, so set colors whenever they
change. The area is started and stopped for you, even on cancellation. A `HueStreamException`
says why a stream could not start or ended early: no client key, another app streaming, a failed
handshake, or the bridge ending it. Each channel has a position (`x` left to right, `y` back to
front) for mapping screen regions or effects to lights.

The DTLS client speaks only what the bridge needs (DTLS 1.2, PSK, `TLS_PSK_WITH_AES_128_GCM_SHA256`)
on top of [cryptography-kotlin](https://github.com/whyoleg/cryptography-kotlin) primitives, so the
same code runs on every target. Fast flashing can trigger seizures: keep effects gentle.

### CPU workload scene

The JVM sample CLI colors lights by host CPU usage. Set `OPENHUE_WORKLOAD_AREA` to the
entertainment area name (default `Basement`) and `OPENHUE_LOCAL_HOST` to the local machine's
label (default `MacBook`). Other labels must be Linux SSH aliases reachable without a password
prompt. The CLI reads their CPU counters from `/proc/stat` over persistent SSH connections.

Create `~/.config/openhue-kmp/workload.txt` with one line per channel. Use the entertainment
service ID from `channels[].members[0].service.rid`, followed by a host label and an optional
description. Each channel must have exactly one member and a distinct service ID.

```text
<service-id-1> MacBook Desk lamp
<service-id-2> server Floor lamp
```

Run `./kotlin run -m cli -- workload 300` for five minutes. The scene samples every 250 ms.
Colors move from blue through teal and amber to red, reaching 90% of a step up in 600 ms
or a step down in 2.5 seconds. After eight seconds without a remote sample, its lights
fade to neutral. The command refuses to start while another area is streaming.

### Frame sources

A `FrameSource` produces the colors of a stream, so an effect or your own input plugs in without
touching the stream. `play` runs one on an open stream, and the library sends the result.

```kotlin
connection.streamEntertainment(areaId) {
    // A rainbow that travels across the room, one lap every 20 seconds.
    withTimeout(1.minutes) { play(FrameSources.colorCycle(period = 20.seconds, spread = 0.5)) }
}

connection.streamFrames(areaId, FrameSources.breathe(Rgb(1.0, 0.4, 0.1), period = 6.seconds))
```

Built in: `solid`, `perChannel`, `colorCycle` and `breathe`. The effects refuse a period under one
second, because fast flashing can trigger seizures. Implement `FrameSource` to render anything
else; its `render` may suspend to wait for input. Screen and audio capture are platform APIs and
are left to the app. Signify's Entertainment terms forbid syncing lights to DRM-protected video.

## HDMI Sync Box (experimental)

`io.openhue:openhue-kmp-syncbox` controls a Hue HDMI Sync Box over its local HTTPS API on JVM,
Android, iOS and macOS (`OkHttp` on JVM/Android and `Darwin` on Apple pin the box's self-signed
certificate by SHA-256 fingerprint).

**Partially verified.** Registration, `state()`, and execution updates (`PUT /api/v1/execution`) were
verified against an HSB2 on firmware `3.6.0` (API level `15`). `selectHueArea` and whether
`withSyncPaused` releases an entertainment area follow third-party clients and remain unverified
against real hardware.

```kotlin
// The user holds the box's button while this polls.
val registration = registerSyncBox(SyncBoxAddress("192.168.1.30"), appName = "my-app", instanceName = "phone")

SyncBoxClient(SyncBoxAddress("192.168.1.30"), registration.accessToken, registration.certificateFingerprint).use { box ->
    println(box.state().execution?.mode)
    box.setMode(SyncMode.Game)
    box.setHdmiSource(HdmiSource.Input2)
    box.selectHueArea(areaId)               // the entertainment configuration the box syncs to
}
```

You can also try it from the CLI sample: `./kotlin run -m cli -- syncbox register <host>`, then
`syncbox state`, `syncbox on`, `syncbox off`, `syncbox sync on`, `syncbox mode <mode>`, or
`syncbox input <input1..4>`.

Store the access token and fingerprint like an app key. The first certificate seen at registration
is trusted, so register on a network you trust. `states()` polls the box as a `Flow`, because no
push channel is known.

A box that is syncing to an area holds it, so your own stream to that area fails as busy.
`box.withSyncPaused { ... }` switches sync off around a block and back on afterwards. Whether
switching it off releases the area is inferred, not verified. The library cannot read what a sync
is showing, and discovery of boxes is not included.

## MCP server

`openhue-mcp-server` lets an AI assistant read and control your lights over the
[Model Context Protocol](https://modelcontextprotocol.io). It is built on the official MCP Kotlin
SDK and the `io.openhue:openhue-kmp-mcp` library, which you can also embed with
`hueMcpServer(client)`.

```sh
./kotlin package -m openhue-mcp-server
claude mcp add openhue -- java -jar "$PWD/build/tasks/_openhue-mcp-server_executableJarJvm/openhue-mcp-server-jvm-executable.jar"
```

It takes the bridge from the `OPENHUE_*` environment variables, else from the single bridge in
`FileCredentialStore` (pair first with `./kotlin run -m cli -- pair`). It never pairs over MCP.

Tools take ids or names, and a name two things share is refused with both ids.

- Lights: `set_light`, `set_group` (a room or zone) and `set_all_lights` take every state field
  the bridge has: on, brightness and brightness steps, color as a name, hex or CIE xy, color
  temperature in mirek or kelvin, transition time, effects such as `sparkle`, sunrise and sunset,
  alerts, signals, gradients and power-on behavior. Named and hex colors set the hue; brightness is
  separate.
- Scenes: list, activate (with `dynamic_palette`, transition and brightness), create from how a room
  looks now or from given states, update, delete; smart scenes too.
- Rooms and zones: list with their lights and state, create, rename, add and remove lights, delete.
- Devices: list with product, battery and connection, identify, rename, remove, search for new ones.
- Sensors (motion, temperature, lux, contact, buttons, batteries), automations and entertainment
  areas: read them, turn sensors and automations on or off, stop a streaming area.
- Everything else: `list_resources`, `get_resource`, `update_resource`, `create_resource` and
  `delete_resource` reach every resource type, with bodies checked against the spec's field names.
- Resources `hue://lights`, `hue://rooms`, `hue://scenes` and `hue://light/{id}`. Changes from the
  bridge's event stream go out as `resources/updated` to every session.

Deletes, raw writes and `set_all_lights` need `confirm: true`. Writes to the Matter, HomeKit,
Zigbee and firmware update resources can reset or disconnect the home, so they are
refused unless the server runs with `--allow-admin` (`HueMcpOptions(allowAdministration = true)`).
Automations and entertainment areas are created in the Hue app; the spec has no way to create them.

Results never contain the app key. `--http <port>` serves Streamable HTTP on 127.0.0.1 and
requires `OPENHUE_MCP_TOKEN` (or `OPENHUE_MCP_TOKEN_FILE`) as a bearer token.

## Documentation

- API reference: run `./kotlin do docs` and open `build/dokka/html/openhue/index.html`.
- Spec: openhue-api `1.2+0871765`, vendored as `spec/openhue.yaml`. The version is in `spec/SPEC_VERSION`
  and in the `SPEC_VERSION` constant.
- Where real bridges differ from the spec: [docs/spec-defects.md](docs/spec-defects.md).
- Samples: `samples/cli` is a JVM command-line client and `samples/android` checks bridge TLS on
  a device. See [CONTRIBUTING.md](CONTRIBUTING.md) for how to run them.

## Related Projects

- [openhue.io](https://www.openhue.io/): official OpenHue documentation and guides.
- [openhue-api](https://github.com/openhue/openhue-api): the OpenAPI specification for the Hue
  CLIP v2 API.
- [openhue-go](https://github.com/openhue/openhue-go): the Go library generated from the same
  specification.
- [openhue-cli](https://github.com/openhue/openhue-cli): a command-line interface for Hue,
  built on openhue-go.
- [openhue-raycast](https://github.com/openhue/openhue-raycast): control Hue lights from Raycast.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for building, testing and the pull request workflow, and
[CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md). Report vulnerabilities as described in
[SECURITY.md](SECURITY.md).

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
