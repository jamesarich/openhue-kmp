package io.openhue.kmp

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.openhue.kmp.events.SseTestEngine
import io.openhue.kmp.events.bridgeHello
import io.openhue.kmp.events.events
import io.openhue.kmp.events.sseEvent
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Keys are the spec's `/api` pairing example (openhue-api 1.2).
private const val APP_KEY = "a4e08834-0893-4013-b646-738582ec15c9"
private const val CLIENT_KEY = "8c7f2f7e-efb5-4b89-9b54-aac797040ea4"
private const val MASK = "<redacted>"
private const val HOST = "192.0.2.10"

class HueLoggingTest {
    private val bridge = BridgeAddress(HOST, bridgeId = "0017880000abcdef")
    private val lines = mutableListOf<String>()
    private val capture = HueLogger { _, message -> lines += message }

    private fun TestScope.engine(body: String, status: HttpStatusCode = HttpStatusCode.OK): MockEngine {
        val config = MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
            }
        }
        return MockEngine(config)
    }

    private fun client(engine: MockEngine, level: HueLogLevel) =
        HueClient(bridge, AppCredentials(APP_KEY, CLIENT_KEY)) {
            this.engine = engine
            logger = capture
            logLevel = level
        }

    private fun assertLoggedWithoutKeys(level: HueLogLevel, path: String) {
        val text = lines.joinToString("\n")
        assertTrue(lines.isNotEmpty(), "nothing logged at $level")
        assertTrue(path in text, "$level: $text")
        assertTrue(MASK in text, "$level: $text")
        assertFalse(APP_KEY in text, "$level: $text")
        assertFalse(CLIENT_KEY in text, "$level: $text")
    }

    // Catches the `hue-application-key` header printed as sent once headers are logged.
    @Test
    fun requestLogMasksAppKeyHeader() = runTest {
        for (level in listOf(HueLogLevel.HEADERS, HueLogLevel.BODY)) {
            lines.clear()
            val _ = client(engine("""{"errors":[],"data":[]}"""), level).use { it.lights.list() }

            assertLoggedWithoutKeys(level, "/clip/v2/resource/light")
        }
    }

    // Catches the pairing reply logged as received: its `username` and `clientkey` are the new keys.
    @Test
    fun pairingLogMasksNewKeys() = runTest {
        for (level in listOf(HueLogLevel.HEADERS, HueLogLevel.BODY)) {
            lines.clear()
            val reply = """[{"success":{"username":"$APP_KEY","clientkey":"$CLIENT_KEY"}}]"""

            val credentials = pair(bridge, "openhue-kmp#test") {
                engine = engine(reply)
                logger = capture
                logLevel = level
            }

            assertEquals(AppCredentials(APP_KEY, CLIENT_KEY), credentials)
            assertLoggedWithoutKeys(level, "/api")
        }
    }

    // Catches a known key echoed by the bridge reaching the exception message or the failure line in the log.
    @Test
    fun failureMessageMasksKnownKey() = runTest {
        for (level in listOf(HueLogLevel.HEADERS, HueLogLevel.BODY)) {
            lines.clear()
            val body = """{"errors":[{"description":"unauthorized user $APP_KEY"}]}"""

            val error = client(engine(body, HttpStatusCode.Forbidden), level).use { client ->
                assertFailsWith<HueApiException> { client.lights.list() }
            }

            assertEquals("HTTP 403: unauthorized user $MASK", error.message)
            assertLoggedWithoutKeys(level, "/clip/v2/resource/light")
        }
    }

    // Catches the header and JSON-field rules dropped from redact(): a key the client was not given (another app's,
    // or one in a pairing reply) is caught only by them.
    @Test
    fun redactMasksKeyHeaderAndFieldsWithoutKnownKeys() {
        val text = "hue-application-key: $APP_KEY {\"appKey\":\"$APP_KEY\", \"clientKey\": \"$CLIENT_KEY\"}"

        assertEquals(
            "hue-application-key: $MASK {\"appKey\":\"$MASK\", \"clientKey\": \"$MASK\"}",
            redact(text, emptyList()),
        )
    }

    // Catches the bridge host printed at INFO, the level an app leaves on in production.
    @Test
    fun infoLogsPathButNotHost() = runTest {
        val _ = client(engine("""{"errors":[],"data":[]}"""), HueLogLevel.INFO).use { it.lights.list() }

        val text = lines.joinToString("\n")
        assertTrue("/clip/v2/resource/light" in text, text)
        assertFalse(HOST in text, text)
    }

    // Catches event payloads written to the log: only connect and drop are logged, at any level.
    @Test
    fun eventStreamLogsConnectButNotBodies() = runTest {
        val batchId = "dbcbe13e-5528-4f1e-a174-bd2da08c965d"
        val data = """[{"creationtime":"2026-02-06T02:09:13Z","data":[],"id":"$batchId","type":"update"}]"""
        val engine = SseTestEngine(
            StandardTestDispatcher(testScheduler),
            listOf(SseTestEngine.Stream(listOf(bridgeHello, sseEvent("1770343753:0", data)))),
        ) { 0 }
        val client = HueClient(bridge, AppCredentials(APP_KEY, CLIENT_KEY)) {
            this.engine = engine
            logger = capture
            logLevel = HueLogLevel.BODY
        }

        val _ = client.events(clock = testScheduler.timeSource).take(1).toList()

        val text = lines.joinToString("\n")
        assertTrue(lines.isNotEmpty(), "stream connect not logged")
        assertFalse(batchId in text, text)
        assertFalse("creationtime" in text, text)
        client.close()
    }
}
