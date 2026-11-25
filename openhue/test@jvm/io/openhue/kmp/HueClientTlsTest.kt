package io.openhue.kmp

import io.openhue.kmp.events.events
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class HueClientTlsTest {
    private val servers = mutableListOf<AutoCloseable>()

    @AfterTest
    fun stop() = servers.forEach { it.close() }

    private val root = HeldCertificate.Builder().commonName("test root").certificateAuthority(0).ecdsa256().build()
    private val otherRoot =
        HeldCertificate.Builder().commonName("other root").certificateAuthority(0).ecdsa256().build()

    // Only leaf-good's private key is committed, so these chains are minted here, CN-only like a bridge leaf.
    private fun leaf(cn: String, issuer: HeldCertificate = root) =
        HeldCertificate.Builder().commonName(cn).signedBy(issuer).ecdsa256().build()

    // `Connection: close` keeps OkHttp from pooling the connection, so every request runs a new handshake.
    // Reusing a fixed port right after closing the previous server can briefly fail to bind, so that case retries.
    private fun serve(leaf: HeldCertificate, body: String, port: Int = 0): MockWebServer {
        repeat(BIND_ATTEMPTS) { attempt ->
            val server = MockWebServer().apply {
                useHttps(HandshakeCertificates.Builder().heldCertificate(leaf).build().sslSocketFactory())
                enqueue(
                    MockResponse(
                        headers = Headers.headersOf("Content-Type", "application/json", "Connection", "close"),
                        body = body
                    )
                )
            }
            try {
                server.start(InetAddress.getByName("127.0.0.1"), port)
                servers += server
                return server
            } catch (e: java.net.BindException) {
                server.close()
                if (port == 0 || attempt == BIND_ATTEMPTS - 1) throw e
                Thread.sleep(BIND_RETRY_MILLIS)
            }
        }
        error("unreachable")
    }

    /** Accepts TLS connections on [port], reads the ClientHello and hangs up before answering it. */
    private fun dropHandshakes(port: Int) {
        val socket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
        servers += socket
        val _ = thread(isDaemon = true) {
            while (true) {
                val connection = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                connection.use { val _ = it.getInputStream().read(ByteArray(512)) }
            }
        }
    }

    private fun client(port: Int, bridgeId: String? = "0017880000abcdef") =
        HueClient(
            BridgeAddress("127.0.0.1", port, bridgeId),
            AppCredentials("test-app-key", null),
            HueClientConfig(),
            listOf(root.certificatePem()),
        )

    private val emptyBridges = """{"errors":[],"data":[]}"""

    // Catches a client with no bridge id that trusts any CA-signed leaf on every connection instead of pinning the
    // first bridge it reaches, and a wrong CN reported without the pinned and presented ids.
    @Test
    fun pinsFirstSeenIdThenRejectsDifferentCn() = runTest {
        val first = serve(leaf("0017880000ABCDEF"), emptyBridges)
        val port = first.port
        val client = client(port, bridgeId = null)

        assertEquals(emptyList(), client.bridges.list())

        first.close()
        val _ = serve(leaf("0017880000000000"), emptyBridges, port)
        val error = assertFailsWith<BridgeTrustException> { client.bridges.list() }
        assertEquals("0017880000ABCDEF", error.expectedBridgeId)
        assertEquals("0017880000000000", error.presentedBridgeId)
        client.close()
    }

    // Catches a chain the trust manager refuses surfacing as a plain transport failure: nothing records why.
    @Test
    fun untrustedChainOnRequestIsTrustException() = runTest {
        val server = serve(leaf("0017880000ABCDEF", otherRoot), emptyBridges)

        val error = client(server.port).use { client ->
            assertFailsWith<BridgeTrustException> { client.bridges.list() }
        }

        assertEquals("0017880000abcdef", error.expectedBridgeId)
        assertEquals("0017880000ABCDEF", error.presentedBridgeId)
    }

    // Catches a handshake that dies without a rejection reported as a trust failure, including one labelled by a
    // rejection left over from an earlier connection.
    @Test
    fun droppedHandshakeIsTransportException() = runTest {
        val first = serve(leaf("0017880000000000"), emptyBridges)
        val port = first.port
        val client = client(port)
        val _ = assertFailsWith<BridgeTrustException> { client.bridges.list() }
        first.close()

        dropHandshakes(port)

        val _ = assertFailsWith<HueTransportException> { client.bridges.list() }
        client.close()
    }

    // Catches `resolveBridgeId` demanding a bridge id it does not have yet, or reading the wrong path or field of
    // the unauthenticated v1 config (`{"bridgeid": ...}`).
    @Test
    fun resolveBridgeIdReadsConfigOverChainOnlyTrust() = runTest {
        val leafPem = "-----BEGIN CERTIFICATE-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(TestData.bytes("certs/leaf-good.der")) +
            "\n-----END CERTIFICATE-----\n"
        val server = serve(
            HeldCertificate.decode(leafPem + TestData.text("certs/leaf-good.key")),
            """{"name":"Hue Bridge","apiversion":"1.78.0","bridgeid":"0017880000ABCDEF","modelid":"BSB002"}""",
        )
        val anchors = listOf(TestData.text("certs/test-root.pem"))

        assertEquals("0017880000ABCDEF", resolveBridgeId("127.0.0.1", server.port, HueClientConfig(), anchors))
        assertEquals("/api/0/config", server.takeRequest().url.encodedPath)
    }

    // Catches a TLS trust rejection retried as a dropped connection (the reconnect loop would back off forever against
    // a bridge that fails the pin), or ending the stream as anything but BridgeTrustException with both ids.
    @Test
    fun wrongCnEndsEventsWithTrustException() = runTest {
        val server = serve(leaf("0017880000000000"), emptyBridges)

        val error = firstEventFailure(server.port)

        assertEquals("0017880000abcdef", error.expectedBridgeId)
        assertEquals("0017880000000000", error.presentedBridgeId)
    }

    // Catches an untrusted chain on the stream retried or ended without the ids the trust manager saw.
    @Test
    fun untrustedChainEndsEventsWithTrustException() = runTest {
        val server = serve(leaf("0017880000ABCDEF", otherRoot), emptyBridges)

        val error = firstEventFailure(server.port)

        assertEquals("0017880000abcdef", error.expectedBridgeId)
        assertEquals("0017880000ABCDEF", error.presentedBridgeId)
    }

    // Real time: a reconnect loop's backoff must not be skipped by the virtual clock.
    private suspend fun firstEventFailure(port: Int): BridgeTrustException = client(port).use { client ->
        withContext(Dispatchers.Default) {
            withTimeout(15.seconds) { assertFailsWith<BridgeTrustException> { client.events().first() } }
        }
    }
}

private const val BIND_ATTEMPTS = 20
private const val BIND_RETRY_MILLIS = 100L
