package io.openhue.kmp.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// JSON Schema fragments for tool arguments.

internal fun stringProp(description: String) = buildJsonObject {
    put("type", "string")
    put("description", description)
}

internal fun boolProp(description: String) = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

internal fun intProp(description: String, minimum: Int? = null, maximum: Int? = null) = buildJsonObject {
    put("type", "integer")
    minimum?.let { put("minimum", it) }
    maximum?.let { put("maximum", it) }
    put("description", description)
}

internal fun numberProp(description: String, minimum: Double? = null, maximum: Double? = null) = buildJsonObject {
    put("type", "number")
    minimum?.let { put("minimum", it) }
    maximum?.let { put("maximum", it) }
    put("description", description)
}

internal fun enumProp(description: String, values: Collection<String>) = buildJsonObject {
    put("type", "string")
    put("enum", JsonArray(values.map { JsonPrimitive(it) }))
    put("description", description)
}

internal fun arrayProp(description: String, items: JsonObject, minItems: Int? = null, maxItems: Int? = null) =
    buildJsonObject {
        put("type", "array")
        put("items", items)
        minItems?.let { put("minItems", it) }
        maxItems?.let { put("maxItems", it) }
        put("description", description)
    }

internal fun objectProp(description: String, properties: Map<String, JsonObject>, required: List<String>) =
    buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(properties))
        put("required", JsonArray(required.map { JsonPrimitive(it) }))
        put("description", description)
    }

internal fun confirmProp(what: String) = "confirm" to boolProp("Must be true: $what")
