package io.openhue.kmp.syncbox

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

internal actual fun platformSyncBoxClient(pin: CertificatePin, configure: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) {
        engine {
            config {
                val trustManager = pinningTrustManager(pin)
                val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
                sslSocketFactory(ssl.socketFactory, trustManager)
                // A box is reached by IP and its certificate names no host: the fingerprint is the identity.
                hostnameVerifier(HostnameVerifier { _, _ -> true })
            }
        }
        configure()
    }

private fun pinningTrustManager(pin: CertificatePin): X509TrustManager = object : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("client certificates are not trusted")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull()?.encoded
        if (!pin.accept(leaf?.let(::sha256Hex))) throw CertificateException("certificate does not match the pin")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

internal actual fun sha256Hex(der: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(der).joinToString("") {
        (it.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
    }

private const val BYTE_MASK = 0xff
private const val HEX_RADIX = 16
