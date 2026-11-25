package io.openhue.kmp.entertainment

import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.DTLSRequest
import org.bouncycastle.tls.DTLSServerProtocol
import org.bouncycastle.tls.DTLSTransport
import org.bouncycastle.tls.DTLSVerifier
import org.bouncycastle.tls.DatagramSender
import org.bouncycastle.tls.PSKTlsServer
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.TlsPSKIdentityManager
import org.bouncycastle.tls.UDPTransport
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Our DTLS client against Bouncy Castle's DTLS server, an independent implementation, configured as the bridge is:
 * DTLS 1.2 only, `TLS_PSK_WITH_AES_128_GCM_SHA256` only, and a HelloVerifyRequest cookie before the handshake.
 */
class KotlinDtlsInteropTest {
    private val identity = "5f0c9a4e-2d7b-4c1a-9e3f-6b8a7d2c1e00"
    private val psk = ByteArray(16) { (it * 0x11).toByte() }
    private val socket = DatagramSocket(0, InetAddress.getLoopbackAddress())
    private val crypto = BcTlsCrypto(SecureRandom())

    @AfterTest
    fun closeSocket() {
        socket.close()
    }

    /** Accepts one session on [socket] in a background thread and hands it to [onSession]. */
    private fun <T> server(onSession: (DTLSTransport) -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        thread(isDaemon = true) {
            try {
                val server = object : PSKTlsServer(crypto, Identities()) {
                    override fun getSupportedVersions(): Array<ProtocolVersion> = ProtocolVersion.DTLSv12.only()

                    override fun getSupportedCipherSuites(): IntArray =
                        intArrayOf(CipherSuite.TLS_PSK_WITH_AES_128_GCM_SHA256)
                }
                val request = verifyCookie()
                result.complete(onSession(DTLSServerProtocol().accept(server, UDPTransport(socket, 1500), request)))
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                result.completeExceptionally(e)
            }
        }
        return result
    }

    private inner class Identities : TlsPSKIdentityManager {
        override fun getHint(): ByteArray? = null

        override fun getPSK(identity: ByteArray): ByteArray? =
            psk.takeIf { identity.decodeToString() == this@KotlinDtlsInteropTest.identity }
    }

    // Answers ClientHellos with a HelloVerifyRequest until one carries a valid cookie, then connects to its sender.
    private fun verifyCookie(): DTLSRequest {
        val verifier = DTLSVerifier(crypto)
        val buffer = ByteArray(1500)
        while (true) {
            val packet = DatagramPacket(buffer, buffer.size)
            socket.receive(packet)
            val sender = object : DatagramSender {
                override fun getSendLimit() = 1500

                override fun send(buf: ByteArray, off: Int, len: Int) {
                    socket.send(DatagramPacket(buf, off, len, packet.socketAddress))
                }
            }
            val clientId = packet.socketAddress.toString().encodeToByteArray()
            val request = verifier.verifyRequest(clientId, buffer, 0, packet.length, sender)
            if (request != null) {
                socket.connect(packet.socketAddress)
                return request
            }
        }
    }

    private fun connect(key: ByteArray = psk, id: String = identity) =
        KotlinDtls.connect(socket.localAddress.hostAddress, socket.localPort, id, key, 5.seconds)

    private fun DTLSTransport.receiveOne(): ByteArray {
        val buffer = ByteArray(1500)
        val n = receive(buffer, 0, buffer.size, 5000)
        return buffer.copyOf(n.coerceAtLeast(0))
    }

    // Catches any mistake in the record layer, key schedule, transcript or cookie handling: Bouncy Castle only
    // delivers application data once both Finished messages verify.
    @Test
    fun frameReachesServerIntact() {
        val received = server { it.receiveOne() }
        val frame = "HueStream".encodeToByteArray() + ByteArray(43) { it.toByte() }

        connect().use { it.send(frame) }

        assertContentEquals(frame, received.get(10, TimeUnit.SECONDS))
    }

    // Catches a client that never notices the server's close_notify, so a stream the bridge ended keeps running.
    @Test
    fun serverCloseIsSeen() {
        val closed = server { session ->
            val _ = session.receiveOne()
            session.close()
        }
        val channel = connect()
        channel.send(byteArrayOf(1))
        closed.get(10, TimeUnit.SECONDS)

        assertTrue(channel.awaitPeerClose(5000))
        channel.close()
    }

    // Catches a client that sends no close_notify, which leaves the bridge waiting out its timeout.
    @Test
    fun clientCloseReachesServer() {
        // Bouncy Castle closes its socket when a close_notify arrives; without one it would still be open.
        val closedByPeer = server { session ->
            val _ = session.receiveOne()
            try {
                val _ = session.receive(ByteArray(1500), 0, 1500, 5000)
            } catch (_: java.net.SocketException) {
            }
            socket.isClosed
        }
        val channel = connect()
        channel.send(byteArrayOf(1))
        channel.close()

        assertTrue(closedByPeer.get(10, TimeUnit.SECONDS))
    }

    // Catches a handshake that completes, or hangs past its timeout, with a client key the bridge does not hold.
    @Test
    fun wrongKeyFails() {
        val _ = server { it }
        val wrong = psk.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }

        assertFailsWith<DtlsException> { connect(key = wrong) }
    }

    private fun <T> DtlsChannel.use(block: (DtlsChannel) -> T): T = try {
        block(this)
    } finally {
        close()
    }
}
