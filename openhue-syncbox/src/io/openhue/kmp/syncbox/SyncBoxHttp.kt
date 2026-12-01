package io.openhue.kmp.syncbox

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Settings for [SyncBoxClient] and [registerSyncBox]. */
public class SyncBoxClientConfig internal constructor() {
    /** How long to wait for a TCP and TLS connection to the box. */
    public var connectTimeout: Duration = 5.seconds

    /** How long a whole request may take. */
    public var requestTimeout: Duration = 10.seconds

    /**
     * The Ktor engine to use instead of the platform one, for tests. With an engine set, the library configures no TLS
     * trust: supplying one opts out of certificate pinning.
     */
    public var engine: HttpClientEngine? = null
}

internal val SyncBoxJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

private const val API = "/api/v1"

internal class SyncBoxHttp(address: SyncBoxAddress, config: SyncBoxClientConfig, val pin: CertificatePin) {
    private val base = "https://${hostForUrl(address.host)}:${address.port}$API"
    private val client: HttpClient = config.engine?.let { HttpClient(it) { timeouts(config) } }
        ?: platformSyncBoxClient(pin) { timeouts(config) }

    fun close() = client.close()

    suspend fun get(path: String, token: String?): String = send(HttpMethod.Get, path, token, null)

    suspend inline fun <reified B> send(method: HttpMethod, path: String, token: String?, body: B): String =
        send(method, path, token, SyncBoxJson.encodeToString(serializer<B>(), body))

    @Suppress("TooGenericExceptionCaught", "ThrowsCount") // Every failure of the exchange is mapped to a typed one.
    suspend fun send(method: HttpMethod, path: String, token: String?, body: String?): String {
        val response = try {
            client.request {
                this.method = method
                url(base + path)
                expectSuccess = false
                if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                body?.let { setBody(TextContent(it, ContentType.Application.Json)) }
            }.let { it.status to it.bodyAsText() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw failure(e)
        }
        if (!response.first.isSuccess()) throw apiFailure(response.first.value, response.second)
        return response.second
    }

    private fun failure(cause: Exception): SyncBoxException {
        val rejection = pin.takeRejection()
        return if (rejection != null) {
            SyncBoxTrustException(rejection.pinned, rejection.presented, cause)
        } else {
            SyncBoxTransportException(cause)
        }
    }

    private fun apiFailure(status: Int, text: String): SyncBoxApiException {
        val error = try {
            SyncBoxJson.decodeFromString(ApiError.serializer(), text)
        } catch (_: SerializationException) {
            null
        }
        return SyncBoxApiException(status, error?.code, error?.message)
    }
}

internal fun <T> decode(serializer: kotlinx.serialization.KSerializer<T>, text: String): T = try {
    SyncBoxJson.decodeFromString(serializer, text)
} catch (e: SerializationException) {
    throw SyncBoxProtocolException(e)
}

private fun HttpClientConfig<*>.timeouts(config: SyncBoxClientConfig) {
    install(HttpTimeout) {
        connectTimeoutMillis = config.connectTimeout.inWholeMilliseconds
        requestTimeoutMillis = config.requestTimeout.inWholeMilliseconds
    }
}

private fun hostForUrl(host: String): String = if (':' in host && !host.startsWith("[")) "[$host]" else host
