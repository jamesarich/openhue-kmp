package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PairingTest {
    private val bridge = BridgeAddress("192.0.2.10", bridgeId = "0017880000abcdef")
    private val requests = mutableListOf<HttpRequestData>()
    private val bodies = mutableListOf<String>()

    // Response bodies are the spec's `/api` examples (openhue-api 1.2) and, for type 7, the Hue v1 error format.
    private val success =
        """[{"success":{"username":"a4e08834-0893-4013-b646-738582ec15c9","clientkey":"8c7f2f7e-efb5-4b89-9b54-aac797040ea4"}}]"""
    private val linkButtonNotPressed =
        """[{"error":{"type":101,"address":"","description":"link button not pressed"}}]"""
    private val invalidDeviceType =
        """[{"error":{"type":7,"address":"/devicetype","description":"invalid value, x, for parameter, devicetype"}}]"""

    // The engine runs on the test scheduler so the pairing timeout and poll delays use virtual time.
    private fun TestScope.client(vararg replies: String, status: HttpStatusCode = HttpStatusCode.OK): HueHttp {
        val config = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                requests += request
                bodies += request.body.toByteArray().decodeToString()
                respond(
                    replies[minOf(requests.size, replies.size) - 1],
                    status,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }
        return HueHttp(HttpClient(MockEngine(config)))
    }

    // Catches a request the bridge would not answer with a client key: the wrong method, path or scheme, or a body
    // without `generateclientkey`, which leaves the Entertainment API unusable.
    @Test
    fun successReturnsCredentials() = runTest {
        val credentials = pair(client(success), bridge, "openhue-kmp#test", 30.seconds, 1.seconds)

        assertEquals(
            AppCredentials("a4e08834-0893-4013-b646-738582ec15c9", "8c7f2f7e-efb5-4b89-9b54-aac797040ea4"),
            credentials,
        )
        val request = requests.single()
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("https://192.0.2.10/api", request.url.toString())
        assertEquals(
            Json.parseToJsonElement("""{"devicetype":"openhue-kmp#test","generateclientkey":true}"""),
            Json.parseToJsonElement(bodies.single()),
        )
    }

    // Catches giving up on the first 101 (the user has not reached the bridge yet), and polling without waiting
    // between attempts, which hammers the bridge.
    @Test
    fun retriesOn101ThenSucceeds() = runTest {
        val credentials = pair(
            client(linkButtonNotPressed, linkButtonNotPressed, success),
            bridge,
            "openhue-kmp#test",
            30.seconds,
            1.seconds,
        )

        assertEquals("a4e08834-0893-4013-b646-738582ec15c9", credentials.appKey)
        assertEquals(3, requests.size)
        assertEquals(2.seconds.inWholeMilliseconds, testScheduler.currentTime)
    }

    // Catches polling forever, or stopping before the caller's timeout, while the link button stays unpressed.
    @Test
    fun timesOutWithLinkButtonNotPressed() = runTest {
        assertFailsWith<LinkButtonNotPressedException> {
            pair(client(linkButtonNotPressed), bridge, "openhue-kmp#test", 5.seconds, 1.seconds)
        }

        assertEquals(5.seconds.inWholeMilliseconds, testScheduler.currentTime)
        assertTrue(requests.size >= 5)
    }

    // Catches retrying every bridge error as if it were 101, which turns a bad device type into a silent wait for
    // the whole timeout, and dropping the v1 error type that identifies the failure.
    @Test
    fun otherErrorTypeThrowsImmediately() = runTest {
        val error = assertFailsWith<HueApiException> {
            pair(client(invalidDeviceType), bridge, "x", 30.seconds, 1.seconds)
        }

        assertEquals(listOf(HueError("type 7: invalid value, x, for parameter, devicetype")), error.errors)
        assertEquals(1, requests.size)
    }

    // Catches decoding an error status's body as pairing replies, which reports a busy bridge's non-JSON 503 as a
    // HueProtocolException instead of the HueApiException the README promises for an error status.
    @Test
    fun errorStatusThrowsApiException() = runTest {
        val error = assertFailsWith<HueApiException> {
            val busy = client("<html>busy</html>", status = HttpStatusCode.ServiceUnavailable)
            pair(busy, bridge, "x", 30.seconds, 1.seconds)
        }

        assertEquals(503, error.status)
        assertEquals(1, requests.size)
    }

    // Catches the data-class default `toString`, which would print the app key and client key into any log line.
    @Test
    fun toStringRedactsKeys() {
        val text = AppCredentials(
            "a4e08834-0893-4013-b646-738582ec15c9",
            "8c7f2f7e-efb5-4b89-9b54-aac797040ea4",
        ).toString()

        assertFalse("a4e08834-0893-4013-b646-738582ec15c9" in text, text)
        assertFalse("8c7f2f7e-efb5-4b89-9b54-aac797040ea4" in text, text)
    }
}
