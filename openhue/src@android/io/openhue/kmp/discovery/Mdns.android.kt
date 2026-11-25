@file:MustUseReturnValues

package io.openhue.kmp.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.time.Duration

@Volatile
private var appContext: Context? = null

/** Gives bridge discovery the context it needs for `NsdManager`. Call it once, before [discoverBridges]. */
public fun initHueAndroid(context: Context) {
    appContext = context.applicationContext
}

internal actual fun mdnsBridges(timeout: Duration): Flow<DiscoveredBridge> = channelFlow {
    val context = checkNotNull(appContext) { "Call initHueAndroid(context) before discoverBridges()" }
    val nsd = checkNotNull(context.getSystemService(NsdManager::class.java)) { "NsdManager unavailable" }
    val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            found.trySend(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            found.close(IllegalStateException("NsdManager discovery failed to start: error $errorCode"))
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    nsd.discoverServices(HUE_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    try {
        withTimeoutOrNull(timeout) {
            // One resolve at a time: before API 34, NsdManager rejects a second concurrent resolveService.
            for (service in found) {
                nsd.resolve(service)?.toBridge()?.let { send(it) }
            }
        }
    } finally {
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (_: IllegalArgumentException) {
            // Discovery never started.
        }
    }
}

private suspend fun NsdManager.resolve(service: NsdServiceInfo): NsdServiceInfo? =
    suspendCancellableCoroutine { continuation ->
        val done = AtomicBoolean(false)
        val finish = { result: NsdServiceInfo? -> if (done.compareAndSet(false, true)) continuation.resume(result) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = finish(null)

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    unregisterQuietly(this)
                    finish(serviceInfo)
                }

                override fun onServiceLost() = Unit

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            registerServiceInfoCallback(service, Runnable::run, callback)
            continuation.invokeOnCancellation { unregisterQuietly(callback) }
        } else {
            @Suppress("DEPRECATION")
            resolveService(
                service,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = finish(null)

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) = finish(serviceInfo)
                },
            )
        }
    }

private fun NsdManager.unregisterQuietly(callback: NsdManager.ServiceInfoCallback) {
    try {
        unregisterServiceInfoCallback(callback)
    } catch (_: IllegalArgumentException) {
        // Already unregistered.
    }
}

private fun NsdServiceInfo.toBridge(): DiscoveredBridge? {
    val id = attributes["bridgeid"]?.decodeToString() ?: return null
    val address = addresses().firstOrNull { it is Inet4Address }?.hostAddress ?: return null
    return DiscoveredBridge(id, address, port, DiscoveredBridge.Source.MDNS)
}

private fun NsdServiceInfo.addresses(): List<InetAddress> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        hostAddresses
    } else {
        @Suppress("DEPRECATION")
        listOfNotNull(host)
    }
