@file:MustUseReturnValues

package io.openhue.kmp.discovery

import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

/** The DNS-SD service type Hue bridges advertise; the TXT record `bridgeid` carries the bridge id. */
internal const val HUE_SERVICE_TYPE: String = "_hue._tcp"

/**
 * Browses mDNS for [HUE_SERVICE_TYPE] for [timeout], emitting each bridge it resolves. A bridge can be emitted more
 * than once; [discoverBridges] de-duplicates.
 */
internal expect fun mdnsBridges(timeout: Duration): Flow<DiscoveredBridge>
