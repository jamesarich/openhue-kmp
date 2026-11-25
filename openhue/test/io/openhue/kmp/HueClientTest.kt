package io.openhue.kmp

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HueClientTest {
    private val requests = mutableListOf<HttpRequestData>()

    private val engine = MockEngine { request ->
        requests += request
        respond(
            """{"errors":[],"data":[]}""",
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
        )
    }

    private val testRoot = listOf(TestData.text("certs/test-root.pem"))
    private val goodLeaf = TestData.bytes("certs/leaf-good.der")
    private val wrongCnLeaf = TestData.bytes("certs/leaf-wrong-cn.der")
    private val untrustedLeaf = TestData.bytes("certs/leaf-untrusted.der")

    // Catches the app key set on the first request only, or not at all: CLIP v2 rejects any request without
    // `hue-application-key` with 403.
    @Test
    fun appKeyHeaderOnEveryRequest() = runTest {
        val client = HueClient(BridgeAddress("192.0.2.10", bridgeId = "0017880000abcdef"), "test-app-key", engine)

        assertEquals(emptyList(), client.lights.list())
        assertEquals(emptyList(), client.bridges.list())

        assertEquals(2, requests.size)
        assertEquals(listOf("test-app-key", "test-app-key"), requests.map { it.headers["hue-application-key"] })
    }

    // Catches a base URL that drops the bridge's port or falls back to plain HTTP, which the bridge does not serve
    // CLIP v2 on.
    @Test
    fun requestsGoToBridgeOverHttps() = runTest {
        val client = HueClient(BridgeAddress("192.0.2.10", port = 8443), "test-app-key", engine)

        assertEquals(emptyList(), client.lights.list())

        assertEquals("https://192.0.2.10:8443/clip/v2/resource/light", requests.single().url.toString())
    }

    // Catches a client built without a bridge id that never pins one, so any CA-signed leaf for another bridge
    // would be accepted on a later connection.
    @Test
    fun firstTrustedLeafPinsItsBridgeId() {
        val pinned = PinnedBridgeId(null)

        assertTrue(pinned.verify(goodLeaf, testRoot))
        assertFalse(pinned.verify(wrongCnLeaf, testRoot))
        assertTrue(pinned.verify(goodLeaf, testRoot))
    }

    // Catches pinning the CN of a leaf that failed chain evaluation: a self-signed impostor connecting first must not
    // decide which bridge the client trusts.
    @Test
    fun untrustedLeafDoesNotPin() {
        val pinned = PinnedBridgeId(null)

        assertFalse(pinned.verify(untrustedLeaf, testRoot))
        assertTrue(pinned.verify(wrongCnLeaf, testRoot))
    }
}
