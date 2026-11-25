package io.openhue.kmp.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import io.openhue.kmp.HueHttp
import io.openhue.kmp.model.HueResource
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.On
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class GeneratedEndpointsTest {
    private val requests = mutableListOf<HttpRequestData>()

    private fun client(body: String): GeneratedHueClient {
        val engine = MockEngine { request ->
            requests += request
            respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        return object : GeneratedHueClient(HueHttp(HttpClient(engine))) {}
    }

    // Catches: an update sent to the wrong method or path, or a body that carries unset fields (`"dimming":null`),
    // which the bridge would try to apply.
    @Test
    fun updateSendsOnlySetFields() = runTest {
        val client = client("""{"errors":[],"data":[{"rid":"x","rtype":"light"}]}""")

        client.lights.update("x", LightPut(on = On(on = true)))

        val request = requests.single()
        assertEquals(HttpMethod.Put, request.method)
        assertEquals("/clip/v2/resource/light/x", request.url.encodedPath)
        assertEquals("""{"on":{"on":true}}""", request.body.toByteArray().decodeToString())
    }

    // Catches: `resources` pointed at a typed collection instead of the spec's root `/clip/v2/resource`, or its
    // items decoded as the spec's thin `ResourceGet` rather than the polymorphic `HueResource`.
    @Test
    fun resourcesListHitsRoot() = runTest {
        val client = client(
            """{"errors":[],"data":[""" +
                """{"id":"3f4ac4e4-1b2c-4d5e-8f90-a1b2c3d4e5f6","type":"light","on":{"on":false}},""" +
                """{"id":"y","type":"clip","foo":1}]}""",
        )

        val resources = client.resources.list()

        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("/clip/v2/resource", request.url.encodedPath)
        assertEquals(false, assertIs<LightGet>(resources[0]).on?.on)
        assertEquals("clip", assertIs<HueResource.Unknown>(resources[1]).type)
    }
}
