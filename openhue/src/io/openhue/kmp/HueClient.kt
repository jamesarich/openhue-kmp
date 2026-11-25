@file:MustUseReturnValues
@file:OptIn(ExperimentalAtomicApi::class)

package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.openhue.kmp.api.GeneratedHueClient
import io.openhue.kmp.tls.HueRootCertificates
import io.openhue.kmp.tls.leafCommonName
import io.openhue.kmp.tls.verifyBridgeChain
import kotlinx.serialization.Serializable
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

/**
 * A CLIP v2 client for one bridge. Every endpoint group hangs off it as a property (`client.lights.list()`).
 *
 * The connection trusts only the Hue root CAs and checks the leaf CN against [BridgeAddress.bridgeId]; with no id
 * given, it pins the id of the first bridge it reaches. With an engine (tests, fakes) no TLS is configured, but
 * every other setting is the same. Every failure is a [HueException].
 */
public class HueClient internal constructor(
    bridge: BridgeAddress,
    credentials: AppCredentials,
    config: HueClientConfig,
    anchorsPem: List<String>,
) : GeneratedHueClient(hueHttp(bridge, credentials, config, anchorsPem)), AutoCloseable {
    public constructor(bridge: BridgeAddress, appKey: String, engine: HttpClientEngine? = null) : this(
        bridge,
        AppCredentials(appKey, null),
        HueClientConfig().apply { this.engine = engine },
        HueRootCertificates.pem,
    )

    /** A client for [credentials], set up by [configure]: timeouts, logging and an engine for tests. */
    public constructor(bridge: BridgeAddress, credentials: AppCredentials, configure: HueClientConfig.() -> Unit = {}) :
        this(bridge, credentials, HueClientConfig().apply(configure), HueRootCertificates.pem)

    override fun close() {
        http.client.close()
    }
}

/**
 * The bridge's id for this client's app key, read from the `hue-application-id` header of `GET /auth/v1`. It names
 * the app in `entertainment_configuration.active_streamer` and is the Entertainment API's DTLS PSK identity.
 */
public suspend fun HueClient.applicationId(): String = http.header("/auth/v1", "hue-application-id")

/**
 * Reads the id of the bridge at [host] from its unauthenticated `GET /api/0/config`, trusting any leaf that chains
 * to a Hue root. Use it to fill [BridgeAddress.bridgeId] for an address typed in by hand.
 */
public suspend fun resolveBridgeId(host: String, port: Int = 443, configure: HueClientConfig.() -> Unit = {}): String =
    resolveBridgeId(host, port, HueClientConfig().apply(configure), HueRootCertificates.pem)

internal suspend fun resolveBridgeId(
    host: String,
    port: Int,
    config: HueClientConfig,
    anchorsPem: List<String>,
): String {
    val pinned = config.pinnedFor(null)
    val log = HueLog(config.logger, config.logLevel)
    val client = bridgeHttpClient(config, pinned, anchorsPem) {
        install(HttpTimeout) { applyTimeouts(config) }
        defaultRequest { bridgeUrl(host, port) }
    }
    return client.use { http ->
        mapFailures(pinned, { log.failure(HttpMethod.Get, CONFIG_PATH, it) }) {
            val response = http.get(CONFIG_PATH) { expectSuccess = false }
            val text = response.bodyAsText()
            log.exchange(HttpMethod.Get, CONFIG_PATH, response, null, text)
            if (!response.status.isSuccess()) throw HueApiException(response.status.value, emptyList())
            HueJson.decodeFromString(BridgeConfig.serializer(), text).bridgeid
        }
    }
}

private const val CONFIG_PATH = "/api/0/config"

@Serializable
private class BridgeConfig(val bridgeid: String)

/** Why [PinnedBridgeId] refused a leaf: the id it expected, if pinned yet, and the CN it was shown, if readable. */
internal class TrustRejection(val expectedBridgeId: String?, val presentedBridgeId: String?)

/**
 * The bridge id a client trusts. Starting from `null`, the first leaf that chains to an anchor pins its CN, and
 * every later connection must match it. The decision itself is always [verifyBridgeChain]. Every refusal is recorded
 * as the last rejection, which [hueFailure] consumes to tell a trust failure from a transport one.
 */
internal class PinnedBridgeId(initial: String?) {
    private val pinned = AtomicReference(initial)
    private val rejection = AtomicReference<TrustRejection?>(null)

    /** Accepts [leafDer] for this bridge, pinning its CN when nothing is pinned yet; `null` means no leaf was shown. */
    fun verify(leafDer: ByteArray?, anchorsPem: List<String>): Boolean {
        val accepted = leafDer != null && accepts(leafDer, anchorsPem)
        if (!accepted) reject(leafDer)
        return accepted
    }

    /** Records that the library's trust code refused [leafDer] (or a connection that showed none). */
    fun reject(leafDer: ByteArray?) {
        rejection.store(TrustRejection(pinned.load(), leafDer?.let(::leafCommonName)))
    }

    /** The last recorded rejection, cleared so that it labels one failure only. */
    fun takeRejection(): TrustRejection? = rejection.exchange(null)

    private fun accepts(leafDer: ByteArray, anchorsPem: List<String>): Boolean {
        val id = pinned.load() ?: run {
            if (!verifyBridgeChain(leafDer, anchorsPem, null)) return false
            val commonName = leafCommonName(leafDer) ?: return false
            pinned.compareAndExchange(null, commonName) ?: commonName
        }
        return verifyBridgeChain(leafDer, anchorsPem, id)
    }
}

/** The platform engine with bridge trust: OkHttp on JVM and Android, Darwin on Apple. */
internal expect fun platformHttpClient(
    pinnedId: PinnedBridgeId,
    anchorsPem: List<String>,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient

/** The trust state for a connection under [this] config: none when an engine replaces the platform one. */
internal fun HueClientConfig.pinnedFor(bridgeId: String?): PinnedBridgeId? =
    if (engine == null) PinnedBridgeId(bridgeId) else null

/** The configured engine, or the platform engine pinned by [pinned]. */
internal fun bridgeHttpClient(
    config: HueClientConfig,
    pinned: PinnedBridgeId?,
    anchorsPem: List<String>,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient {
    val engine = config.engine
    return if (engine != null) {
        HttpClient(engine, configure)
    } else {
        platformHttpClient(checkNotNull(pinned) { "a platform client needs bridge trust" }, anchorsPem, configure)
    }
}

/** The configured connect timeout, and the request timeout, or [defaultRequestTimeout] when none is set. */
internal fun HttpTimeoutConfig.applyTimeouts(config: HueClientConfig, defaultRequestTimeout: Duration? = null) {
    connectTimeoutMillis = config.connectTimeout.inWholeMilliseconds
    (config.requestTimeout ?: defaultRequestTimeout)?.let { requestTimeoutMillis = it.inWholeMilliseconds }
}

private fun hueHttp(
    bridge: BridgeAddress,
    credentials: AppCredentials,
    config: HueClientConfig,
    anchorsPem: List<String>,
): HueHttp {
    val pinned = config.pinnedFor(bridge.bridgeId)
    val client = bridgeHttpClient(config, pinned, anchorsPem) {
        install(ContentNegotiation) { json(HueJson) }
        install(SSE) { maxReconnectionAttempts = 0 }
        install(HttpTimeout) {
            applyTimeouts(config)
            socketTimeoutMillis = 30_000
        }
        defaultRequest {
            bridgeUrl(bridge.host, bridge.port)
            header("hue-application-key", credentials.appKey)
        }
    }
    val log = HueLog(config.logger, config.logLevel, listOf(credentials.appKey, credentials.clientKey))
    return HueHttp(client, pinned, log)
}

private fun DefaultRequest.DefaultRequestBuilder.bridgeUrl(host: String, port: Int) {
    url {
        protocol = URLProtocol.HTTPS
        this.host = host
        this.port = port
    }
}
