package io.openhue.kmp.discovery

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import io.openhue.kmp.HueTransportException
import io.openhue.kmp.discovery.DiscoveredBridge.Source
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class DiscoveryTest {
    // Catches the cloud response mapped with the wrong field names (`internalipaddress`, not `ip`) or fetched from
    // another URL. Body shape as served by https://discovery.meethue.com/ on 2026-11-24.
    @Test
    fun cloudParsesResponse() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        val client = HttpClient(
            MockEngine { request ->
                requests += request
                respond(
                    """[{"id":"0017880000abcdef","internalipaddress":"192.0.2.10","port":443}]""",
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            },
        )

        val bridges = cloudDiscovery(client)

        assertEquals(listOf(DiscoveredBridge("0017880000abcdef", "192.0.2.10", 443, Source.CLOUD)), bridges)
        assertEquals("https://discovery.meethue.com/", requests.single().url.toString())
    }

    // Catches one bridge listed twice because the sources disagree on the id's case, and the cloud entry winning
    // because it arrived first: mDNS answers come from the bridge itself on this network, the cloud entry can be
    // stale.
    @Test
    fun mergeDeduplicatesById() = runTest {
        val mdns = flow {
            delay(1.seconds)
            emit(DiscoveredBridge("0017880000ABCDEF", "192.0.2.10", 443, Source.MDNS))
        }
        val cloud = suspend { listOf(DiscoveredBridge("0017880000abcdef", "192.0.2.11", 443, Source.CLOUD)) }

        val bridges = discoverBridges(mdns, cloud).toList()

        assertEquals(listOf(DiscoveredBridge("0017880000ABCDEF", "192.0.2.10", 443, Source.MDNS)), bridges)
    }

    // Catches an mDNS failure (no multicast permission, no network interface) escaping as a raw exception, and
    // discarding the cloud result that could still find the bridge.
    @Test
    fun mdnsFailureStillYieldsCloud() = runTest {
        val mdns = flow<DiscoveredBridge> { throw IllegalStateException("no multicast lock") }
        val cloud = suspend { listOf(DiscoveredBridge("0017880000abcdef", "192.0.2.11", 443, Source.CLOUD)) }

        val bridges = discoverBridges(mdns, cloud).toList()

        assertEquals(listOf(DiscoveredBridge("0017880000abcdef", "192.0.2.11", 443, Source.CLOUD)), bridges)
    }

    // Catches an mDNS failure with nothing else found reported as anything but the documented exception type.
    @Test
    fun mdnsFailureWithoutResultsIsTransportException() = runTest {
        val mdns = flow<DiscoveredBridge> { throw IllegalStateException("no multicast lock") }

        assertFailsWith<HueTransportException> { discoverBridges(mdns, null).toList() }
    }

    // Catches a cloud lookup failure (offline, rate-limited) ending the whole flow, which would hide a bridge mDNS
    // found on the local network.
    @Test
    fun cloudFailureStillYieldsMdns() = runTest {
        val mdns = flow {
            delay(1.seconds)
            emit(DiscoveredBridge("0017880000abcdef", "192.0.2.10", 443, Source.MDNS))
        }
        val cloud = suspend { throw IOException("discovery.meethue.com unreachable") }

        val bridges = discoverBridges(mdns, cloud).toList()

        assertEquals(listOf(DiscoveredBridge("0017880000abcdef", "192.0.2.10", 443, Source.MDNS)), bridges)
    }
}
