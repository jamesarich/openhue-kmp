package io.openhue.kmp.tls

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Fetches the TLS leaf served at [host]:[port] without judging it. */
internal expect suspend fun fetchLeafDer(host: String, port: Int): ByteArray

internal expect fun env(name: String): String?

class LiveTlsTest {
    // Catches the platform trust check rejecting the real bridge (root-bridge chain, uppercase CN-only leaf).
    // Runs only with OPENHUE_LIVE=1, OPENHUE_BRIDGE_HOST and OPENHUE_BRIDGE_ID set; prints LIVE-TLS-OK on success.
    @Test
    fun realBridgeLeafVerifies() = runTest(timeout = 30.seconds) {
        if (env("OPENHUE_LIVE") != "1") return@runTest
        val host = checkNotNull(env("OPENHUE_BRIDGE_HOST")) { "OPENHUE_BRIDGE_HOST unset" }
        val bridgeId = checkNotNull(env("OPENHUE_BRIDGE_ID")) { "OPENHUE_BRIDGE_ID unset" }
        val leaf = fetchLeafDer(host, 443)
        assertTrue(verifyBridgeChain(leaf, HueRootCertificates.pem, bridgeId), "bridge leaf failed verification")
        println("LIVE-TLS-OK")
    }
}
