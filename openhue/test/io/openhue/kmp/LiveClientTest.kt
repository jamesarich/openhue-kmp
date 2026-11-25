package io.openhue.kmp

import io.openhue.kmp.tls.env
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LiveClientTest {
    // Catches the platform engine's trust wiring rejecting the real bridge, with the id known and with it pinned
    // from the first handshake. Runs only with OPENHUE_LIVE=1 and the bridge variables set; prints LIVE-CLIENT-OK.
    @Test
    fun realBridgeListsItself() = runTest(timeout = 30.seconds) {
        if (env("OPENHUE_LIVE") != "1") return@runTest
        val host = checkNotNull(env("OPENHUE_BRIDGE_HOST")) { "OPENHUE_BRIDGE_HOST unset" }
        val bridgeId = checkNotNull(env("OPENHUE_BRIDGE_ID")) { "OPENHUE_BRIDGE_ID unset" }
        val appKey = checkNotNull(env("OPENHUE_APP_KEY")) { "OPENHUE_APP_KEY unset" }

        assertTrue(resolveBridgeId(host).equals(bridgeId, ignoreCase = true), "resolveBridgeId returned another id")
        HueClient(BridgeAddress(host, bridgeId = bridgeId), appKey).use { assertEquals(1, it.bridges.list().size) }
        HueClient(BridgeAddress(host), appKey).use { assertEquals(1, it.bridges.list().size) }
        println("LIVE-CLIENT-OK")
    }
}
