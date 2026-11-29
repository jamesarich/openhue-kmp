@file:MustUseReturnValues

package io.openhue.kmp.discovery

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import io.openhue.kmp.HueTransportException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Finds bridges over mDNS and, with [useCloud], `https://discovery.meethue.com`, completing after [timeout].
 *
 * mDNS results are emitted as they arrive; cloud results follow once mDNS is done, minus any bridge mDNS already
 * found (ids compared ignoring case). A failed cloud lookup is dropped. A failed mDNS search is dropped too when
 * anything else was found; otherwise the flow ends with [HueTransportException]. On Android, call `initHueAndroid`
 * first.
 */
public fun discoverBridges(timeout: Duration = 5.seconds, useCloud: Boolean = true): Flow<DiscoveredBridge> =
    discoverBridges(
        mdns = mdnsBridges(timeout),
        cloud = if (useCloud) {
            { withTimeoutOrNull(timeout) { HttpClient().use { cloudDiscovery(it) } }.orEmpty() }
        } else {
            null
        },
    )

internal fun discoverBridges(
    mdns: Flow<DiscoveredBridge>,
    cloud: (suspend () -> List<DiscoveredBridge>)?,
): Flow<DiscoveredBridge> = flow {
    coroutineScope {
        val cloudResults = cloud?.let { lookup ->
            async {
                try {
                    lookup()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }
        val seen = HashSet<String>()
        var mdnsFailure: Throwable? = null
        // `catch` sees only upstream failures, so an exception thrown by the collector still passes through.
        mdns.catch { if (it is CancellationException) throw it else mdnsFailure = it }
            .collect { if (seen.add(it.id.lowercase())) emit(it) }
        cloudResults?.await()?.forEach { if (seen.add(it.id.lowercase())) emit(it) }
        mdnsFailure?.let { if (seen.isEmpty()) throw HueTransportException(it) }
    }
}
