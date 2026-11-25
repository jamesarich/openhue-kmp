@file:MustUseReturnValues

package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.openhue.kmp.tls.bridgeTrustManager
import io.openhue.kmp.tls.leafHostnameVerifier
import javax.net.ssl.SSLContext

internal actual fun platformHttpClient(
    pinnedId: PinnedBridgeId,
    anchorsPem: List<String>,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(OkHttp) {
    engine {
        config {
            val trustManager = bridgeTrustManager(anchorsPem, pinnedId::reject)
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
            sslSocketFactory(ssl.socketFactory, trustManager)
            hostnameVerifier(leafHostnameVerifier { pinnedId.verify(it, anchorsPem) })
        }
    }
    configure()
}
