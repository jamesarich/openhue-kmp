package io.openhue.kmp.syncbox

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

// Field names and values follow third-party clients (homebridge-philips-hue-sync-box, aiohuesyncbox, the openHAB
// hueSync binding), with registration, GET /api/v1 and PUT /api/v1/execution verified against an HSB2 on firmware
// 3.6.0 (API level 15). See the README.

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
    /** The HDMI inputs, output and signal capabilities. */
    val hdmi: SyncBoxHdmi? = null,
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
    val groups: Map<String, SyncBoxHueGroup>? = null,
    val connectionState: String? = null,
)

/** One entertainment area known to the Sync Box (`hue.groups` in `GET /api/v1`). */
@Serializable
public data class SyncBoxHueGroup(
    val name: String? = null,
    val numLights: Int? = null,
    val active: Boolean? = null,
)

@Serializable
public data class SyncBoxExecution(
    /** Whether the box is sending frames to the area. */
    val syncActive: Boolean? = null,
    val hdmiActive: Boolean? = null,
    val mode: SyncMode? = null,
    val lastSyncMode: SyncMode? = null,
    val hdmiSource: HdmiSource? = null,
    val hueTarget: String? = null,
    /** The brightness setting (0..200 observed on HSB2 firmware 3.6.0; left unclamped for firmware differences). */
    val brightness: Int? = null,
    val video: SyncModeSettings? = null,
    val music: SyncModeSettings? = null,
    val game: SyncModeSettings? = null,
)

@Serializable
public data class SyncModeSettings(
    val intensity: SyncIntensity? = null,
    val backgroundLighting: Boolean? = null,
    val palette: String? = null,
)

/** The HDMI inputs, output and signal capabilities (`hdmi` in `GET /api/v1`). */
@Serializable
public data class SyncBoxHdmi(
    val input1: SyncBoxHdmiPort? = null,
    val input2: SyncBoxHdmiPort? = null,
    val input3: SyncBoxHdmiPort? = null,
    val input4: SyncBoxHdmiPort? = null,
    val output: SyncBoxHdmiPort? = null,
    val contentSpecs: String? = null,
    val videoSyncSupported: Boolean? = null,
    val audioSyncSupported: Boolean? = null,
) {
    /** The port metadata for [source], or `null` when [source] is not `input1`..`input4`. */
    public fun port(source: HdmiSource): SyncBoxHdmiPort? = when (source) {
        HdmiSource.Input1 -> input1
        HdmiSource.Input2 -> input2
        HdmiSource.Input3 -> input3
        HdmiSource.Input4 -> input4
        else -> null
    }
}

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
