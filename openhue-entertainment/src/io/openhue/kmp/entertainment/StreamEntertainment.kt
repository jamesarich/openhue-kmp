@file:OptIn(ExperimentalAtomicApi::class)

package io.openhue.kmp.entertainment

import io.openhue.kmp.HueApiException
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueConnection
import io.openhue.kmp.HueException
import io.openhue.kmp.HueStreamException
import io.openhue.kmp.HueStreamException.Reason
import io.openhue.kmp.applicationId
import io.openhue.kmp.events.HueEvent
import io.openhue.kmp.events.events
import io.openhue.kmp.model.EntertainmentConfigurationAction
import io.openhue.kmp.model.EntertainmentConfigurationGet
import io.openhue.kmp.model.EntertainmentConfigurationPut
import io.openhue.kmp.model.EntertainmentConfigurationStatus
import io.openhue.kmp.model.EventType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Streams to entertainment configuration [configurationId] on this connection's bridge while [block] runs, with the
 * client key stored at pairing. See [HueClient.streamEntertainment].
 */
public suspend fun <T> HueConnection.streamEntertainment(
    configurationId: String,
    block: suspend EntertainmentStream.() -> T,
): T = client.streamEntertainment(bridge.host, bridge.credentials.clientKey, configurationId, block)

/**
 * Streams to entertainment configuration [configurationId] on the bridge at [host] while [block] runs, and returns
 * its result. [clientKey] is the Entertainment API key from pairing.
 *
 * The configuration is started, a DTLS session is opened to the bridge, and every channel's latest color is sent 50
 * times a second until [block] returns or throws; then the session is closed and the configuration stopped, even on
 * cancellation. Lights show the stream only while it runs.
 *
 * Fails with [HueStreamException]: [Reason.NoClientKey] without a valid key, [Reason.Busy] when the configuration is
 * already streaming, [Reason.HandshakeFailed] when no DTLS session opens, and [Reason.Ended] (cancelling [block])
 * when the stream ends without [block]: the bridge closed the session or reported the configuration inactive, as
 * it does when another app stops it, or the network failed. The configuration is then left to the bridge, so a
 * stream another app has started since is not stopped. Without the event stream, only the DTLS session can report
 * the end.
 */
public suspend fun <T> HueClient.streamEntertainment(
    host: String,
    clientKey: String?,
    configurationId: String,
    block: suspend EntertainmentStream.() -> T,
): T = runStream(this, host, clientKey, configurationId, platformDtls(), StreamTiming(), block)

/** How the session paces itself; tests shorten it. */
internal class StreamTiming(
    val frameInterval: Duration = 20.milliseconds,
    val handshakeAttempts: Int = 3,
    val handshakeTimeout: Duration = 2.seconds,
    // Signify's EDK waits this long after `start`, and between attempts, before each handshake.
    val handshakeDelay: Duration = 500.milliseconds,
)

private const val DTLS_PORT = 2100
private const val CLIENT_KEY_HEX_LENGTH = 32

// Signify's EDK treats these `start` replies as "bridge busy".
private val BUSY_STATUSES = setOf(400, 503)

@Suppress("LongParameterList") // Internal seam: the public overloads fill in the platform DTLS and timing.
internal suspend fun <T> runStream(
    client: HueClient,
    host: String,
    clientKey: String?,
    configurationId: String,
    dtls: DtlsConnector,
    timing: StreamTiming,
    block: suspend EntertainmentStream.() -> T,
): T {
    val psk = clientKey?.takeIf { it.length == CLIENT_KEY_HEX_LENGTH }?.let(::decodeHex)
        ?: throw HueStreamException(Reason.NoClientKey)
    val area = client.entertainmentConfigurations.get(configurationId)
    if (area.status == EntertainmentConfigurationStatus.Active) throw HueStreamException(Reason.Busy)
    val stream = EntertainmentStream(area.channels())
    val encoder = HueStreamEncoder(configurationId, stream.channels.map { it.id }.toIntArray())
    val identity = client.applicationId()
    return coroutineScope {
        Session(this, client, configurationId, stream, encoder, timing).run(host, identity, psk, dtls, block)
    }
}

@Suppress("LongParameterList")
private class Session(
    private val scope: CoroutineScope,
    private val client: HueClient,
    private val configurationId: String,
    private val stream: EntertainmentStream,
    private val encoder: HueStreamEncoder,
    private val timing: StreamTiming,
) {
    private val streaming = AtomicBoolean(false)
    private val endReason = AtomicReference<HueStreamException?>(null)

    // Set when the stream ended without the caller: the area may belong to another app by now, so it is not
    // stopped. After a plain network failure the bridge's own idle timeout frees it instead.
    private val endedByBridge = AtomicBoolean(false)

    // Any failure still stops the configuration and the first one is rethrown; each end has its own throw.
    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    suspend fun <T> run(
        host: String,
        identity: String,
        psk: ByteArray,
        dtls: DtlsConnector,
        block: suspend EntertainmentStream.() -> T,
    ): T {
        val bridgeEnded = CompletableDeferred<Unit>()
        // Subscribed before `start`, so an early `inactive` is not missed; events before the handshake are ignored.
        val watcher = scope.launch { watchForInactive(bridgeEnded) }
        try {
            // Not cancellable, so a start that returned has landed and is stopped, and one that threw never started.
            withContext(NonCancellable) { start() }
        } catch (e: Exception) {
            watcher.cancel()
            throw e
        }
        var channel: DtlsChannel? = null
        val jobs = mutableListOf<Job>(watcher)
        var failure: Throwable? = null
        try {
            currentCoroutineContext().ensureActive()
            channel = handshake(host, identity, psk, dtls)
            val status = client.entertainmentConfigurations.get(configurationId).status
            if (status != EntertainmentConfigurationStatus.Active) {
                endedByBridge.store(true)
                throw HueStreamException(Reason.Ended)
            }
            streaming.store(true)
            val work = scope.async { stream.block() }
            jobs += scope.launch(Dispatchers.IO) {
                val cause = try {
                    pump(channel)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e
                }
                endedByBridge.store(true)
                end(HueStreamException(Reason.Ended, cause), work)
            }
            jobs += scope.launch {
                bridgeEnded.await()
                end(HueStreamException(Reason.Ended), work)
            }
            return try {
                work.await()
            } catch (e: CancellationException) {
                throw endReason.load() ?: e
            }
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            withContext(NonCancellable) { cleanUp(jobs, channel, failure) }
        }
    }

    /** Stops the pump and watchers, closes the session and stops the area unless the bridge ended it. */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun cleanUp(jobs: List<Job>, channel: DtlsChannel?, failure: Throwable?) {
        jobs.forEach { it.cancelAndJoin() }
        channel?.closeQuietly()
        if (endedByBridge.load()) return
        try {
            client.entertainmentConfigurations.update(configurationId, action(EntertainmentConfigurationAction.Stop))
        } catch (e: Exception) {
            // A failed stop surfaces only when nothing failed before it.
            failure?.addSuppressed(e) ?: throw e
        }
    }

    private suspend fun start() {
        try {
            client.entertainmentConfigurations.update(configurationId, action(EntertainmentConfigurationAction.Start))
        } catch (e: HueApiException) {
            throw if (e.status in BUSY_STATUSES) HueStreamException(Reason.Busy, e) else e
        }
    }

    // Every handshake failure is retried, then reported as its cause.
    @Suppress("TooGenericExceptionCaught", "ThrowsCount")
    private suspend fun handshake(host: String, identity: String, psk: ByteArray, dtls: DtlsConnector): DtlsChannel {
        var last: Exception? = null
        repeat(timing.handshakeAttempts) {
            delay(timing.handshakeDelay)
            try {
                // Not cancellable while it blocks, so a channel it returns is never dropped unclosed.
                val channel = withContext(Dispatchers.IO + NonCancellable) {
                    dtls.connect(host, DTLS_PORT, identity, psk, timing.handshakeTimeout)
                }
                try {
                    currentCoroutineContext().ensureActive()
                } catch (e: CancellationException) {
                    channel.closeQuietly()
                    throw e
                }
                return channel
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw HueStreamException(Reason.HandshakeFailed, last)
    }

    /** Sends the latest frame every [StreamTiming.frameInterval] until the bridge closes the session or a cancel. */
    private suspend fun pump(channel: DtlsChannel) {
        val clock = TimeSource.Monotonic
        var next = clock.markNow()
        var sequence = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            channel.send(encoder.encode(sequence++, stream::component))
            next += timing.frameInterval
            // Waiting inside receive paces the loop and notices a close_notify within one frame.
            val wait = (-next.elapsedNow()).inWholeMilliseconds.toInt()
            if (channel.awaitPeerClose(wait)) return
            if (wait < 0) next = clock.markNow()
        }
    }

    private suspend fun watchForInactive(ended: CompletableDeferred<Unit>) {
        try {
            client.events().collect { event ->
                if (!streaming.load()) return@collect
                val inactive = when (event) {
                    is HueEvent.Batch -> event.type == EventType.Update && event.resources.any {
                        it is EntertainmentConfigurationGet && it.id == configurationId &&
                            it.status == EntertainmentConfigurationStatus.Inactive
                    }

                    HueEvent.ResyncNeeded -> client.entertainmentConfigurations.get(configurationId).status !=
                        EntertainmentConfigurationStatus.Active
                }
                if (inactive) {
                    // Before anything can resume, so cleanup never stops an area the bridge already ended.
                    endedByBridge.store(true)
                    ended.complete(Unit)
                }
            }
        } catch (_: HueException) {
            // The event stream failed for good; the DTLS session still reports the bridge closing it.
        }
    }

    private fun end(reason: HueStreamException, work: Job) {
        if (endReason.compareAndSet(null, reason)) {
            work.cancel(CancellationException("entertainment stream ended", reason))
        }
    }
}

private fun action(action: EntertainmentConfigurationAction) = EntertainmentConfigurationPut(action = action)

private fun EntertainmentConfigurationGet.channels(): List<EntertainmentChannel> = channels.orEmpty().map {
    val position = it.position
    EntertainmentChannel(
        id = checkNotNull(it.channelId) { "entertainment channel without channel_id" },
        x = position?.x ?: 0.0,
        y = position?.y ?: 0.0,
        z = position?.z ?: 0.0,
    )
}

@Suppress("MagicNumber") // Hex digit arithmetic.
private fun decodeHex(hex: String): ByteArray? {
    val bytes = ByteArray(hex.length / 2)
    for (i in bytes.indices) {
        val high = hex[2 * i].digitToIntOrNull(16) ?: return null
        val low = hex[2 * i + 1].digitToIntOrNull(16) ?: return null
        bytes[i] = (high shl 4 or low).toByte()
    }
    return bytes
}

@Suppress("TooGenericExceptionCaught", "SwallowedException") // A session that is already gone cannot be closed better.
private suspend fun DtlsChannel.closeQuietly() {
    // close_notify is a blocking UDP send: never on the caller's dispatcher (Android's main thread refuses it), and
    // not cancellable, because cleanup runs after cancellation.
    withContext(Dispatchers.IO + NonCancellable) {
        try {
            close()
        } catch (_: Exception) {
        }
    }
}
