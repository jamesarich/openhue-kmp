import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.StdioServerTransport
import io.modelcontextprotocol.kotlin.sdk.server.mcpStreamableHttp
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueException
import io.openhue.kmp.HueEnvironment
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.resolveBridgeId
import io.openhue.kmp.credentials.FileCredentialStore
import io.openhue.kmp.mcp.HueMcpOptions
import io.openhue.kmp.mcp.hueMcpServer
import io.openhue.kmp.mcp.publishHueEvents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.io.asSink
import kotlinx.io.asSource
import java.net.URI
import kotlinx.io.buffered
import java.io.File
import java.security.MessageDigest
import kotlin.system.exitProcess

private const val USAGE = """usage: openhue-mcp-server [--http <port>] [--allow-admin]
Serves the Hue bridge as an MCP server over stdio, or over Streamable HTTP on 127.0.0.1:<port>.
The bridge comes from OPENHUE_BRIDGE_HOST, OPENHUE_BRIDGE_ID and OPENHUE_APP_KEY (or OPENHUE_APP_KEY_FILE), else
from the single bridge in the credential store (pair first with the openhue-kmp CLI).
--http requires OPENHUE_MCP_TOKEN or OPENHUE_MCP_TOKEN_FILE; clients send it as `Authorization: Bearer <token>`.
--allow-admin lets update_resource write the Matter, HomeKit, Zigbee and firmware update resources, which can reset
or disconnect the bridge or its devices."""

fun main(args: Array<String>) {
    // stdout carries the MCP protocol: keep the SDK's logging library from printing its startup line there.
    System.setProperty("kotlin-logging.logStartupMessage", "false")
    val allowAdministration = "--allow-admin" in args
    val rest = args.filterNot { it == "--allow-admin" }
    val port = when {
        rest.isEmpty() -> null
        rest.size == 2 && rest[0] == "--http" -> rest[1].toIntOrNull()?.takeIf { it in 1..MAX_PORT } ?: usage()
        else -> usage()
    }
    runBlocking {
        val bridge = resolveBridge()
        HueClient(bridge.address(), bridge.credentials).use { client ->
            val server = hueMcpServer(client, options = HueMcpOptions(allowAdministration = allowAdministration))
            // On its own dispatcher: in HTTP mode the server's start(wait = true) blocks this thread. Supervised, so a
            // failure there only stops resource updates and never the session serving tools.
            val events = launch(Dispatchers.Default + SupervisorJob() + eventFailureHandler) {
                publishEvents(server, client)
            }
            if (port == null) {
                val transport = StdioServerTransport(System.`in`.asSource().buffered(), System.out.asSink().buffered())
                val session = server.createSession(transport)
                val closed = CompletableDeferred<Unit>()
                session.onClose { closed.complete(Unit) }
                closed.await()
            } else {
                val token = secret("OPENHUE_MCP_TOKEN") ?: usage()
                embeddedServer(CIO, host = "127.0.0.1", port = port) {
                    install(localOnly(token))
                    mcpStreamableHttp { server }
                }.start(wait = true)
            }
            events.cancelAndJoin()
        }
    }
}

/** Keeps resource subscribers current; a stream that ends for good is reported on stderr and tools keep working. */
private suspend fun publishEvents(server: Server, client: HueClient) {
    try {
        server.publishHueEvents(client)
    } catch (e: HueException) {
        System.err.println("event stream stopped, resources no longer update: ${e::class.simpleName}: ${e.message}")
    }
}

private val eventFailureHandler = CoroutineExceptionHandler { _, e ->
    System.err.println("event stream failed, resources no longer update: ${e::class.simpleName}: ${e.message}")
    e.printStackTrace()
}

private fun usage(): Nothing {
    System.err.println(USAGE)
    exitProcess(2)
}

private suspend fun resolveBridge(): StoredBridge {
    HueEnvironment.fromEnv()?.let { env ->
        val host = env.host
        val credentials = env.toCredentials()
        if (host != null && credentials != null) {
            val id = env.bridgeId ?: normalizeId(resolveBridgeId(host, env.port))
            return StoredBridge(id, host, env.port, credentials)
        }
    }
    return FileCredentialStore().list().singleOrNull() ?: run {
        System.err.println("no single bridge configured")
        usage()
    }
}

/** [name], or the contents of the file named by `<name>_FILE`. */
private fun secret(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: System.getenv("${name}_FILE")?.let { File(it).readText().trim() }?.takeIf { it.isNotEmpty() }

/**
 * Refuses requests without the bearer token, and requests a browser sends from a non-local page, so other local
 * processes and web pages cannot drive the lights.
 */
internal fun localOnly(token: String) = createApplicationPlugin("LocalOnly") {
    val expected = "Bearer $token".encodeToByteArray()
    onCall { call ->
        val origin = call.request.header(HttpHeaders.Origin)
        val authorized =
            MessageDigest.isEqual(call.request.header(HttpHeaders.Authorization)?.encodeToByteArray(), expected)
        val localOrigin = origin == null || isLocalOrigin(origin)
        if (!authorized || !localOrigin) call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
    }
}

private const val MAX_PORT = 65_535

private val LOCAL_HOSTS = setOf("127.0.0.1", "localhost", "[::1]", "::1")

/** An `Origin` with an http(s) scheme and a local host. `null`, `file:` and schemeless values are not local. */
private fun isLocalOrigin(origin: String): Boolean = runCatching {
    val uri = URI(origin)
    uri.scheme in setOf("http", "https") && uri.host in LOCAL_HOSTS
}.getOrDefault(false)

private fun normalizeId(bridgeId: String): String = bridgeId.trim().lowercase()
