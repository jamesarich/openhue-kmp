package io.openhue.kmp.events

import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.HueClient
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.tls.env
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LiveEventsTest {
    // Catches the eventstream failing on the platform engine against the real bridge (SSE over the pinned TLS client,
    // app key header, batch decoding). No visible change: it nudges the brightness of a light that is off and puts it
    // back. Runs only with OPENHUE_LIVE=1 and the bridge variables set; prints LIVE-EVENTS-OK.
    @Test
    fun offLightBrightnessNudgeArrivesAsEvent() = runTest(timeout = 60.seconds) {
        if (env("OPENHUE_LIVE") != "1") return@runTest
        val host = checkNotNull(env("OPENHUE_BRIDGE_HOST")) { "OPENHUE_BRIDGE_HOST unset" }
        val bridgeId = checkNotNull(env("OPENHUE_BRIDGE_ID")) { "OPENHUE_BRIDGE_ID unset" }
        val appKey = checkNotNull(env("OPENHUE_APP_KEY")) { "OPENHUE_APP_KEY unset" }

        // Real time: the stream, its backoff and the wait below must not run on the virtual clock.
        withContext(Dispatchers.Default) {
            HueClient(BridgeAddress(host, bridgeId = bridgeId), appKey).use { client ->
                val light = client.lights.list()
                    .filter { it.on?.on == false && it.dimming?.brightness != null }
                    .maxByOrNull { it.id }
                    ?: error("no dimmable light is off; not touching any light")
                val original = checkNotNull(light.dimming?.brightness)
                val nudged = if (original >= 2.0) original - 1.0 else original + 1.0

                val seen = CompletableDeferred<Unit>()
                val watcher = launch {
                    client.events().collect { event ->
                        if (event is HueEvent.Batch && event.resources.any { it.id == light.id }) seen.complete(Unit)
                    }
                }
                try {
                    delay(2.seconds)
                    client.lights.update(light.id, LightPut(dimming = Dimming(brightness = nudged)))
                    val arrived = withTimeoutOrNull(10.seconds) { seen.await() } != null
                    assertTrue(arrived, "no event named the off light within 10 s")
                } finally {
                    withContext(NonCancellable) {
                        client.lights.update(light.id, LightPut(dimming = Dimming(brightness = original)))
                    }
                    watcher.cancel()
                }
            }
        }
        println("LIVE-EVENTS-OK")
    }

    // Catches the platform engine's pin rejection retried as a disconnect, so `events()` on the wrong bridge would hang
    // without an error. The real bridge serves its own id, so a different id fails the pin during the handshake: no
    // request reaches the bridge's API and no real key is sent. Prints LIVE-EVENTS-PIN-OK.
    @Test
    fun wrongBridgeIdEndsEventFlow() = runTest(timeout = 60.seconds) {
        if (env("OPENHUE_LIVE") != "1") return@runTest
        val host = checkNotNull(env("OPENHUE_BRIDGE_HOST")) { "OPENHUE_BRIDGE_HOST unset" }
        check(
            !env("OPENHUE_BRIDGE_ID").equals(
                FAKE_BRIDGE_ID,
                ignoreCase = true
            )
        ) { "the real bridge id is the fake one" }

        withContext(Dispatchers.Default) {
            HueClient(BridgeAddress(host, bridgeId = FAKE_BRIDGE_ID), "not-an-app-key").use { client ->
                val result = runCatching { withTimeout(20.seconds) { client.events().first() } }
                val error =
                    assertNotNull(result.exceptionOrNull(), "events() emitted from a bridge that failed the pin")
                assertFalse(error is TimeoutCancellationException, "events() kept retrying the pin rejection")
                println("pin rejection: ${error::class.simpleName} caused by ${error.cause?.let { it::class.simpleName }}")
            }
        }
        println("LIVE-EVENTS-PIN-OK")
    }
}

private const val FAKE_BRIDGE_ID = "0017880000abcdef"
