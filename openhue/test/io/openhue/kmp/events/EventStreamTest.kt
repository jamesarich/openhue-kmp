package io.openhue.kmp.events

import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.http.HttpHeaders
import io.openhue.kmp.AppCredentials
import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.HueApiException
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueError
import io.openhue.kmp.HueProtocolException
import io.openhue.kmp.events.SseTestEngine.Pause
import io.openhue.kmp.events.SseTestEngine.Status
import io.openhue.kmp.events.SseTestEngine.Step
import io.openhue.kmp.events.SseTestEngine.Stream
import io.openhue.kmp.events.SseTestEngine.Unreachable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// Events from the spec's text/event-stream example. The second carries two batches in one `data:` array.
private const val ID_1 = "1770343753:0"
private const val DATA_1 =
    """[{"creationtime":"2026-02-06T02:09:13Z","data":[{"id":"1e3d9a73-7069-40ed-a889-051763348737","id_v1":"/lights/20","on":{"on":false},"owner":{"rid":"9dcb0171-4b4f-4c47-874f-6b56bde667a0","rtype":"device"},"service_id":0,"type":"light"}],"id":"dbcbe13e-5528-4f1e-a174-bd2da08c965d","type":"update"}]"""
private const val ID_2 = "1770343754:0"
private const val DATA_2 =
    """[{"creationtime":"2026-02-06T02:09:14Z","data":[{"id":"1e3d9a73-7069-40ed-a889-051763348737","id_v1":"/lights/20","on":{"on":true},"owner":{"rid":"9dcb0171-4b4f-4c47-874f-6b56bde667a0","rtype":"device"},"service_id":0,"type":"light"}],"id":"fb3f562c-85f9-4a58-a322-9f1dfed6523d","type":"update"},{"creationtime":"2026-02-06T02:09:14Z","data":[{"dimming":{"brightness":66.8},"id":"96af506d-a5bb-449f-8988-56f295d04112","id_v1":"/groups/87","on":{"on":true},"owner":{"rid":"01643626-e52f-410c-8a74-e2267c4878f3","rtype":"room"},"type":"grouped_light"}],"id":"fa3295e1-aa6f-40b7-8988-69bfc12c3695","type":"update"}]"""
private const val ID_3 = "1770343762:0"
private const val DATA_3 =
    """[{"creationtime":"2026-02-06T02:09:22Z","data":[{"dimming":{"brightness":59.68},"id":"639d878e-add1-4dca-89d5-a141ce4bd10b","id_v1":"/lights/12","owner":{"rid":"c6328005-e4dd-4470-8b4d-5408f393d4a6","rtype":"device"},"service_id":0,"type":"light"}],"id":"d4b9453b-e5c5-48fc-9492-12cfee4ef5fa","type":"update"}]"""

private const val BATCH_1 = "dbcbe13e-5528-4f1e-a174-bd2da08c965d"
private const val BATCH_2A = "fb3f562c-85f9-4a58-a322-9f1dfed6523d"
private const val BATCH_2B = "fa3295e1-aa6f-40b7-8988-69bfc12c3695"
private const val BATCH_3 = "d4b9453b-e5c5-48fc-9492-12cfee4ef5fa"
private const val RESYNC = "ResyncNeeded"

class EventStreamTest {
    private fun TestScope.engine(vararg steps: Step): SseTestEngine {
        val start = testScheduler.timeSource.markNow()
        return SseTestEngine(
            StandardTestDispatcher(testScheduler),
            steps.toList()
        ) { start.elapsedNow().inWholeMilliseconds }
    }

    private fun TestScope.events(engine: SseTestEngine): Flow<HueEvent> =
        HueClient(BridgeAddress("192.0.2.10", bridgeId = "0017880000abcdef"), "test-app-key", engine)
            .events(clock = testScheduler.timeSource)

    private fun List<HueEvent>.labels() = map {
        when (it) {
            is HueEvent.Batch -> it.id
            HueEvent.ResyncNeeded -> RESYNC
        }
    }

    // Catches batches dropped or reordered: every batch in every `data:` array must come out, in stream order.
    @Test
    fun emitsBatchesInOrder() = runTest {
        val engine =
            engine(Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1), sseEvent(ID_2, DATA_2), sseEvent(ID_3, DATA_3))))

        val events = events(engine).take(4).toList()

        assertEquals(listOf(BATCH_1, BATCH_2A, BATCH_2B, BATCH_3), events.labels())
        assertEquals("/eventstream/clip/v2", engine.requests.single().url.encodedPath)
    }

    // Catches a reconnect that starts from "now" instead of resuming: the bridge replays buffered events only when
    // the last SSE id comes back as If-None-Match.
    @Test
    fun reconnectSendsLastIdAsIfNoneMatch() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val events = events(engine).take(2).toList()

        assertEquals(listOf(BATCH_1, BATCH_3), events.labels())
        assertNull(engine.requests[0].headers[HttpHeaders.IfNoneMatch])
        assertEquals(ID_1, engine.requests[1].headers[HttpHeaders.IfNoneMatch])
    }

    // Catches a resync on every reconnect: a drop well inside the bridge's buffer window resumes without one.
    @Test
    fun shortDisconnectDoesNotResync() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            Unreachable(after = 30.seconds),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val events = events(engine).take(2).toList()

        assertEquals(listOf(BATCH_1, BATCH_3), events.labels())
    }

    // Catches a long outage resumed silently: past the 2-minute window the bridge may have dropped events, so
    // ResyncNeeded must come before anything from the new connection.
    @Test
    fun longDisconnectEmitsResyncNeeded() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            Unreachable(after = 3.minutes),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val events = events(engine).take(3).toList()

        assertEquals(listOf(BATCH_1, RESYNC, BATCH_3), events.labels())
    }

    // Catches the window measured from the last event or the connect: a quiet home sends nothing for long stretches
    // while the connection is healthy, so only the time since the read failed counts.
    @Test
    fun quietStreamThenShortDropDoesNotResync() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1), Pause(10.minutes))),
            Unreachable(after = 5.seconds),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val events = events(engine).take(2).toList()

        assertEquals(listOf(BATCH_1, BATCH_3), events.labels())
    }

    // Catches a silent gap after a drop with nothing to resume from: the bridge's hello carries no id, so a stream
    // that dropped before its first event reconnects without If-None-Match and the bridge replays nothing.
    @Test
    fun dropBeforeFirstEventIdResyncs() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, Pause(10.minutes))),
            Unreachable(after = 5.seconds),
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
        )

        val events = events(engine).take(2).toList()

        assertEquals(listOf(RESYNC, BATCH_1), events.labels())
        assertNull(engine.requests[2].headers[HttpHeaders.IfNoneMatch])
    }

    // Catches the window restarting on every drop: a connection that keeps reconnecting and dropping before it
    // delivers anything has been losing events since the first drop, so past 2 minutes in total it must resync.
    @Test
    fun flappingConnectionResyncsAfterTotalGap() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            Unreachable(after = 50.seconds),
            Stream(listOf(bridgeHello)),
            Unreachable(after = 50.seconds),
            Stream(listOf(bridgeHello)),
            Unreachable(after = 50.seconds),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val events = events(engine).take(3).toList()

        assertEquals(listOf(BATCH_1, RESYNC, BATCH_3), events.labels())
        assertEquals(ID_1, engine.requests.last().headers[HttpHeaders.IfNoneMatch])
    }

    // Catches a loss window that never closes: once a resumed stream delivers again, the next outage is measured
    // from its own drop, not from the earlier one.
    @Test
    fun deliveryAfterReconnectRestartsWindow() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            Unreachable(after = 30.seconds),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3), Pause(3.minutes))),
            Unreachable(after = 5.seconds),
            Stream(listOf(bridgeHello, sseEvent(ID_2, DATA_2))),
        )

        val events = events(engine).take(4).toList()

        assertEquals(listOf(BATCH_1, BATCH_3, BATCH_2A, BATCH_2B), events.labels())
    }

    // Catches a broken reconnect schedule: failed connects back off 1 s, doubling to a 30 s cap, and a session that
    // delivers resets it to 1 s. Without the reset, one long outage would slow every later short drop to 30 s.
    @Test
    fun reconnectBackoffDoublesToCapAndResetsAfterDelivery() = runTest {
        val down = Unreachable(after = 0.seconds)
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            down, down, down, down, down, down, down,
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
            down,
            Stream(listOf(bridgeHello, sseEvent(ID_2, DATA_2))),
        )

        val events = events(engine).take(4).toList()

        assertEquals(listOf(BATCH_1, BATCH_3, BATCH_2A, BATCH_2B), events.labels())
        val expectedGaps = listOf(1L, 1, 2, 4, 8, 16, 30, 30, 1, 1).map { it * 1000 }
        assertEquals(expectedGaps, engine.requestTimes.zipWithNext { a, b -> b - a })
    }

    // Catches a backoff that resets on connect: a bridge that accepts the stream and closes it after only its hello
    // would otherwise be reconnected every second for as long as it keeps doing so.
    @Test
    fun streamsThatCloseBeforeAnyEventBackOff() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
            Stream(listOf(bridgeHello)),
            Stream(listOf(bridgeHello)),
            Stream(listOf(bridgeHello)),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val events = events(engine).take(2).toList()

        assertEquals(listOf(BATCH_1, BATCH_3), events.labels())
        assertEquals(listOf(1L, 1, 2, 4).map { it * 1000 }, engine.requestTimes.zipWithNext { a, b -> b - a })
    }

    // Catches the stream inheriting the client's 30 s socket timeout: a quiet home sends nothing for minutes, and the
    // engine would cut a healthy connection after 30 s without a byte. The design asks for an infinite socket timeout
    // on this request only.
    @Test
    fun streamRequestHasInfiniteSocketTimeout() = runTest {
        val engine = engine(Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))))

        assertEquals(listOf(BATCH_1), events(engine).take(1).toList().labels())
        val timeout = engine.requests.single().getCapabilityOrNull(HttpTimeoutCapability)
        assertEquals(HttpTimeoutConfig.INFINITE_TIMEOUT_MS, timeout?.socketTimeoutMillis)
    }

    // Catches the client's requestTimeout reaching the stream's request: it is one request that lasts for hours. Ktor
    // 3.6 exempts SSE from its own request timer, so the engine-facing timeout is checked too, for engines and Ktor
    // versions that honor it.
    @Test
    fun requestTimeoutDoesNotEndStream() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1), Pause(1.minutes), sseEvent(ID_2, DATA_2))),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )
        val client = HueClient(BridgeAddress("192.0.2.10", bridgeId = "0017880000abcdef"), AppCredentials("k", null)) {
            this.engine = engine
            requestTimeout = 5.seconds
        }

        val events = client.events(clock = testScheduler.timeSource).take(3).toList()

        assertEquals(listOf(BATCH_1, BATCH_2A, BATCH_2B), events.labels())
        assertEquals(1, engine.requests.size)
        val timeout = engine.requests.single().getCapabilityOrNull(HttpTimeoutCapability)
        assertEquals(HttpTimeoutConfig.INFINITE_TIMEOUT_MS, timeout?.requestTimeoutMillis)
    }

    // Catches an auth failure treated as a disconnect: retrying a revoked app key forever would hide the error.
    @Test
    fun unauthorizedEndsFlowWithError() = runTest {
        val engine = engine(
            Status(403, """{"errors":[{"description":"unauthorized user"}],"data":[]}"""),
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
        )

        val error = assertFailsWith<HueApiException> { events(engine).toList() }

        assertEquals(403, error.status)
        assertEquals(listOf(HueError("unauthorized user")), error.errors)
        assertEquals(1, engine.requests.size)
    }

    // Catches a bridge that answers 503 while it restarts ending the flow: README promises the stream reconnects, and
    // only 4xx statuses such as 403 mean the request itself is wrong.
    @Test
    fun serverErrorsAndRateLimitsReconnect() = runTest {
        val engine = engine(
            Status(503, """{"errors":[],"data":[]}"""),
            Status(429, """{"errors":[],"data":[]}"""),
            Stream(listOf(bridgeHello, sseEvent(ID_1, DATA_1))),
        )

        val events = events(engine).take(1).toList()

        assertEquals(listOf(BATCH_1), events.labels())
        assertEquals(3, engine.requests.size)
    }

    // Catches an undecodable event retried as a disconnect: resuming from the same id would replay it forever.
    @Test
    fun undecodableDataEndsFlowWithError() = runTest {
        val engine = engine(
            Stream(listOf(bridgeHello, sseEvent(ID_1, """{"not":"an array"}"""))),
            Stream(listOf(bridgeHello, sseEvent(ID_3, DATA_3))),
        )

        val _ = assertFailsWith<HueProtocolException> { events(engine).toList() }

        assertEquals(1, engine.requests.size)
    }
}
