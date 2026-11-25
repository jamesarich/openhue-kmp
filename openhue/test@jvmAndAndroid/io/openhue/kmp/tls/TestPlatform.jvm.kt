package io.openhue.kmp.tls

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal actual fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal actual fun platformCertificateDer(der: ByteArray): ByteArray =
    CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()).encoded

internal actual fun env(name: String): String? = System.getenv(name)

internal actual suspend fun fetchLeafDer(host: String, port: Int): ByteArray = withContext(Dispatchers.IO) {
    // Test-only: accepts any chain so the library's own check can judge the leaf afterwards.
    val acceptAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
    val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(acceptAll), null) }
    (ssl.socketFactory.createSocket(host, port) as SSLSocket).use { socket ->
        socket.soTimeout = 10_000
        socket.startHandshake()
        socket.session.peerCertificates.first().encoded
    }
}
