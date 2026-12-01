package io.openhue.kmp.syncbox

import io.ktor.http.HttpMethod
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Registers this app with the Sync Box at [address] and returns the access token.
 *
 * The user must confirm on the box: this polls `POST /api/v1/registrations` every [pollInterval] for up to
 * [timeout], while the box answers 400 until its button is held. After [timeout] the last 400 is thrown as a
 * [SyncBoxApiException]. The box's self-signed certificate is pinned on first contact (the returned
 * [SyncBoxRegistration.certificateFingerprint]), so register on a network you trust.
 */
public suspend fun registerSyncBox(
    address: SyncBoxAddress,
    appName: String,
    instanceName: String,
    timeout: Duration = 60.seconds,
    pollInterval: Duration = 1.seconds,
    configure: SyncBoxClientConfig.() -> Unit = {},
): SyncBoxRegistration {
    require(pollInterval.isPositive()) { "pollInterval must be positive" }
    val pin = CertificatePin(null)
    val http = SyncBoxHttp(address, SyncBoxClientConfig().apply(configure), pin)
    try {
        val request = RegistrationRequest(appName, instanceName)
        val body = SyncBoxJson.encodeToString(RegistrationRequest.serializer(), request)
        var waited = Duration.ZERO
        while (true) {
            try {
                val text = http.send(HttpMethod.Post, "/registrations", null, body)
                val reply = decode(RegistrationResponse.serializer(), text)
                val id = reply.registrationId
                val token = reply.accessToken
                if (id == null || token == null) {
                    throw SyncBoxProtocolException(IllegalStateException("registration reply without id or token"))
                }
                return SyncBoxRegistration(id, token, pin.fingerprint)
            } catch (e: SyncBoxApiException) {
                if (e.status != HTTP_BAD_REQUEST || waited + pollInterval > timeout) throw e
            }
            delay(pollInterval)
            waited += pollInterval
        }
    } finally {
        http.close()
    }
}

private const val HTTP_BAD_REQUEST = 400

/**
 * A client for one Hue HDMI Sync Box, over its local HTTPS API (`/api/v1`). Experimental: registration, [state], and
 * execution updates (`PUT /api/v1/execution`) are verified against an HSB2 on firmware 3.6.0 (API level 15);
 * [selectHueArea] and whether [withSyncPaused] releases an area are unverified against real hardware.
 *
 * [accessToken] is from [registerSyncBox]. Pass its [SyncBoxRegistration.certificateFingerprint] as
 * [certificateFingerprint] to refuse any other certificate; with `null`, the first certificate seen is pinned and
 * readable from [pinnedFingerprint]. Every failure is a [SyncBoxException].
 */
public class SyncBoxClient(
    address: SyncBoxAddress,
    private val accessToken: String,
    certificateFingerprint: String? = null,
    configure: SyncBoxClientConfig.() -> Unit = {},
) : AutoCloseable {
    private val pin = CertificatePin(certificateFingerprint)
    private val http = SyncBoxHttp(address, SyncBoxClientConfig().apply(configure), pin)

    /** The SHA-256 of the pinned certificate as lowercase hex, `null` before the first connection. */
    public val pinnedFingerprint: String? get() = pin.fingerprint

    /** `GET /api/v1`: the device, hue, execution and HDMI state. */
    public suspend fun state(): SyncBoxState = decode(SyncBoxState.serializer(), http.get("", accessToken))

    /** `PUT /api/v1/execution` with only the fields set in [update]. */
    public suspend fun updateExecution(update: SyncBoxExecutionUpdate) {
        val _ = http.send(HttpMethod.Put, "/execution", accessToken, update)
    }

    /** Starts or stops syncing to the entertainment area. */
    public suspend fun setSyncActive(active: Boolean): Unit =
        updateExecution(SyncBoxExecutionUpdate(syncActive = active))

    /** Switches the mode ([SyncMode.Video], [SyncMode.Music], [SyncMode.Game], [SyncMode.Passthrough] ...). */
    public suspend fun setMode(mode: SyncMode): Unit = updateExecution(SyncBoxExecutionUpdate(mode = mode))

    /** Selects the HDMI input to sync from. */
    public suspend fun setHdmiSource(source: HdmiSource): Unit =
        updateExecution(SyncBoxExecutionUpdate(hdmiSource = source))

    /**
     * `PUT /api/v1/hue`: picks the entertainment area, by its configuration id on the bridge, that the box syncs to.
     */
    public suspend fun selectHueArea(groupId: String) {
        val _ = http.send(HttpMethod.Put, "/hue", accessToken, HueAreaUpdate(groupId))
    }

    /**
     * The state every [interval], emitting only when it changes. The box has no push channel that this library
     * knows of, so this polls. A failed poll ends the flow with its [SyncBoxException]; collect it in a retry to
     * ride out an unreachable box.
     */
    public fun states(interval: Duration = 2.seconds): Flow<SyncBoxState> {
        require(interval.isPositive()) { "interval must be positive" }
        return flow {
            while (true) {
                emit(state())
                delay(interval)
            }
        }.distinctUntilChanged()
    }

    /**
     * Runs [block] with the box's sync switched off, and switches it back on afterwards if it was on. Use it to stream
     * to the same entertainment area yourself: an area has one streamer, so a box that is syncing to it would make
     * your stream fail as busy. Restoring also happens on failure and cancellation. Switching sync off is inferred
     * to release the area, which has not been verified on a real box.
     */
    @Suppress("TooGenericExceptionCaught") // Any failure of the block is rethrown after sync is restored.
    public suspend fun <T> withSyncPaused(block: suspend () -> T): T {
        val wasActive = state().execution?.syncActive == true
        if (wasActive) setSyncActive(false)
        var failure: Throwable? = null
        try {
            return block()
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            if (wasActive) withContext(NonCancellable) { restoreSync(failure) }
        }
    }

    // A failed restore surfaces only when the block did not fail first.
    private suspend fun restoreSync(failure: Throwable?) {
        try {
            setSyncActive(true)
        } catch (e: SyncBoxException) {
            failure?.addSuppressed(e) ?: throw e
        }
    }

    override fun close() {
        http.close()
    }
}
