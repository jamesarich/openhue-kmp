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
import io.openhue.kmp.model.LightGet
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HueResourceTypesTest {
    private val requests = mutableListOf<HttpRequestData>()

    private fun types(body: String = """{"errors":[],"data":[{"rid":"x","rtype":"light"}]}"""): HueResourceTypes {
        val engine = MockEngine { request ->
            requests += request
            respond(body, headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
        }
        return object : GeneratedHueClient(HueHttp(HttpClient(engine))) {}.resourceTypes
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    // Catches a runtime-typed update sent to the wrong path or re-encoded with fields the caller never set.
    @Test
    fun updateSendsTheBodyToTheTypesEndpoint() = runTest {
        types().update("light", "x", json("""{"dimming":{"brightness":40.0}}"""))

        val request = requests.single()
        assertEquals(HttpMethod.Put, request.method)
        assertEquals("/clip/v2/resource/light/x", request.url.encodedPath)
        assertEquals("""{"dimming":{"brightness":40.0}}""", request.body.toByteArray().decodeToString())
    }

    // Catches a misspelt field, an empty body or a body of only nulls becoming an empty update the bridge reports
    // as success: LightPut (spec: LightPut) has no `brightnes`, and null fields are not sent.
    @Test
    fun anUnknownFieldOrEmptyBodyIsRefusedBeforeAnyRequest() = runTest {
        val types = types()

        assertFailsWith<IllegalArgumentException> { types.update("light", "x", json("""{"brightnes":40}""")) }
        assertFailsWith<IllegalArgumentException> { types.update("light", "x", json("{}")) }
        assertFailsWith<IllegalArgumentException> { types.update("light", "x", json("""{"dimming":null}""")) }
        assertTrue(requests.isEmpty())
    }

    // Catches operations offered on types whose spec paths lack them: light has no POST or DELETE, bridge_home no
    // PUT, and a type-only request model (EntertainmentPut) can change nothing.
    @Test
    fun operationsTheSpecDoesNotDefineAreRefused() = runTest {
        val types = types()

        assertFailsWith<IllegalArgumentException> { types.delete("light", "x") }
        assertFailsWith<IllegalArgumentException> { types.create("light", json("""{"on":{"on":true}}""")) }
        assertFailsWith<IllegalArgumentException> { types.update("not_a_type", "x", json("""{"a":1}""")) }
        assertFalse("bridge_home" in types.updatable)
        assertFalse("entertainment" in types.updatable)
        assertEquals(setOf("room", "scene", "smart_scene", "zone"), types.creatable)
        assertEquals(setOf("device", "room", "scene", "smart_scene", "zone"), types.deletable)
        assertTrue(requests.isEmpty())
    }

    // Catches delete and get pointed at the collection instead of the item, and get decoding to the wrong model.
    @Test
    fun getAndDeleteAddressTheItem() = runTest {
        val reads = types("""{"errors":[],"data":[{"id":"r1","type":"light","on":{"on":true}}]}""")

        assertIs<LightGet>(reads.get("light", "r1"))
        types("""{"errors":[],"data":[{"rid":"r 2","rtype":"room"}]}""").delete("room", "r 2")

        assertEquals(
            listOf("/clip/v2/resource/light/r1", "/clip/v2/resource/room/r%202"),
            requests.map { it.url.encodedPath }
        )
        assertEquals(HttpMethod.Delete, requests.last().method)
    }
}
