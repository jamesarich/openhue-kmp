@file:MustUseReturnValues

package io.openhue.kmp.discovery

import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.openhue.kmp.HueApiException
import io.openhue.kmp.HueJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** Lists the bridges Signify's cloud has seen behind this network's public IP. */
internal suspend fun cloudDiscovery(client: HttpClient): List<DiscoveredBridge> {
    val response = client.get("https://discovery.meethue.com/") { expectSuccess = false }
    if (!response.status.isSuccess()) throw HueApiException(response.status.value, emptyList())
    return HueJson.decodeFromString(ListSerializer(CloudBridge.serializer()), response.bodyAsText())
        .map { DiscoveredBridge(it.id, it.host, it.port, DiscoveredBridge.Source.CLOUD) }
}

@Serializable
private class CloudBridge(
    val id: String,
    @SerialName("internalipaddress") val host: String,
    val port: Int = 443,
)
