package io.openhue.kmp

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class HueErrorMappingTest {
    private val bridge = BridgeAddress("192.0.2.10", bridgeId = "0017880000abcdef")
    private val credentials = AppCredentials("test-app-key", null)
    private val requests = mutableListOf<HttpRequestData>()

    private fun TestScope.engine(handler: MockRequestHandler): MockEngine {
        val config = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                requests += request
                handler(request)
            }
        }
        return MockEngine(config)
    }

    private fun TestScope.json(body: String): MockEngine =
        engine { respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())) }

    private fun TestScope.unreachable(): MockEngine = engine { throw IOException("connection refused") }

    // Catches an IO failure leaving a request as the raw platform exception instead of HueTransportException.
    @Test
    fun requestIoFailureIsTransportException() = runTest {
        val client = HueClient(bridge, credentials) { engine = unreachable() }

        val error = assertFailsWith<HueTransportException> { client.lights.list() }

        assertTrue(generateSequence(error.cause) { it.cause }.any { it is IOException }, "$error")
    }

    // Catches a 2xx body that does not decode leaving as SerializationException instead of HueProtocolException.
    @Test
    fun undecodableResponseIsProtocolException() = runTest {
        val client = HueClient(bridge, credentials) { engine = json("""{"errors":[],"data":"not a list"}""") }

        val _ = assertFailsWith<HueProtocolException> { client.lights.list() }
    }

    // Catches a cancellation mapped to a library failure: `withTimeout` must still see its own cancellation.
    @Test
    fun cancellationIsNotMapped() = runTest {
        val client = HueClient(bridge, credentials) { engine = engine { awaitCancellation() } }

        val _ = assertFailsWith<TimeoutCancellationException> { withTimeout(1.seconds) { client.lights.list() } }
    }

    // Catches pairing failures left unmapped: a refused connection during pairing is HueTransportException.
    @Test
    fun pairingIoFailureIsTransportException() = runTest {
        val _ = assertFailsWith<HueTransportException> {
            pair(bridge, "openhue-kmp#test") { engine = unreachable() }
        }
    }

    // Catches resolveBridgeId ignoring the configured engine (it would go to the network) or the v1 config path.
    @Test
    fun resolveBridgeIdUsesConfiguredEngine() = runTest {
        val engine = json("""{"name":"Hue Bridge","bridgeid":"0017880000ABCDEF","modelid":"BSB002"}""")

        assertEquals("0017880000ABCDEF", resolveBridgeId("192.0.2.10") { this.engine = engine })
        assertEquals("https://192.0.2.10/api/0/config", requests.single().url.toString())
    }

    // Catches resolveBridgeId leaving a config without `bridgeid` as SerializationException.
    @Test
    fun resolveBridgeIdUndecodableConfigIsProtocolException() = runTest {
        val _ = assertFailsWith<HueProtocolException> {
            resolveBridgeId("192.0.2.10") { engine = json("""{"name":"Hue Bridge"}""") }
        }
    }

    // Catches HTTP status helpers on HueApiException mapping the wrong status codes.
    @Test
    fun apiExceptionStatusHelpersMatchExpectedCodes() {
        val unauthorized = HueApiException(401, emptyList())
        val forbidden = HueApiException(403, emptyList())
        val notFound = HueApiException(404, emptyList())
        val rateLimited = HueApiException(429, emptyList())
        val serverError = HueApiException(500, emptyList())

        assertTrue(unauthorized.isUnauthorized)
        assertTrue(forbidden.isUnauthorized)
        assertFalse(notFound.isUnauthorized)
        assertTrue(notFound.isNotFound)
        assertFalse(unauthorized.isNotFound)
        assertTrue(rateLimited.isRateLimited)
        assertFalse(serverError.isRateLimited)
    }
}
