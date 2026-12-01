package io.openhue.kmp.syncbox

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SyncBoxClientTest {
    private val address = SyncBoxAddress("192.0.2.10")
    private val requests = mutableListOf<Triple<HttpMethod, String, String>>()
    private val authHeaders = mutableListOf<String?>()

    private fun client(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        SyncBoxClient(address, "tok") {
            engine = MockEngine { request ->
                requests += Triple(request.method, request.url.toString(), request.body.toByteArray().decodeToString())
                authHeaders += request.headers[HttpHeaders.Authorization]
                handler(request)
            }
        }

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))

    // Catches a wrong base path, a missing bearer token, or a field renamed away from what the fixture documents.
    @Test
    fun stateReadsTheFixtureWithBearerAuth() = runTest {
        val state = client { json(SyncBoxFixtures.STATE) }.state()

        assertEquals(listOf(Triple(HttpMethod.Get, "https://192.0.2.10/api/v1", "")), requests)
        assertEquals(listOf<String?>("Bearer tok"), authHeaders)
        assertEquals("HSB2", state.device?.deviceType)
        assertEquals("11111111-2222-3333-4444-555555555555", state.hue?.groupId)
        assertEquals("Living room", state.hue?.groups?.get("11111111-2222-3333-4444-555555555555")?.name)
        assertEquals(5, state.hue?.groups?.get("11111111-2222-3333-4444-555555555555")?.numLights)
        assertEquals(true, state.hue?.groups?.get("11111111-2222-3333-4444-555555555555")?.active)
        assertEquals("connected", state.hue?.connectionState)
        assertEquals(true, state.execution?.syncActive)
        assertEquals(SyncMode.Game, state.execution?.mode)
        assertEquals(SyncMode.Video, state.execution?.lastSyncMode)
        assertEquals(HdmiSource.Input2, state.execution?.hdmiSource)
        assertEquals("11111111-2222-3333-4444-555555555555", state.execution?.hueTarget)
        assertEquals(200, state.execution?.brightness)
        assertEquals(SyncIntensity.Intense, state.execution?.game?.intensity)
        assertEquals(false, state.execution?.game?.backgroundLighting)
        assertEquals("melancholicEnergetic", state.execution?.music?.palette)
        assertEquals("linked", state.hdmi?.input2?.status)
        assertEquals(state.hdmi?.input2, state.hdmi?.port(HdmiSource.Input2))
        assertNull(state.hdmi?.output?.lastSyncMode)
        assertEquals("1920 x 1080 @ 60000 - SDR", state.hdmi?.contentSpecs)
        assertEquals(true, state.hdmi?.videoSyncSupported)
        assertEquals(true, state.hdmi?.audioSyncSupported)
    }

    // Catches scalar capabilities inside hdmi (like contentSpecs) failing state decoding as if every key were a port.
    @Test
    fun hdmiScalarCapabilitiesAndUnknownSourceDecodeCleanly() = runTest {
        val body = """{"hdmi":{"input1":{"name":"Box","status":"plugged"},""" +
            """"contentSpecs":"0 x 0 @ 0 - SDR","videoSyncSupported":true,"audioSyncSupported":false,"extra":1}}"""
        val state = client { json(body) }.state()
        assertEquals("0 x 0 @ 0 - SDR", state.hdmi?.contentSpecs)
        assertEquals(true, state.hdmi?.videoSyncSupported)
        assertEquals(false, state.hdmi?.audioSyncSupported)
        assertEquals("Box", state.hdmi?.port(HdmiSource.Input1)?.name)
        assertNull(state.hdmi?.port(HdmiSource("input9")))
    }

    // Catches a mode this library does not know failing the whole state read when firmware adds one.
    @Test
    fun unknownModesDecodeAsTheirString() = runTest {
        val state = client { json("""{"execution":{"mode":"cinema","hdmiSource":"input9"}}""") }.state()
        assertEquals("cinema", state.execution?.mode?.value)
        assertEquals("input9", state.execution?.hdmiSource?.value)
    }

    // Catches an update that sends null fields, which would reset what the caller did not mean to change.
    @Test
    fun updateSendsOnlyTheFieldsSet() = runTest {
        val box = client { json("{}") }
        box.setSyncActive(false)
        box.setMode(SyncMode.Music)
        box.setHdmiSource(HdmiSource.Input3)
        box.updateExecution(SyncBoxExecutionUpdate(game = SyncModeSettings(intensity = SyncIntensity.Subtle)))

        assertEquals(
            listOf(
                """{"syncActive":false}""",
                """{"mode":"music"}""",
                """{"hdmiSource":"input3"}""",
                """{"game":{"intensity":"subtle"}}""",
            ),
            requests.map { it.third },
        )
        assertTrue(requests.all { it.first == HttpMethod.Put && it.second == "https://192.0.2.10/api/v1/execution" })
    }

    // Catches the area being sent to /execution or under the wrong key.
    @Test
    fun selectHueAreaPutsGroupIdToHue() = runTest {
        client { json("{}") }.selectHueArea("area-1")
        val expected = Triple(HttpMethod.Put, "https://192.0.2.10/api/v1/hue", """{"groupId":"area-1"}""")
        assertEquals(expected, requests.single())
    }

    // Catches an error body being dropped, so callers cannot tell a bad token from an unreachable box.
    @Test
    fun errorsCarryStatusCodeAndMessage() = runTest {
        val e = assertFailsWith<SyncBoxApiException> {
            val _ = client { json(SyncBoxFixtures.UNAUTHORIZED, HttpStatusCode.Unauthorized) }.state()
        }
        assertEquals(401, e.status)
        assertEquals(1, e.code)
        assertEquals("Unauthorized", e.apiMessage)
    }

    // Catches a non-JSON 2xx escaping as a raw serialization error.
    @Test
    fun garbageBodyIsAProtocolError() = runTest {
        assertFailsWith<SyncBoxProtocolException> { val _ = client { json("<html>") }.state() }
    }

    // Catches a connection failure escaping as a raw exception.
    @Test
    fun connectionFailureIsATransportError() = runTest {
        assertFailsWith<SyncBoxTransportException> { val _ = client { throw IOException("no route") }.state() }
    }

    // Catches registration giving up on the first 400, which is the box's answer until its button is held.
    @Test
    fun registrationWaitsForTheButton() = runTest {
        var calls = 0
        val registration = registerSyncBox(
            address,
            "openhue-kmp",
            "test",
            timeout = 30.seconds,
            pollInterval = 1.seconds,
        ) {
            engine = MockEngine { request ->
                calls++
                assertEquals("https://192.0.2.10/api/v1/registrations", request.url.toString())
                assertEquals(
                    """{"appName":"openhue-kmp","instanceName":"test"}""",
                    request.body.toByteArray().decodeToString(),
                )
                assertNull(request.headers[HttpHeaders.Authorization])
                if (calls < 3) {
                    json(SyncBoxFixtures.PENDING, HttpStatusCode.BadRequest)
                } else {
                    json(SyncBoxFixtures.REGISTRATION)
                }
            }
        }
        assertEquals(3, calls)
        assertEquals("7", registration.registrationId)
        assertEquals("secret-token-value", registration.accessToken)
    }

    // Catches a registration that polls forever when nobody presses the button.
    @Test
    fun registrationStopsAfterTheTimeout() = runTest {
        var calls = 0
        val e = assertFailsWith<SyncBoxApiException> {
            registerSyncBox(address, "a", "b", timeout = 3.seconds, pollInterval = 1.seconds) {
                engine = MockEngine {
                    calls++
                    json(SyncBoxFixtures.PENDING, HttpStatusCode.BadRequest)
                }
            }
        }
        assertEquals(400, e.status)
        assertEquals(4, calls) // at 0, 1, 2 and 3 s
    }

    // Catches the access token leaking into logs through toString.
    @Test
    fun registrationHidesTheTokenInToString() {
        val text = SyncBoxRegistration("7", "secret-token-value", "ab").toString()
        assertFalse("secret-token-value" in text)
    }

    // Catches a non-400 failure being retried as if the button were pending.
    @Test
    fun registrationDoesNotRetryOtherErrors() = runTest {
        var calls = 0
        assertFailsWith<SyncBoxApiException> {
            registerSyncBox(address, "a", "b") {
                engine = MockEngine {
                    calls++
                    json("{}", HttpStatusCode.InternalServerError)
                }
            }
        }
        assertEquals(1, calls)
    }

    // Catches a takeover that leaves the box off after the block, or never turns it off before.
    @Test
    fun withSyncPausedTurnsSyncOffThenBackOn() = runTest {
        val box = client { json(SyncBoxFixtures.STATE_ACTIVE) }
        val result = box.withSyncPaused {
            requests += Triple(HttpMethod.Get, "block", "")
            42
        }
        assertEquals(42, result)
        assertEquals(
            listOf("GET", "PUT", "block", "PUT"),
            requests.map { if (it.second == "block") "block" else it.first.value },
        )
        val puts = requests.filter { it.first == HttpMethod.Put }.map { it.third }
        assertEquals(listOf("""{"syncActive":false}""", """{"syncActive":true}"""), puts)
    }

    // Catches a box that was already off being turned on by the takeover.
    @Test
    fun withSyncPausedLeavesAnInactiveBoxAlone() = runTest {
        client { json(SyncBoxFixtures.STATE_INACTIVE) }.withSyncPaused { }
        assertEquals(listOf(HttpMethod.Get), requests.map { it.first })
    }

    // Catches sync staying off when the block throws, and the block's own error being replaced by a restore error.
    @Test
    fun withSyncPausedRestoresAfterAFailureAndKeepsItsError() = runTest {
        var puts = 0
        val box = client { request ->
            if (request.method == HttpMethod.Put && ++puts == 2) {
                json(SyncBoxFixtures.UNAUTHORIZED, HttpStatusCode.Unauthorized)
            } else {
                json(SyncBoxFixtures.STATE_ACTIVE)
            }
        }
        val e = assertFailsWith<IllegalStateException> {
            box.withSyncPaused { throw IllegalStateException("stream failed") }
        }
        assertEquals("stream failed", e.message)
        assertEquals(2, puts)
        assertTrue(e.suppressedExceptions.single() is SyncBoxApiException)
    }

    // Catches the state flow emitting every poll instead of only changes, and not polling at the interval.
    @Test
    fun statesEmitsOnlyChanges() = runTest {
        val bodies = ArrayDeque(
            listOf(SyncBoxFixtures.STATE_ACTIVE, SyncBoxFixtures.STATE_ACTIVE, SyncBoxFixtures.STATE_INACTIVE),
        )
        val box = client { json(bodies.removeFirst()) }
        val seen = box.states(100.milliseconds).take(2).toList()
        assertEquals(listOf(true, false), seen.map { it.execution?.syncActive })
        assertEquals(3, requests.size)
    }

    // Catches a zero interval turning the poll into a busy loop.
    @Test
    fun statesRejectsANonPositiveInterval() {
        assertFailsWith<IllegalArgumentException> { client { json("{}") }.states(0.milliseconds) }
    }

    // Catches an IPv6 literal producing an invalid URL.
    @Test
    fun ipv6HostsAreBracketed() = runTest {
        val box = SyncBoxClient(SyncBoxAddress("fe80::1", 8443), "tok") {
            engine = MockEngine { request ->
                requests += Triple(request.method, request.url.toString(), "")
                json("{}")
            }
        }
        val _ = box.state()
        assertEquals("https://[fe80::1]:8443/api/v1", requests.single().second)
    }
}
