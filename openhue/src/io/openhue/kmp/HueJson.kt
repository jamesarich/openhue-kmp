package io.openhue.kmp

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The JSON configuration for bridge payloads: unknown keys are ignored, absent fields decode as `null`, unset
 * fields stay off the wire, and decoding errors never quote the payload (which can carry keys).
 */
public val HueJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = false
    encodeDefaults = false
    exceptionsWithDebugInfo = false
}

/** [HueJson], but refusing unknown keys: for bodies written by people or tools, where a typo must not be dropped. */
internal val StrictHueJson: Json = Json(HueJson) { ignoreUnknownKeys = false }

/**
 * [body] decoded as a [serializer] request body, refusing an empty body or a key the spec does not define for it.
 * Values are not range-checked: the bridge reports those.
 */
internal fun <T> strictBody(body: JsonObject, serializer: KSerializer<T>): T {
    require(body.isNotEmpty()) { "the body is empty: give at least one field to change" }
    val model = serializer.descriptor.serialName.substringAfterLast('.')
    val decoded = try {
        StrictHueJson.decodeFromJsonElement(serializer, body)
    } catch (e: SerializationException) {
        throw IllegalArgumentException("not a valid $model: ${e.message}", e)
    }
    // Explicit nulls decode to unset fields: a body of only nulls would otherwise become an empty write.
    require(StrictHueJson.encodeToJsonElement(serializer, decoded) != JsonObject(emptyMap())) {
        "the body sets nothing: null fields are not sent"
    }
    return decoded
}
