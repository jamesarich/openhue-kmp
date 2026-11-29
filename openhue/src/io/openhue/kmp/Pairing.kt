@file:MustUseReturnValues

package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import io.ktor.http.path
import io.openhue.kmp.tls.HueRootCertificates
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Registers [deviceType] (`app#instance`) with the bridge and returns its keys. Press the bridge's link button
 * before or during the call: it polls every [pollInterval] while the bridge answers error 101 and throws
 * [LinkButtonNotPressedException] after [timeout]. Any other bridge error throws [HueApiException] at once.
 * [configure] sets the engine, the connect timeout, the timeout of each poll (10 s unless set) and logging.
 */
public suspend fun pair(
    bridge: BridgeAddress,
    deviceType: String,
    timeout: Duration = 30.seconds,
    pollInterval: Duration = 1.seconds,
    configure: HueClientConfig.() -> Unit = {},
): AppCredentials = pair(bridge, deviceType, timeout, pollInterval, HueClientConfig().apply(configure))

internal suspend fun pair(
    bridge: BridgeAddress,
    deviceType: String,
    timeout: Duration,
    pollInterval: Duration,
    config: HueClientConfig,
    anchorsPem: List<String> = HueRootCertificates.pem,
): AppCredentials {
    val pinned = config.pinnedFor(bridge.bridgeId)
    val client = bridgeHttpClient(config, pinned, anchorsPem) {
        install(HttpTimeout) { applyTimeouts(config, defaultRequestTimeout = 10.seconds) }
    }
    val log = HueLog(config.logger, config.logLevel)
    return client.use { pair(HueHttp(it, pinned, log), bridge, deviceType, timeout, pollInterval) }
}

/** Pairs over [http]'s client, mapping failures against its pin and logging to its log. */
internal suspend fun pair(
    http: HueHttp,
    bridge: BridgeAddress,
    deviceType: String,
    timeout: Duration,
    pollInterval: Duration,
): AppCredentials {
    val log = http.log
    val url = URLBuilder(protocol = URLProtocol.HTTPS, host = bridge.host, port = bridge.port)
        .apply { path("api") }
        .build()
    val body = buildJsonObject {
        put("devicetype", deviceType)
        put("generateclientkey", true)
    }
    return mapFailures(http.pinned, { log.failure(HttpMethod.Post, PAIR_PATH, it) }) {
        withTimeoutOrNull(timeout) { pollUntilPaired(http.client, url, body.toString(), pollInterval, log) }
            ?: throw LinkButtonNotPressedException()
    }
}

private suspend fun pollUntilPaired(
    client: HttpClient,
    url: Url,
    body: String,
    pollInterval: Duration,
    log: HueLog,
): AppCredentials {
    while (true) {
        val response = client.post(url) {
            expectSuccess = false
            setBody(TextContent(body, ContentType.Application.Json))
        }
        val status = response.status.value
        val text = response.bodyAsText()
        log.exchange(HttpMethod.Post, PAIR_PATH, response, body, text)
        val reply = (if (response.status.isSuccess()) decodeReplies(text).firstOrNull() else null)
            ?: throw HueApiException(status, emptyList())
        when {
            reply.success != null -> {
                val credentials = AppCredentials(reply.success.username, reply.success.clientkey)
                log.log(HueLogLevel.INFO) { "POST $PAIR_PATH paired: $credentials" }
                return credentials
            }

            reply.error?.type == LINK_BUTTON_NOT_PRESSED -> delay(pollInterval)
            else -> throw HueApiException(
                status,
                listOfNotNull(reply.error?.let { HueError("type ${it.type}: ${it.description}") }),
                log::redact,
            )
        }
    }
}

/** A parse error's message quotes the input, which can hold the new key, so it is reported without that cause. */
private fun decodeReplies(text: String): List<PairReply> = try {
    HueJson.decodeFromString(ListSerializer(PairReply.serializer()), text)
} catch (_: SerializationException) {
    throw HueProtocolException(null)
}

private const val PAIR_PATH = "/api"
private const val LINK_BUTTON_NOT_PRESSED = 101

@Serializable
private class PairReply(val success: PairSuccess? = null, val error: PairError? = null)

@Serializable
private class PairSuccess(val username: String, val clientkey: String? = null)

@Serializable
private class PairError(val type: Int, val description: String = "")
