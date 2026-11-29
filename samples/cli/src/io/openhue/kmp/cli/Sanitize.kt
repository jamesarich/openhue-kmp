package io.openhue.kmp.cli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/** The id every fixture uses in place of the real bridge id. */
const val FAKE_BRIDGE_ID = "0017880000abcdef"

// The first placeholder IP is 192.0.2.10, the address the hand-written test data uses.
private const val FIRST_FAKE_HOST = 10

/**
 * The replacements made so far, shared by every file of one recording so that a fake id means the same resource in
 * all of them. [bridgeId] is the real id, replaced wherever it appears.
 */
class IdMap(private val bridgeId: String) {
    private val uuids = HashMap<String, String>()
    private val placeholders = HashMap<Pair<String, String>, String>()
    private val bridgeIdPattern = Regex(Regex.escape(bridgeId), RegexOption.IGNORE_CASE)

    internal fun uuid(real: String): String = uuids.getOrPut(real.lowercase()) {
        "00000000-0000-4000-8000-%012x".format(Locale.ROOT, uuids.size + 1)
    }

    internal fun placeholder(key: String, real: String): String = placeholders.getOrPut(key to real) {
        val n = placeholders.keys.count { it.first == key } + 1
        when (key) {
            "bridge_id" -> FAKE_BRIDGE_ID
            "mac_address" -> "02:00:00:00:00:%02x".format(Locale.ROOT, n)
            "ip_address" -> "192.0.2.${FIRST_FAKE_HOST + n - 1}"
            "extended_pan_id" -> "%016x".format(Locale.ROOT, n)
            else -> "$key-$n"
        }
    }

    internal fun scrubBridgeId(text: String): String = bridgeIdPattern.replace(text) { match ->
        if (match.value == match.value.uppercase()) FAKE_BRIDGE_ID.uppercase() else FAKE_BRIDGE_ID
    }
}

private val PERSONAL_KEYS =
    setOf("name", "label", "mac_address", "ip_address", "serial_number", "unique_id", "bridge_id", "extended_pan_id")
private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

// Values that place the home or date the household's habits; each becomes one fixed value of the same shape.
private val FIXED_VALUES = mapOf("time_zone" to "Etc/UTC", "sunset_time" to "18:00:00")

// Schedule times in automations (wake-up, go-to-sleep, timers) date the household's habits; each becomes zero.
private val ZEROED_NUMBER_KEYS = setOf("hour", "minute")
private val TIMESTAMP_KEYS = setOf("last_recall", "creation_time")
private val TIMESTAMP = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?""")

/** [real] with its date and time set to 2026-01-01T00:00:00, keeping the fraction's length and the zone suffix. */
private fun fixedTimestamp(real: String): String = TIMESTAMP.replace(real) { match ->
    val fraction = match.groupValues[1].takeIf { it.isNotEmpty() }?.let { "." + "0".repeat(it.length - 1) }
    "2026-01-01T00:00:00" + fraction.orEmpty()
}

/**
 * Returns [json] with UUIDs swapped for stable fakes, the [PERSONAL_KEYS] values replaced by placeholders, time zone,
 * sunset and timestamps fixed, schedule hours and minutes zeroed, and the real bridge id replaced by
 * [FAKE_BRIDGE_ID]; keys, order, other numbers and every other value are kept as recorded.
 */
fun sanitize(json: JsonElement, ids: IdMap): JsonElement = sanitize(json, key = null, ids)

private fun sanitize(json: JsonElement, key: String?, ids: IdMap): JsonElement = when (json) {
    is JsonObject -> JsonObject(json.mapValuesTo(LinkedHashMap()) { (k, v) -> sanitize(v, k, ids) })
    is JsonArray -> JsonArray(json.map { sanitize(it, key, ids) })
    is JsonPrimitive -> when {
        !json.isString -> if (key in ZEROED_NUMBER_KEYS) JsonPrimitive(0) else json
        key != null && key in PERSONAL_KEYS -> JsonPrimitive(ids.placeholder(key, json.content))
        key != null && key in FIXED_VALUES -> JsonPrimitive(FIXED_VALUES.getValue(key))
        key in TIMESTAMP_KEYS -> JsonPrimitive(fixedTimestamp(json.content))
        else -> JsonPrimitive(ids.scrubBridgeId(UUID.replace(json.content) { ids.uuid(it.value) }))
    }
}
