import io.openhue.kmp.AppCredentials
import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.ConnectState
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueEnvironment
import io.openhue.kmp.HueJson
import io.openhue.kmp.SPEC_VERSION
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.cli.defaultBridgeJson
import io.openhue.kmp.cli.record
import io.openhue.kmp.cli.runSyncBoxCommand
import io.openhue.kmp.connectToBridge
import io.openhue.kmp.credentials.FileCredentialStore
import io.openhue.kmp.discovery.discoverBridges
import io.openhue.kmp.entertainment.streamEntertainment
import io.openhue.kmp.events.HueEvent
import io.openhue.kmp.events.events
import io.openhue.kmp.model.HueResource
import io.openhue.kmp.resolveBridgeId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.system.exitProcess

private const val USAGE = """usage: cli <command>
  discover [--no-cloud]   find bridges over mDNS (and discovery.meethue.com)
  pair [host]             press the link button when asked; stores the keys in the credential store
  list <rtype>            list resources of one type, e.g. light, room, scene
  workload [seconds]      stream local and remote CPU load (default 300 seconds)
  events                  print the bridge's events until interrupted
  record <outDir>         record sanitized fixtures into <outDir>/<swversion>/
  stream <area> [seconds] stream a slow color wave to an entertainment area (name or id), default 5 s
  syncbox <subcommand>    control a Hue HDMI Sync Box:
                            register <host> | state | on [mode] | off | sync <on|off> | mode <mode> | input <input1..4>
  version                 print the openhue-api spec version
The bridge comes from OPENHUE_BRIDGE_HOST, OPENHUE_BRIDGE_ID and OPENHUE_APP_KEY (or OPENHUE_APP_KEY_FILE), else
from ${'$'}OPENHUE_BRIDGE_JSON or ~/.config/openhue-kmp/bridge.json when present, else from the credential store
(${'$'}XDG_CONFIG_HOME/openhue-kmp/credentials.json).
The Sync Box comes from OPENHUE_SYNCBOX_HOST and OPENHUE_SYNCBOX_TOKEN (optional OPENHUE_SYNCBOX_FINGERPRINT,
OPENHUE_SYNCBOX_PORT), else from ${'$'}OPENHUE_SYNCBOX_JSON or ~/.config/openhue-kmp/syncbox.json."""

private const val DEVICE_TYPE = "openhue-kmp#cli"
private const val HTTPS_PORT = 443
private const val DEFAULT_STREAM_SECONDS = 5

fun main(args: Array<String>) {
    runBlocking {
        when (args.firstOrNull()) {
            "discover" -> discover(useCloud = "--no-cloud" !in args)
            "pair" -> pairAndStore(args.getOrNull(1))
            "list" -> list(args.getOrNull(1) ?: usage())
            "workload" -> {
                val seconds = (args.getOrNull(1) ?: "300").toLongOrNull()?.takeIf { it > 0 } ?: usage()
                workload(resolveBridge(), seconds)
            }

            "events" -> printEvents()
            "record" -> record(Path.of(args.getOrNull(1) ?: usage()), resolveBridge())
            "stream" -> stream(
                args.getOrNull(1) ?: usage(),
                args.getOrNull(2)?.let { it.toIntOrNull()?.takeIf { seconds -> seconds > 0 } ?: usage() }
                    ?: DEFAULT_STREAM_SECONDS,
            )

            "syncbox" -> runSyncBoxCommand(args.drop(1), ::usage)
            "version" -> println(SPEC_VERSION)
            else -> usage()
        }
    }
}

private fun usage(): Nothing {
    System.err.println(USAGE)
    exitProcess(2)
}

private suspend fun discover(useCloud: Boolean) {
    discoverBridges(useCloud = useCloud).collect { println("${it.id}  ${it.host}:${it.port}  ${it.source}") }
}

private suspend fun pairAndStore(host: String?) {
    val connection = connectToBridge(
        store = FileCredentialStore(),
        deviceType = DEVICE_TYPE,
        bridge = host?.let { BridgeAddress(it) },
        onState = { state ->
            if (state is ConnectState.PressLinkButton) println("press the link button on the bridge at ${state.host}")
        },
    )
    connection.use {
        val verb = if (it.paired) "paired with" else "already paired with"
        println("$verb ${it.bridge.bridgeId} at ${it.bridge.host}")
    }
}

/**
 * The bridge to talk to: the environment first, then the dev `bridge.json` the live tests use, then the credential
 * store's single entry.
 */
private suspend fun resolveBridge(): StoredBridge {
    HueEnvironment.fromEnv()?.let { env ->
        val host = env.host
        val credentials = env.toCredentials()
        if (host != null && credentials != null) {
            val id = env.bridgeId ?: resolveBridgeId(host, env.port).lowercase()
            return StoredBridge(id, host, env.port, credentials)
        }
    }
    val bridgeJson = System.getenv("OPENHUE_BRIDGE_JSON")?.let { Path.of(it) } ?: defaultBridgeJson()
    if (Files.exists(bridgeJson)) return fromBridgeJson(bridgeJson)
    val stored = FileCredentialStore().list()
    val problem = if (stored.isEmpty()) "no bridge configured; run `cli pair` first" else "several bridges stored"
    return stored.singleOrNull() ?: error("$problem; or set OPENHUE_BRIDGE_HOST, OPENHUE_BRIDGE_ID and OPENHUE_APP_KEY")
}

private fun fromBridgeJson(path: Path): StoredBridge {
    val config = HueJson.parseToJsonElement(path.readText()).jsonObject
    fun field(key: String) = (config[key] as? JsonPrimitive)?.content
    fun required(key: String) = field(key) ?: error("\"$key\" missing from $path")
    return StoredBridge(
        required("bridgeId").lowercase(),
        required("host"),
        HTTPS_PORT,
        AppCredentials(required("appKey"), field("clientKey"))
    )
}

private suspend fun client(): HueClient = resolveBridge().let { HueClient(it.address(), it.credentials) }

private suspend fun list(rtype: String) {
    client().use { client ->
        val resources = client.resources.list().filter { it.type == rtype }
        if (resources.isEmpty()) System.err.println("no $rtype resources")
        resources.forEach { println(summary(it)) }
    }
}

/** `id  name  state`: the name from `metadata`, the state from `on` and `dimming` where the resource has them. */
private fun summary(resource: HueResource): String {
    val json = HueJson.encodeToJsonElement(HueResource.serializer(), resource).jsonObject
    val name = json.obj("metadata")?.get("name")?.let { (it as JsonPrimitive).content } ?: "-"
    val on = json.obj("on")?.get("on")?.let { if ((it as JsonPrimitive).content == "true") "on" else "off" }
    val brightness = json.obj("dimming")?.get("brightness")?.let { "${(it as JsonPrimitive).content}%" }
    return listOfNotNull(resource.id, name, on, brightness).joinToString("  ")
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

@Suppress("MagicNumber") // The wave's period, colors and frame pacing.
private suspend fun stream(area: String, seconds: Int) {
    val bridge = resolveBridge()
    HueClient(bridge.address(), bridge.credentials).use { client ->
        val configuration = client.entertainmentConfigurations.list()
            .firstOrNull { it.id == area || it.metadata?.name == area } ?: error("no entertainment area $area")
        val started = TimeSource.Monotonic.markNow()
        client.streamEntertainment(bridge.host, bridge.credentials.clientKey, configuration.id) {
            println("streaming to ${channels.size} channels after ${started.elapsedNow()}")
            val wave = TimeSource.Monotonic.markNow()
            while (wave.elapsedNow() < seconds.seconds) {
                val t = wave.elapsedNow().inWholeMilliseconds / 1000.0
                channels.forEachIndexed { i, channel ->
                    val phase = 2 * PI * (t / 4 + i.toDouble() / channels.size)
                    set(channel.id, 0.5 + 0.4 * sin(phase), 0.1, 0.5 - 0.4 * sin(phase))
                }
                delay(20.milliseconds)
            }
        }
        println("stopped after ${started.elapsedNow()}")
    }
}

private suspend fun printEvents() {
    client().use { client ->
        client.events().collect { event ->
            when (event) {
                is HueEvent.Batch -> event.resources.forEach {
                    println(
                        "${event.creationTime}  ${event.type.value}  ${
                            HueJson.encodeToString(
                                HueResource.serializer(),
                                it
                            )
                        }"
                    )
                }

                HueEvent.ResyncNeeded -> println("resync needed: events were missed")
            }
            System.out.flush()
        }
    }
}
