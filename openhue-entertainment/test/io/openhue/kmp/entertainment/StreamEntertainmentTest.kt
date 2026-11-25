package io.openhue.kmp.entertainment

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.utils.io.InternalAPI
import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueStreamException
import io.openhue.kmp.HueStreamException.Reason
import io.openhue.kmp.model.EntertainmentConfigurationStatus
import io.openhue.kmp.testing.FakeHueBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class StreamEntertainmentTest {
    private val areaId = "1a8d99cc-967b-44f2-9202-43f976c0fa6b"
    private val timing = StreamTiming(frameInterval = 5.milliseconds, handshakeDelay = 1.milliseconds)

    // The shape of a recorded area (fixtures 1978688000/entertainment_configuration.json), trimmed to two channels.
    private fun area(status: String) = Json.parseToJsonElement(
        """{"id":"$areaId","type":"entertainment_configuration","status":"$status","configuration_type":"screen",
           "channels":[{"channel_id":0,"position":{"x":-0.5,"y":0.8,"z":0.0},"members":[]},
                       {"channel_id":1,"position":{"x":0.5,"y":0.8,"z":0.0},"members":[]}]}""",
    ).jsonObject

    private fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10.seconds, block) }

    @OptIn(ExperimentalAtomicApi::class)
    private class FakeDtls(
        private val peerClosesAfter: Int? = null,
        private val failures: Int = 0,
        private val sendFailsAfter: Int? = null,
    ) : DtlsConnector {
        private val sent = AtomicReference(emptyList<ByteArray>())
        val frames: List<ByteArray> get() = sent.load()
        var identity: String? = null
        var psk: ByteArray? = null
        var attempts = 0
        var closed = false

        override fun connect(
            host: String,
            port: Int,
            identity: String,
            psk: ByteArray,
            timeout: Duration
        ): DtlsChannel {
            attempts++
            if (attempts <= failures) error("handshake timed out")
            this.identity = identity
            this.psk = psk
            return object : DtlsChannel {
                override fun send(data: ByteArray) {
                    if (sendFailsAfter != null && frameCount() >= sendFailsAfter) error("send failed")
                    sent.update { it + data.copyOf() }
                }

                override fun awaitPeerClose(waitMillis: Int): Boolean {
                    if (waitMillis > 0) runBlocking { delay(waitMillis.milliseconds) }
                    return peerClosesAfter != null && frameCount() >= peerClosesAfter
                }

                override fun close() {
                    closed = true
                }
            }
        }

        fun frameCount() = sent.load().size
    }

    private fun FakeHueBridge.actions() = requests
        .filter { it.method == HttpMethod.Put && it.url.encodedPath.endsWith(areaId) }
        .map { (it.body as io.ktor.http.content.TextContent).text }

    private fun FakeHueBridge.status() = resource(areaId)?.get("status")?.toString()?.trim('"')

    private suspend fun waitFor(condition: () -> Boolean) {
        while (!condition()) yield()
    }

    // Catches a session that never starts the area, sends no frames or the wrong colors, keys the handshake with
    // anything but the application id and the hex-decoded client key, or leaves the area active afterwards.
    @Test
    fun streamsLatestColorsThenStopsArea() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val dtls = FakeDtls()
        val result = bridge.client().use { client ->
            runStream(client, bridge.host, bridge.clientKey, areaId, dtls, timing) {
                set(1, 0.0, 0.0, 1.0)
                val afterSet = dtls.frameCount()
                waitFor { dtls.frameCount() >= afterSet + 2 }
                "done"
            }
        }

        assertEquals("done", result)
        assertEquals(bridge.applicationId, dtls.identity)
        assertContentEquals(ByteArray(16) { (it * 0x11).toByte() }, dtls.psk)
        val last = dtls.frames.last()
        assertEquals(0, last[52].toInt())
        assertEquals(listOf(0, 0, 0, 0, 0, 0), (53..58).map { last[it].toInt() and 0xFF })
        assertEquals(1, last[59].toInt())
        assertEquals(listOf(0, 0, 0, 0, 0xFF, 0xFF), (60..65).map { last[it].toInt() and 0xFF })
        assertEquals(listOf("""{"action":"start"}""", """{"action":"stop"}"""), bridge.actions())
        assertEquals("inactive", bridge.status())
        assertTrue(dtls.closed)
    }

    // Catches a session that takes over a stream another app owns; the bridge would keep the owner, so the user's
    // block would run with no light following it.
    @Test
    fun activeAreaIsBusy() = run {
        val bridge = FakeHueBridge(listOf(area("active")))
        val e = assertFailsWith<HueStreamException> {
            bridge.client().use { runStream(it, bridge.host, bridge.clientKey, areaId, FakeDtls(), timing) {} }
        }
        assertEquals(Reason.Busy, e.reason)
        assertEquals(emptyList(), bridge.actions())
    }

    // Catches credentials from a pairing without `generateclientkey`, or a mangled key, reaching the handshake as a
    // wrong PSK after the area was already started.
    @Test
    fun missingOrMalformedClientKeyFailsBeforeStarting() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        for (key in listOf(null, "not-hex-not-hex-not-hex-not-hex!", "0011")) {
            val e = assertFailsWith<HueStreamException> {
                bridge.client().use { runStream(it, bridge.host, key, areaId, FakeDtls(), timing) {} }
            }
            assertEquals(Reason.NoClientKey, e.reason)
        }
        assertEquals(emptyList(), bridge.actions())
    }

    // Catches a failed handshake that leaves the area active (the Hue app then shows it streaming), and a session that
    // gives up before retrying.
    @Test
    fun failedHandshakeRetriesThenStopsArea() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val dtls = FakeDtls(failures = Int.MAX_VALUE)
        val e = assertFailsWith<HueStreamException> {
            bridge.client().use { runStream(it, bridge.host, bridge.clientKey, areaId, dtls, timing) {} }
        }
        assertEquals(Reason.HandshakeFailed, e.reason)
        assertEquals(3, dtls.attempts)
        assertEquals(listOf("""{"action":"start"}""", """{"action":"stop"}"""), bridge.actions())
        assertEquals("inactive", bridge.status())
    }

    // Catches a cancel that arrives while the start request is in flight: the start lands, and without a stop the area
    // stays active, shown as streaming in the Hue app, until the bridge's idle timeout.
    @OptIn(InternalAPI::class)
    @Test
    fun cancelDuringStartStillStopsArea() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val landed = CompletableDeferred<Unit>()
        val slowStart = object : HttpClientEngine by bridge.engine {
            override fun install(client: HttpClient) = super<HttpClientEngine>.install(client)

            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                val response = bridge.engine.execute(data)
                if (data.method == HttpMethod.Put && "start" in (data.body as TextContent).text) {
                    landed.complete(Unit)
                    delay(1.seconds)
                }
                return response
            }
        }
        val job = launch {
            HueClient(BridgeAddress(bridge.host, bridgeId = bridge.bridgeId), "fake-app-key", slowStart).use { client ->
                runStream(client, bridge.host, bridge.clientKey, areaId, FakeDtls(), timing) { awaitCancellation() }
            }
        }
        landed.await()
        job.cancelAndJoin()

        assertEquals(listOf("""{"action":"start"}""", """{"action":"stop"}"""), bridge.actions())
        assertEquals("inactive", bridge.status())
    }

    // Catches a session that keeps the caller's block running after another app stopped the area, or that then sends
    // `stop` and so ends the stream the other app has started since.
    @Test
    fun bridgeStoppingAreaEndsStream() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val dtls = FakeDtls()
        val e = assertFailsWith<HueStreamException> {
            bridge.client().use { client ->
                runStream(client, bridge.host, bridge.clientKey, areaId, dtls, timing) {
                    waitFor { dtls.frameCount() >= 1 }
                    // emit waits until the session's event stream is open, so endStream reaches it.
                    bridge.emit(
                        Json.parseToJsonElement(
                            """{"id":"e0","type":"update","creationtime":"2026-01-01T00:00:00Z","data":[]}""",
                        ).jsonObject,
                    )
                    bridge.endStream(areaId)
                    awaitCancellation()
                }
            }
        }
        assertEquals(Reason.Ended, e.reason)
        assertEquals(listOf("""{"action":"start"}"""), bridge.actions())
    }

    // Catches a session that ignores the bridge closing the DTLS session (close_notify) and streams into the void, or
    // answers it with a `stop` that could end another app's stream.
    @Test
    fun peerCloseEndsStream() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val e = assertFailsWith<HueStreamException> {
            bridge.client().use { client ->
                runStream(client, bridge.host, bridge.clientKey, areaId, FakeDtls(peerClosesAfter = 2), timing) {
                    awaitCancellation()
                }
            }
        }
        assertEquals(Reason.Ended, e.reason)
        assertEquals(listOf("""{"action":"start"}"""), bridge.actions())
    }

    // Catches a session that answers a send failure with `stop`: if another app took the area and the bridge's own
    // signals were lost, that `stop` would end the other app's stream. The bridge's idle timeout frees the area.
    @Test
    fun sendFailureEndsStreamWithoutStop() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val e = assertFailsWith<HueStreamException> {
            bridge.client().use { client ->
                runStream(client, bridge.host, bridge.clientKey, areaId, FakeDtls(sendFailsAfter = 2), timing) {
                    awaitCancellation()
                }
            }
        }
        assertEquals(Reason.Ended, e.reason)
        assertEquals("send failed", e.cause?.message)
        assertEquals(listOf("""{"action":"start"}"""), bridge.actions())
    }

    // Catches cleanup that cancellation skips: the caller's scope cancelled mid-stream must still close the session
    // and stop the area.
    @Test
    fun cancellationStillStopsArea() = run {
        val bridge = FakeHueBridge(listOf(area("inactive")))
        val dtls = FakeDtls()
        bridge.client().use { client ->
            val job = launch {
                runStream(
                    client,
                    bridge.host,
                    bridge.clientKey,
                    areaId,
                    dtls,
                    timing
                ) { awaitCancellation() }
            }
            waitFor { dtls.frameCount() >= 1 }
            job.cancelAndJoin()
        }
        assertEquals("inactive", bridge.status())
        assertTrue(dtls.closed)
    }
}
