package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.openhue.kmp.api.LightApi
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.On
import io.openhue.kmp.model.ResourceIdentifier
import io.openhue.kmp.model.ResourceIdentifierRtype
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HueHttpTest {
    private val requests = mutableListOf<HttpRequestData>()

    private fun http(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HueHttp =
        HueHttp(
            HttpClient(
                MockEngine { request ->
                    requests += request
                    handler(request)
                },
            ),
        )

    private fun MockRequestHandleScope.json(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(body, status, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))

    // Catches an empty id reaching the wire: `get("")` would request the whole collection and return its first
    // light, so `HueHome.toggle("")` would flip an arbitrary one.
    @Test
    fun emptyResourceIdIsRefusedBeforeAnyRequest() = runTest {
        val http = http { json("""{"errors":[],"data":[]}""") }

        assertFailsWith<IllegalArgumentException> { LightApi(http).get("") }
        assertFailsWith<IllegalArgumentException> { LightApi(http).update("", LightPut()) }
        assertEquals(0, requests.size)
    }

    // Catches: the `data` array of the CLIP v2 envelope not unwrapped, or items not decoded with the given serializer.
    @Test
    fun listDecodesData() = runTest {
        val http = http {
            json(
                """{"errors":[],"data":[""" +
                    """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light","on":{"on":true}},""" +
                    """{"id":"0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d","type":"light","on":{"on":false}}]}""",
            )
        }

        val lights = http.list("/clip/v2/resource/light", LightGet.serializer())

        assertEquals(
            listOf("3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6", "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"),
            lights.map { it.id }
        )
        assertEquals(listOf(true, false), lights.map { it.on?.on })
        assertEquals(HttpMethod.Get, requests.single().method)
        assertEquals("/clip/v2/resource/light", requests.single().url.encodedPath)
    }

    // Catches: a GET of one resource (spec: still a `data` array) returned as a list or not unwrapped to its item.
    @Test
    fun singleReturnsFirstItem() = runTest {
        val http = http {
            json("""{"errors":[],"data":[{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light","on":{"on":true}}]}""")
        }

        val light = http.single("/clip/v2/resource/light/3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6", LightGet.serializer())

        assertEquals("3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6", light.id)
        assertEquals(true, light.on?.on)
    }

    // Catches: a write the bridge applied but flagged with an advisory `errors` entry (design: errors and warnings)
    // thrown as a failure instead of returned with warnings, or the request body not sent.
    @Test
    fun writeWithDataAndErrorsReturnsWarnings() = runTest {
        val http = http {
            json(
                """{"data":[{"rid":"a","rtype":"light"}],""" +
                    """"errors":[{"description":"device (light) is soft off, command may not have effect"}]}""",
                HttpStatusCode.MultiStatus,
            )
        }

        val result =
            http.write(HttpMethod.Put, "/clip/v2/resource/light/a", LightPut(on = On(on = true)), LightPut.serializer())

        assertEquals(
            HueWriteResult(
                data = listOf(ResourceIdentifier(rid = "a", rtype = ResourceIdentifierRtype.Light)),
                warnings = listOf(HueError("device (light) is soft off, command may not have effect")),
            ),
            result,
        )
        val request = requests.single()
        assertEquals(HttpMethod.Put, request.method)
        assertEquals("""{"on":{"on":true}}""", request.body.toByteArray().decodeToString())
    }

    // Catches: the bridge's recorded reply to a brightness write on a soft-off light (firmware 1978688000: HTTP 200, one
    // `data` entry, empty `errors`) losing its `data` or gaining a warning when the status is not 207.
    @Test
    fun softOffWriteAsRecordedReturnsDataWithoutWarnings() = runTest {
        val recorded = HueJson.parseToJsonElement(TestData.text("fixtures/1978688000/soft-off-write.json")).jsonObject
        val http = http {
            json(
                recorded.getValue("body").toString(),
                HttpStatusCode.fromValue(recorded.getValue("status").jsonPrimitive.int)
            )
        }

        val result =
            http.write(HttpMethod.Put, "/clip/v2/resource/light/a", LightPut(on = On(on = true)), LightPut.serializer())

        assertEquals(
            HueWriteResult(
                data = listOf(
                    ResourceIdentifier(
                        rid = "00000000-0000-4000-8000-0000000000a0",
                        rtype = ResourceIdentifierRtype.Light
                    )
                ),
                warnings = emptyList(),
            ),
            result,
        )
    }

    // Catches: a 2xx response carrying only `errors` treated as success (`single` would then have nothing to return).
    @Test
    fun errorsWithoutDataThrows() = runTest {
        val http = http { json("""{"errors":[{"description":"Not Found"}],"data":[]}""") }

        val e = assertFailsWith<HueApiException> { http.list("/clip/v2/resource/light", LightGet.serializer()) }

        assertEquals(200, e.status)
        assertEquals(listOf(HueError("Not Found")), e.errors)
    }

    // Catches: a non-2xx status ignored, or its `errors` (spec ErrorResponse: `errors` only, no `data`) dropped,
    // including from the message a log or stack trace shows.
    @Test
    fun non2xxThrowsWithErrors() = runTest {
        val http = http { json("""{"errors":[{"description":"unauthorized user"}]}""", HttpStatusCode.Forbidden) }

        val e = assertFailsWith<HueApiException> { http.list("/clip/v2/resource/light", LightGet.serializer()) }

        assertEquals(403, e.status)
        assertEquals(listOf(HueError("unauthorized user")), e.errors)
        assertEquals("HTTP 403: unauthorized user", e.message)
    }

    // Catches: a non-JSON error page (a proxy or a rebooting bridge) surfacing as a serialization error instead of
    // `HueApiException` with the status.
    @Test
    fun non2xxWithoutJsonBodyThrows() = runTest {
        val http = http {
            respond(
                "<html><body>Service Unavailable</body></html>",
                HttpStatusCode.ServiceUnavailable,
                headersOf(HttpHeaders.ContentType, ContentType.Text.Html.toString()),
            )
        }

        val e = assertFailsWith<HueApiException> {
            http.write<Unit>(HttpMethod.Delete, "/clip/v2/resource/scene/a", null, null)
        }

        assertEquals(503, e.status)
        assertEquals(emptyList(), e.errors)
    }

    // Catches: the application id read from the body or from the wrong path or header. A BSB002 on 1978688000 sends it
    // only as the `hue-application-id` header of `GET /auth/v1`, as Signify's EDK reads it.
    @Test
    fun applicationIdComesFromAuthHeader() = runTest {
        val client = HueClient(
            BridgeAddress("192.0.2.1"), "key",
            MockEngine { request ->
                requests += request
                respond("", HttpStatusCode.OK, headersOf("hue-application-id", "7a1c2f9e-3b4d-4e5f-8a6b-0c1d2e3f4a5b"))
            }
        )

        assertEquals("7a1c2f9e-3b4d-4e5f-8a6b-0c1d2e3f4a5b", client.applicationId())
        assertEquals("/auth/v1", requests.single().url.encodedPath)
    }

    // Catches: a bridge without `/auth/v1` (no header) returning an empty id instead of failing.
    @Test
    fun missingApplicationIdHeaderIsProtocolError() = runTest {
        val http = http { respond("", HttpStatusCode.OK) }

        assertFailsWith<HueProtocolException> { http.header("/auth/v1", "hue-application-id") }
    }
}
