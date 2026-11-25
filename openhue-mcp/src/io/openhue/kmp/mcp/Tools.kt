package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.openhue.kmp.HueException
import io.openhue.kmp.HueWriteResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val READ_ONLY = ToolAnnotations(readOnlyHint = true, openWorldHint = false)

/** Changes what people see or how the home behaves, repeatably: the same call twice leaves the same state. */
internal val SETTING =
    ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true, openWorldHint = false)

/** Changes state where a repeat does more (deltas, alerts, signals, scene recalls). */
internal val ACTION =
    ToolAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false)

/** Adds something new each call. */
internal val CREATE = ACTION

/** Removes or can break something; every such tool requires `confirm: true`. */
internal val DESTRUCTIVE =
    ToolAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false)

/** Registers a tool whose failures come back as an error result with the library's key-free message. */
internal fun Server.tool(
    name: String,
    description: String,
    annotations: ToolAnnotations,
    properties: Map<String, JsonObject> = emptyMap(),
    required: List<String> = emptyList(),
    handler: suspend (JsonObject) -> CallToolResult,
) {
    addTool(
        name = name,
        description = description,
        inputSchema = ToolSchema(properties = JsonObject(properties), required = required),
        toolAnnotations = annotations,
    ) { request: CallToolRequest ->
        try {
            handler(request.arguments ?: JsonObject(emptyMap()))
        } catch (e: HueException) {
            error("${e::class.simpleName}: ${e.message}")
        } catch (e: IllegalArgumentException) {
            error(e.message ?: "invalid arguments")
        }
    }
}

internal fun result(structured: JsonObject) =
    CallToolResult(content = listOf(TextContent(structured.toString())), structuredContent = structured)

internal fun listResult(name: String, items: List<JsonElement>) =
    result(buildJsonObject { put(name, JsonArray(items)) })

internal fun error(message: String) = CallToolResult(content = listOf(TextContent(message)), isError = true)

/** The bridge's write result, with [notes] from the tool after the bridge's own warnings. */
internal fun written(write: HueWriteResult, notes: List<String> = emptyList()): CallToolResult = result(
    buildJsonObject {
        put("changed", JsonArray(write.data.map { JsonPrimitive(it.rid) }))
        put(
            "warnings",
            buildJsonArray {
                write.warnings.forEach { add(JsonPrimitive(it.description)) }
                notes.forEach { add(JsonPrimitive(it)) }
            },
        )
    },
)

internal fun writtenAll(writes: List<HueWriteResult>): CallToolResult = result(
    buildJsonObject {
        put("changed", JsonArray(writes.flatMap { w -> w.data.map { JsonPrimitive(it.rid) } }))
        put(
            "warnings",
            buildJsonArray { writes.forEach { w -> w.warnings.forEach { add(JsonPrimitive(it.description)) } } }
        )
    },
)

/** Refuses the call unless `confirm: true`, so a destructive tool never runs on a guess. */
internal fun JsonObject.requireConfirm(what: String) {
    require(optBoolean("confirm") == true) { "$what; call again with confirm: true" }
}
