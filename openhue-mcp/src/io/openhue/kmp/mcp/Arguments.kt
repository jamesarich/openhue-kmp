package io.openhue.kmp.mcp

import io.openhue.kmp.color.HueColor
import io.openhue.kmp.model.GamutPosition
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

// Every reader refuses a value of the wrong type instead of ignoring it: a tool must never do less than it was asked.

internal fun JsonObject.string(name: String): String =
    optString(name) ?: throw IllegalArgumentException("$name is required")

internal fun JsonObject.optString(name: String): String? {
    val value = this[name] ?: return null
    val primitive = value as? JsonPrimitive
    require(primitive != null && primitive.isString && primitive.content.isNotBlank()) {
        "$name must be a non-empty string"
    }
    return primitive.content
}

internal fun JsonObject.optBoolean(name: String): Boolean? {
    val value = this[name] ?: return null
    val primitive = value as? JsonPrimitive
    require(primitive != null && !primitive.isString && primitive.booleanOrNull != null) { "$name must be a boolean" }
    return primitive.booleanOrNull
}

internal fun JsonObject.optInt(name: String, range: IntRange? = null): Int? {
    val value = this[name] ?: return null
    val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    requireNotNull(number) { "$name must be an integer" }
    require(range == null || number in range) { "$name must be from ${range?.first} to ${range?.last}" }
    return number
}

internal fun JsonObject.optDouble(name: String, range: ClosedFloatingPointRange<Double>? = null): Double? {
    val value = this[name] ?: return null
    val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
    requireNotNull(number) { "$name must be a number" }
    require(range == null || number in range) { "$name must be from ${range?.start} to ${range?.endInclusive}" }
    return number
}

internal fun JsonObject.optEnum(name: String, values: Collection<String>): String? {
    val value = optString(name) ?: return null
    require(value in values) { "$name must be one of ${values.joinToString()}" }
    return value
}

internal fun JsonObject.optObject(name: String): JsonObject? {
    val value = this[name] ?: return null
    return value as? JsonObject ?: throw IllegalArgumentException("$name must be an object")
}

internal fun JsonObject.optArray(name: String): JsonArray? {
    val value = this[name] ?: return null
    return value as? JsonArray ?: throw IllegalArgumentException("$name must be an array")
}

internal fun JsonObject.optStrings(name: String): List<String>? = optArray(name)?.map { item ->
    (item as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
        ?: throw IllegalArgumentException("$name must hold non-empty strings")
}

/** A color written as a name from [HueColor.names], an sRGB hex such as `#8000ff`, or `{x, y}`. */
internal fun parseColor(name: String, value: JsonElement): GamutPosition = when {
    value is JsonPrimitive && value.isString -> {
        val text = value.content.trim()
        val looksHex = text.startsWith("#") || text.length in HEX_LENGTHS && text.all { it.isLetterOrDigit() }
        val named = HueColor.named(text)
        require(named != null || looksHex) {
            "$name: \"$text\" is not a known color name (${HueColor.names.joinToString()}) or a hex color"
        }
        named ?: HueColor.fromHex(text)
    }

    value is JsonObject -> {
        val x = (value["x"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
        val y = (value["y"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
        require(x != null && y != null && x in 0.0..1.0 && y in 0.0..1.0) {
            "$name: x and y must be numbers from 0 to 1"
        }
        GamutPosition(x = x, y = y)
    }

    else -> throw IllegalArgumentException("$name must be a color name, a hex color or {x, y}")
}

private val HEX_LENGTHS = setOf(3, 6)

internal val COLOR_DESCRIPTION =
    "A color: a name (${HueColor.names.joinToString()}), an sRGB hex such as #8000ff, or CIE {x, y}. " +
        "Only the hue is used: brightness is set separately."

/** JSON Schema for a color argument: a string or an `{x, y}` object. */
internal fun colorSchema(description: String = COLOR_DESCRIPTION) = JsonObject(
    mapOf(
        "description" to JsonPrimitive(description),
        "anyOf" to JsonArray(
            listOf(
                JsonObject(mapOf("type" to JsonPrimitive("string"))),
                objectProp(
                    "CIE 1931 xy",
                    mapOf("x" to numberProp("x", 0.0, 1.0), "y" to numberProp("y", 0.0, 1.0)),
                    listOf("x", "y")
                ),
            ),
        ),
    ),
)
