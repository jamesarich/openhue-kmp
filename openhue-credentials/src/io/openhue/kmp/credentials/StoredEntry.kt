package io.openhue.kmp.credentials

import io.openhue.kmp.AppCredentials
import io.openhue.kmp.StoredBridge
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One stored bridge as the platform stores serialize it. */
@Serializable
internal class StoredEntry(
    val bridgeId: String,
    val host: String,
    val port: Int,
    val appKey: String,
    val clientKey: String? = null,
) {
    fun toStoredBridge(): StoredBridge = StoredBridge(bridgeId, host, port, AppCredentials(appKey, clientKey))

    companion object {
        fun of(bridge: StoredBridge): StoredEntry = StoredEntry(
            bridge.bridgeId,
            bridge.host,
            bridge.port,
            bridge.credentials.appKey,
            bridge.credentials.clientKey,
        )
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal val StoreJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    // Decoding errors must not quote the JSON, which holds the keys.
    exceptionsWithDebugInfo = false
}
