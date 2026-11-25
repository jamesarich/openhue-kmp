package io.openhue.kmp.tls

import io.openhue.kmp.TestData
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OkHttpTlsTest {
    private val anchors = listOf(TestData.text("certs/test-root.pem"))

    private val server = MockWebServer().apply {
        val leafPem = "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(TestData.bytes("certs/leaf-good.der")) +
            "\n-----END CERTIFICATE-----\n"
        val held = HeldCertificate.decode(leafPem + TestData.text("certs/leaf-good.key"))
        useHttps(HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory())
        enqueue(MockResponse(body = "ok"))
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @AfterTest
    fun stop() = server.close()

    private fun get(bridgeId: String): String {
        val trustManager = bridgeTrustManager(anchors)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
        val client = OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustManager)
            .hostnameVerifier(bridgeHostnameVerifier(anchors) { bridgeId })
            .build()
        // A literal IP, as with a real bridge: server.url() reverse-resolves to localhost, and OkHttp then tries ::1 first.
        return client.newCall(Request("https://127.0.0.1:${server.port}/".toHttpUrl())).execute()
            .use { it.body.string() }
    }

    // Catches the OkHttp wiring rejecting a real bridge: connecting by IP to a CN-only leaf whose id differs only in case.
    @Test
    fun matchingBridgeIdConnects() {
        assertEquals("ok", get("0017880000abcdef"))
    }

    // Catches a hostname verifier that accepts any peer: the CA-signed leaf belongs to another bridge.
    @Test
    fun otherBridgeIdFailsHostnameCheck() {
        assertFailsWith<SSLPeerUnverifiedException> { get("0017880000000000") }
    }
}
