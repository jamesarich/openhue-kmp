@file:MustUseReturnValues

package io.openhue.kmp.discovery

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceListener
import kotlin.time.Duration

private const val JMDNS_TYPE = "$HUE_SERVICE_TYPE.local."

internal actual fun mdnsBridges(timeout: Duration): Flow<DiscoveredBridge> = callbackFlow {
    // One responder per IPv4 interface address: JmDNS.create() binds to a single guessed address, which on a host
    // with docker or VPN interfaces is often not the LAN.
    // An interface JmDNS cannot bind is skipped, so one bad address neither fails discovery nor leaks the others.
    val responders = multicastAddresses().mapNotNull { runCatching { JmDNS.create(it, null) }.getOrNull() }
    val listener = object : ServiceListener {
        override fun serviceAdded(event: ServiceEvent) {
            event.dns.requestServiceInfo(event.type, event.name, false)
        }

        override fun serviceRemoved(event: ServiceEvent) = Unit

        override fun serviceResolved(event: ServiceEvent) {
            val info = event.info
            val id = info.getPropertyString("bridgeid") ?: return
            for (address in info.inet4Addresses) {
                trySendBlocking(DiscoveredBridge(id, address.hostAddress, info.port, DiscoveredBridge.Source.MDNS))
            }
        }
    }
    responders.forEach { it.addServiceListener(JMDNS_TYPE, listener) }
    launch {
        delay(timeout)
        close()
    }
    awaitClose { responders.forEach { it.close() } }
}.flowOn(Dispatchers.IO)

private fun multicastAddresses(): List<InetAddress> =
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
        .flatMap { it.inetAddresses.asSequence() }
        .filterIsInstance<Inet4Address>()
        .toList()
