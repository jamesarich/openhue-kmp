package io.openhue.kmp.discovery

import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds

class LiveDiscoveryTest {
    // Catches JmDNS browsing the wrong interface, the wrong service type, or a TXT `bridgeid` / address not read, so
    // the real bridge is never found over mDNS. Runs only with OPENHUE_LIVE=1; prints LIVE-DISCOVERY-OK.
    @Test
    fun realBridgeFoundOverMdns() = runBlocking {
        if (System.getenv("OPENHUE_LIVE") != "1") return@runBlocking
        val host = checkNotNull(System.getenv("OPENHUE_BRIDGE_HOST")) { "OPENHUE_BRIDGE_HOST unset" }
        val bridgeId = checkNotNull(System.getenv("OPENHUE_BRIDGE_ID")) { "OPENHUE_BRIDGE_ID unset" }

        val found = discoverBridges(timeout = 5.seconds, useCloud = false)
            .firstOrNull { it.id.equals(bridgeId, ignoreCase = true) }

        assertNotNull(found, "bridge not found over mDNS within 5 s")
        assertEquals(DiscoveredBridge.Source.MDNS, found.source)
        assertEquals(host, found.host)
        assertEquals(443, found.port)
        println("LIVE-DISCOVERY-OK")
    }
}
