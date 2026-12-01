package io.openhue.kmp.cli

import io.openhue.kmp.syncbox.HdmiSource
import io.openhue.kmp.syncbox.SyncBoxAddress
import io.openhue.kmp.syncbox.SyncBoxClient
import io.openhue.kmp.syncbox.SyncBoxState
import io.openhue.kmp.syncbox.SyncMode
import io.openhue.kmp.syncbox.registerSyncBox
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val HTTPS_PORT = 443

private val prettySyncBoxJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    explicitNulls = false
}

private data class SyncBoxConfig(
    val host: String,
    val port: Int,
    val accessToken: String,
    val certificateFingerprint: String?,
)

internal suspend fun runSyncBoxCommand(args: List<String>, usage: () -> Nothing) {
    when (args.firstOrNull()) {
        "register" -> register(args.getOrNull(1) ?: usage())
        "state" -> withSyncBoxClient { client ->
            println(prettySyncBoxJson.encodeToString(SyncBoxState.serializer(), client.state()))
        }

        "on" -> withSyncBoxClient { client ->
            val mode = args.getOrNull(1)?.let(::SyncMode) ?: SyncMode.Passthrough
            client.setMode(mode)
            printExecution(client.state())
        }

        "off" -> withSyncBoxClient { client ->
            client.setMode(SyncMode.PowerSave)
            printExecution(client.state())
        }

        "sync" -> {
            val active = when (args.getOrNull(1)) {
                "on", "true" -> true
                "off", "false" -> false
                else -> usage()
            }
            withSyncBoxClient { client ->
                client.setSyncActive(active)
                printExecution(client.state())
            }
        }

        "mode" -> {
            val mode = args.getOrNull(1) ?: usage()
            withSyncBoxClient { client ->
                client.setMode(SyncMode(mode))
                printExecution(client.state())
            }
        }

        "input" -> {
            val source = args.getOrNull(1) ?: usage()
            withSyncBoxClient { client ->
                client.setHdmiSource(HdmiSource(source))
                val state = client.state()
                println("hdmiSource=${state.execution?.hdmiSource?.value ?: "-"}")
            }
        }

        else -> usage()
    }
}

private suspend fun register(host: String) {
    println("Press and hold the Sync Box button for ~3 seconds until the LED blinks green...")
    System.out.flush()
    val registration = registerSyncBox(
        address = SyncBoxAddress(host, HTTPS_PORT),
        appName = "openhue-kmp",
        instanceName = "cli",
    )
    val path = syncBoxJsonPath()
    saveSyncBoxConfig(
        path = path,
        host = host,
        registrationId = registration.registrationId,
        accessToken = registration.accessToken,
        fingerprint = registration.certificateFingerprint,
    )
    println("registered Sync Box at $host")
    println("registrationId: ${registration.registrationId}")
    println("certificateFingerprint: ${registration.certificateFingerprint ?: "-"}")
    println("saved to $path")
}

private inline fun withSyncBoxClient(block: (SyncBoxClient) -> Unit) {
    val config = resolveSyncBoxConfig()
    SyncBoxClient(
        address = SyncBoxAddress(config.host, config.port),
        accessToken = config.accessToken,
        certificateFingerprint = config.certificateFingerprint,
    ).use(block)
}

private fun printExecution(state: SyncBoxState) {
    val exec = state.execution
    println(
        "mode=${exec?.mode?.value ?: "-"}  syncActive=${exec?.syncActive ?: "-"}  " +
            "hdmiSource=${exec?.hdmiSource?.value ?: "-"}",
    )
}

private fun syncBoxJsonPath(): Path = System.getenv("OPENHUE_SYNCBOX_JSON")?.let { Path.of(it) }
    ?: Path.of(System.getProperty("user.home"), ".config", "openhue-kmp", "syncbox.json")

private fun resolveSyncBoxConfig(): SyncBoxConfig {
    val envHost = System.getenv("OPENHUE_SYNCBOX_HOST")?.takeIf { it.isNotBlank() }
    val envToken = System.getenv("OPENHUE_SYNCBOX_TOKEN")?.takeIf { it.isNotBlank() }
    if (envHost != null && envToken != null) {
        val port = System.getenv("OPENHUE_SYNCBOX_PORT")?.toIntOrNull() ?: HTTPS_PORT
        val fingerprint = System.getenv("OPENHUE_SYNCBOX_FINGERPRINT")?.takeIf { it.isNotBlank() }
        return SyncBoxConfig(envHost, port, envToken, fingerprint)
    }
    val path = syncBoxJsonPath()
    if (!Files.exists(path)) {
        error("no Sync Box configured at $path; run `cli syncbox register <host>` first")
    }
    return fromSyncBoxJson(path)
}

private fun fromSyncBoxJson(path: Path): SyncBoxConfig {
    val obj = prettySyncBoxJson.parseToJsonElement(path.readText()).jsonObject
    fun str(key: String) = (obj[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
    val host = str("host") ?: error("\"host\" missing from $path")
    val token = str("accessToken") ?: error("\"accessToken\" missing from $path")
    val port = (obj["port"] as? JsonPrimitive)?.intOrNull ?: HTTPS_PORT
    return SyncBoxConfig(host, port, token, str("certificateFingerprint"))
}

private fun saveSyncBoxConfig(
    path: Path,
    host: String,
    registrationId: String,
    accessToken: String,
    fingerprint: String?,
) {
    val _ = path.parent?.createDirectories()
    val json = buildJsonObject {
        put("host", host)
        put("port", HTTPS_PORT)
        put("registrationId", registrationId)
        put("accessToken", accessToken)
        fingerprint?.let { put("certificateFingerprint", it) }
    }
    path.writeText(prettySyncBoxJson.encodeToString(JsonElement.serializer(), json) + "\n")
    val perms = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
    val _ = Files.setPosixFilePermissions(path, perms)
}
