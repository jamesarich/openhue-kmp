package io.openhue.kmp.syncbox

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// Real TLS against a self-signed certificate that names no host, as a Sync Box serves one.
class SyncBoxTlsTest {
    private val held = HeldCertificate.Builder().commonName("Hue Sync Box").build()
    private val fingerprint = sha256Hex(held.certificate.encoded)

    private val server = MockWebServer().apply {
        useHttps(HandshakeCertificates.Builder().heldCertificate(held).build().sslSocketFactory())
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @AfterTest
    fun stop() = server.close()

    private fun enqueueState() = server.enqueue(MockResponse(body = """{"execution":{"syncActive":true}}"""))

    private val address get() = SyncBoxAddress("127.0.0.1", server.port)

    // Catches the self-signed certificate being refused, or a supplied fingerprint not being used to accept it.
    @Test
    fun matchingFingerprintConnects() = runTest {
        enqueueState()
        SyncBoxClient(address, "tok", fingerprint).use { assertEquals(true, it.state().execution?.syncActive) }
    }

    // Catches a different certificate being trusted: the fingerprint is the box's only identity.
    @Test
    fun otherFingerprintIsATrustFailure() = runTest {
        enqueueState()
        val e = assertFailsWith<SyncBoxTrustException> {
            SyncBoxClient(address, "tok", "00".repeat(32)).use { val _ = it.state() }
        }
        assertEquals(fingerprint, e.presented)
        assertEquals("00".repeat(32), e.pinned)
    }

    // Catches trust on first use not learning the fingerprint that registration hands back.
    @Test
    fun unpinnedClientLearnsTheFingerprint() = runTest {
        enqueueState()
        SyncBoxClient(address, "tok").use {
            val _ = it.state()
            assertEquals(fingerprint, it.pinnedFingerprint)
        }
    }

    // Catches registration not returning the fingerprint it pinned, which later clients need.
    @Test
    fun registrationReturnsTheFingerprint() = runTest {
        server.enqueue(MockResponse(body = SyncBoxFixtures.REGISTRATION))
        val registration = registerSyncBox(address, "app", "test")
        assertEquals(fingerprint, registration.certificateFingerprint)
    }
}
