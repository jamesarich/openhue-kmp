# Module openhue

A Kotlin Multiplatform client for the Philips Hue bridge CLIP v2 API on JVM, Android, iOS and macOS, generated from
the [openhue-api](https://github.com/openhue/openhue-api) spec.

Entry points:

- [io.openhue.kmp.discovery.discoverBridges] finds bridges over mDNS and `discovery.meethue.com`.
- [io.openhue.kmp.pair] creates an application key after the bridge's link button is pressed, and
  [io.openhue.kmp.connectToBridge] runs discovery, credential reuse and pairing in one call.
- [io.openhue.kmp.HueClient] talks to one bridge, trusting only the Hue root CAs and the bridge's id, with one
  property per endpoint group, such as `lights` or `rooms`.
- [io.openhue.kmp.HueHome] adds everyday operations on top of a client: listing resources, lookup by name, lights in
  a room, toggling, brightness, color, room control and activating a scene.
- [io.openhue.kmp.lightPut] and [io.openhue.kmp.groupedLightPut] build partial light and room updates with
  [io.openhue.kmp.color.HueColor] conversions.
- [io.openhue.kmp.events.events] streams bridge events as [io.openhue.kmp.events.HueEvent]s, reconnecting on its own.

# Package io.openhue.kmp

The client, pairing, builders, and the errors and results every call shares.

# Package io.openhue.kmp.color

Conversions between named colors, hex/RGB, CIE 1931 `xy`, gamut clamping and Kelvin/mirek color temperatures.

# Package io.openhue.kmp.api

Generated endpoint groups, one per CLIP v2 resource type, reached through [io.openhue.kmp.HueClient].

# Package io.openhue.kmp.model

Generated request and response models, and [io.openhue.kmp.model.HueResource], the sealed type every resource
decodes to.

# Package io.openhue.kmp.discovery

Finding bridges on the local network and through the Hue cloud.

# Package io.openhue.kmp.events

The bridge's server-sent event stream.
