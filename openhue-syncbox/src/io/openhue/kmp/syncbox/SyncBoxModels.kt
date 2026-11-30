package io.openhue.kmp.syncbox

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

// Field names and values follow third-party clients (homebridge-philips-hue-sync-box, aiohuesyncbox, the openHAB
// hueSync binding). They were not checked against a real box or Signify's documentation: see the README.

/** A Sync Box mode. Open: a value this library does not know decodes as is. */
@Serializable
@JvmInline
public value class SyncMode(public val value: String) {
    public companion object {
        public val Video: SyncMode = SyncMode("video")
        public val Music: SyncMode = SyncMode("music")
        public val Game: SyncMode = SyncMode("game")
        public val Passthrough: SyncMode = SyncMode("passthrough")
        public val PowerSave: SyncMode = SyncMode("powersave")
    }
}

/** How strongly lights follow the picture or sound in a mode. Open, like [SyncMode]. */
@Serializable
@JvmInline
public value class SyncIntensity(public val value: String) {
    public companion object {
        public val Subtle: SyncIntensity = SyncIntensity("subtle")
        public val Moderate: SyncIntensity = SyncIntensity("moderate")
        public val High: SyncIntensity = SyncIntensity("high")
        public val Intense: SyncIntensity = SyncIntensity("intense")
    }
}

/** An HDMI input of the box. Open, like [SyncMode]. */
@Serializable
@JvmInline
public value class HdmiSource(public val value: String) {
    public companion object {
        public val Input1: HdmiSource = HdmiSource("input1")
        public val Input2: HdmiSource = HdmiSource("input2")
        public val Input3: HdmiSource = HdmiSource("input3")
        public val Input4: HdmiSource = HdmiSource("input4")
    }
}

/** What `GET /api/v1` returns. Every field is optional: firmware differs, and unknown fields are ignored. */
@Serializable
public data class SyncBoxState(
    val device: SyncBoxDevice? = null,
    val hue: SyncBoxHue? = null,
    val execution: SyncBoxExecution? = null,
    /** The inputs and the output by name (`input1` to `input4`, `output`). */
    val hdmi: Map<String, SyncBoxHdmiPort>? = null,
)

@Serializable
public data class SyncBoxDevice(
    val name: String? = null,
    val deviceType: String? = null,
    val uniqueId: String? = null,
    val apiLevel: Int? = null,
    val firmwareVersion: String? = null,
    val ipAddress: String? = null,
)

/** The entertainment area the box syncs to, and its state: `connected`, `streaming`, `busy`, `unauthorized` ... */
@Serializable
public data class SyncBoxHue(
    val bridgeUniqueId: String? = null,
    val bridgeIpAddress: String? = null,
    /** The entertainment configuration id on the bridge. */
    val groupId: String? = null,
    val groupName: String? = null,
    val connectionState: String? = null,
)

@Serializable
public data class SyncBoxExecution(
    /** Whether the box is sending frames to the area. */
    val syncActive: Boolean? = null,
    val hdmiActive: Boolean? = null,
    val mode: SyncMode? = null,
    val lastSyncMode: SyncMode? = null,
    val hdmiSource: HdmiSource? = null,
    /** The brightness setting. Third-party sources disagree on the range (0..100 or 0..200), so it is not clamped. */
    val brightness: Int? = null,
    val video: SyncModeSettings? = null,
    val music: SyncModeSettings? = null,
    val game: SyncModeSettings? = null,
)

@Serializable
public data class SyncModeSettings(
    val intensity: SyncIntensity? = null,
    val backgroundLighting: Boolean? = null,
)

@Serializable
public data class SyncBoxHdmiPort(
    val name: String? = null,
    val type: String? = null,
    val status: String? = null,
    val lastSyncMode: SyncMode? = null,
)

/** The fields to change with `PUT /api/v1/execution`; leave the rest `null`. */
@Serializable
public data class SyncBoxExecutionUpdate(
    val syncActive: Boolean? = null,
    val mode: SyncMode? = null,
    val hdmiSource: HdmiSource? = null,
    val brightness: Int? = null,
    val video: SyncModeSettings? = null,
    val music: SyncModeSettings? = null,
    val game: SyncModeSettings? = null,
)

/** The address of a Sync Box on the local network. The box serves HTTPS on 443. */
public data class SyncBoxAddress(public val host: String, public val port: Int = 443) {
    init {
        require(host.isNotBlank()) { "host must not be blank" }
        require(port in 1..65535) { "port must be in 1..65535" }
    }
}

/**
 * What registering with a box yields. [accessToken] is the secret that authorizes every later call: store it like an
 * app key. [certificateFingerprint] is the SHA-256 of the box's certificate as lowercase hex, learned on first
 * contact: pass it to [SyncBoxClient] so the box cannot be swapped for another host.
 */
public class SyncBoxRegistration(
    public val registrationId: String,
    public val accessToken: String,
    public val certificateFingerprint: String?,
) {
    override fun toString(): String = "SyncBoxRegistration(registrationId=$registrationId, accessToken=***)"
}

@Serializable
internal class RegistrationRequest(val appName: String, val instanceName: String)

@Serializable
internal class RegistrationResponse(val registrationId: String? = null, val accessToken: String? = null)

@Serializable
internal class HueAreaUpdate(val groupId: String)

@Serializable
internal class ApiError(val code: Int? = null, val message: String? = null)
