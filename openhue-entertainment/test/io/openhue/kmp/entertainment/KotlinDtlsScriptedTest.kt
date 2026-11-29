package io.openhue.kmp.entertainment

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The client against a scripted server that misbehaves on purpose. The server's record protection and key schedule
 * reuse [prf] and [RecordCipher], which [KotlinDtlsInteropTest] checks against Bouncy Castle on the JVM.
 */
class KotlinDtlsScriptedTest {
    private val identity = "5f0c9a4e-2d7b-4c1a-9e3f-6b8a7d2c1e00"
    private val psk = ByteArray(16) { (it * 0x11).toByte() }

    private class ScriptedServer(
        private val psk: ByteArray,
        private val dropFirst: Int = 0,
        private val wrongVerifyData: Boolean = false,
        private val tamperFinished: Boolean = false,
        private val refuseWithUserCancelled: Boolean = false,
        private val forgeAlertBeforeFinished: Boolean = false,
        private val forgeServerHelloFragment: Boolean = false,
    ) : Datagrams {
        private val outbox = ArrayDeque<ByteArray>()
        private val transcript = mutableListOf<ByteArray>()
        private val writeSequence = longArrayOf(0, 0)
        private var received = 0
        private var serverRandom = ByteArray(RANDOM_SIZE) { 7 }
        private var clientRandom = ByteArray(0)
        private var master = ByteArray(0)
        private var clientCipher: RecordCipher? = null
        private var serverCipher: RecordCipher? = null
        val clientHelloSequences = mutableListOf<Long>()
        val applicationData = mutableListOf<ByteArray>()
        var closed = false

        override fun send(packet: ByteArray) {
            if (received++ < dropFirst) return
            var offset = 0
            while (offset + 13 <= packet.size) {
                val type = packet.u8(offset)
                val epoch = packet.u16(offset + 3)
                val sequence = packet.copyOfRange(offset + 3, offset + 11)
                val end = offset + 13 + packet.u16(offset + 11)
                val raw = packet.copyOfRange(offset + 13, end)
                val fragment = if (epoch == 0) raw else checkNotNull(clientCipher?.open(sequence, type, raw))
                handle(type, sequence, fragment)
                offset = end
            }
        }

        private fun handle(type: Int, sequence: ByteArray, fragment: ByteArray) {
            when {
                type == HANDSHAKE && fragment.u8(0) == CLIENT_HELLO -> {
                    clientHelloSequences += sequence.copyOfRange(2, 8)
                        .fold(0L) { acc, b -> acc shl 8 or (b.toLong() and 0xFF) }
                    if (refuseWithUserCancelled) return outbox.addLast(record(0, ALERT, byteArrayOf(1, 90)))
                    clientRandom = fragment.copyOfRange(12 + 2, 12 + 2 + RANDOM_SIZE)
                    transcript.clear()
                    transcript += fragment
                    val hello = message(
                        SERVER_HELLO, 0,
                        byteArrayOf(DTLS12_MAJOR, DTLS12_MINOR) + serverRandom + byteArrayOf(0) +
                            u16(TLS_PSK_WITH_AES_128_GCM_SHA256) + byteArrayOf(0)
                    )
                    val done = message(SERVER_HELLO_DONE, 1, ByteArray(0))
                    transcript += hello
                    transcript += done
                    if (forgeServerHelloFragment) {
                        // The first two bytes of a ServerHello that claims 10 bytes: same type and sequence as the
                        // real one, a different length, and incomplete.
                        val forged = byteArrayOf(SERVER_HELLO.toByte()) + u24(10) + u16(0) + u24(0) + u24(2) +
                            byteArrayOf(0, 0)
                        outbox.addLast(record(0, HANDSHAKE, forged))
                    }
                    outbox.addLast(record(0, HANDSHAKE, hello) + record(0, HANDSHAKE, done))
                }

                type == HANDSHAKE && fragment.u8(0) == CLIENT_KEY_EXCHANGE -> {
                    transcript += fragment
                    val premaster = u16(psk.size) + ByteArray(psk.size) + u16(psk.size) + psk
                    master = prf(premaster, "master secret", clientRandom + serverRandom, 48)
                    val keys = prf(master, "key expansion", serverRandom + clientRandom, 40)
                    clientCipher = RecordCipher(keys.copyOfRange(0, 16), keys.copyOfRange(32, 36))
                    serverCipher = RecordCipher(keys.copyOfRange(16, 32), keys.copyOfRange(36, 40))
                }

                type == HANDSHAKE && fragment.u8(0) == FINISHED -> {
                    transcript += fragment
                    val verify = prf(master, "server finished", sha256(transcript.reduce { a, b -> a + b }), 12)
                    if (wrongVerifyData) verify[0] = (verify[0].toInt() xor 1).toByte()
                    val finished = record(1, HANDSHAKE, message(FINISHED, 2, verify))
                    if (tamperFinished) finished[finished.size - 1] = (finished.last().toInt() xor 1).toByte()
                    if (forgeAlertBeforeFinished) outbox.addLast(record(0, ALERT, byteArrayOf(2, 40)))
                    outbox.addLast(record(0, CHANGE_CIPHER_SPEC, byteArrayOf(1)) + finished)
                }

                type == APPLICATION_DATA -> applicationData += fragment
            }
        }

        fun message(type: Int, sequence: Int, body: ByteArray) =
            byteArrayOf(type.toByte()) + u24(body.size) + u16(sequence) + u24(0) + u24(body.size) + body

        fun record(epoch: Int, type: Int, payload: ByteArray): ByteArray {
            val sequence = sequenceBytes(epoch, writeSequence[epoch]++)
            val fragment = if (epoch == 0) payload else checkNotNull(serverCipher).seal(sequence, type, payload)
            return byteArrayOf(type.toByte(), DTLS12_MAJOR, DTLS12_MINOR) + sequence + u16(fragment.size) + fragment
        }

        fun queue(datagram: ByteArray) = outbox.addLast(datagram)

        override fun receive(timeoutMillis: Int): ByteArray? = outbox.removeFirstOrNull()

        override fun close() {
            closed = true
        }
    }

    private fun connect(server: ScriptedServer, seconds: Int = 5) =
        KotlinDtls.connect(server, identity, psk, seconds.seconds)

    // Catches a key schedule, transcript or record layer that only works with a HelloVerifyRequest, and application
    // data that does not reach the peer as sent.
    @Test
    fun handshakeWithoutCookieDeliversData() {
        val server = ScriptedServer(psk)
        val channel = connect(server)
        channel.send(byteArrayOf(1, 2, 3))

        assertContentEquals(byteArrayOf(1, 2, 3), server.applicationData.single())
    }

    // Catches a client that skips verifying the server's Finished, the one check that authenticates the bridge.
    @Test
    fun serverFinishedThatDoesNotVerifyIsRejected() {
        val server = ScriptedServer(psk, wrongVerifyData = true)

        val e = assertFailsWith<DtlsException> { connect(server) }

        assertEquals("server Finished does not verify", e.message)
        assertTrue(server.closed)
    }

    // Catches a client that accepts a record whose authentication tag does not match.
    @Test
    fun tamperedRecordIsDropped() {
        val server = ScriptedServer(psk, tamperFinished = true)

        val e = assertFailsWith<DtlsException> { connect(server, seconds = 2) }

        assertEquals("handshake timed out", e.message)
    }

    // Catches retransmissions that reuse record sequence numbers, which an mbedTLS server's replay window drops.
    @Test
    fun retransmissionUsesFreshSequenceNumbers() {
        val server = ScriptedServer(psk, dropFirst = 1)
        connect(server).close()

        val sequences = server.clientHelloSequences
        assertEquals(1, sequences.size)
        assertNotEquals(0L, sequences.single())
    }

    // Catches a handshake that a plaintext fatal alert, which anyone on the network can send, aborts after the keys
    // exist and the server's alerts are protected.
    @Test
    fun plaintextAlertDuringFinalFlightIsIgnored() {
        val server = ScriptedServer(psk, forgeAlertBeforeFinished = true)
        val channel = connect(server)
        channel.send(byteArrayOf(1))

        assertContentEquals(byteArrayOf(1), server.applicationData.single())
    }

    // Catches a forged handshake fragment taking the reassembly slot of the real ServerHello: before keys exist anyone
    // on the network can send one, and a client that keeps the forgery drops the real message and fails every attempt.
    @Test
    fun forgedFragmentDoesNotBlockTheRealServerHello() {
        val server = ScriptedServer(psk, forgeServerHelloFragment = true)
        val channel = connect(server)
        channel.send(byteArrayOf(1))

        assertContentEquals(byteArrayOf(1), server.applicationData.single())
    }

    // Catches a client that ends a stream on an unauthenticated plaintext close_notify anyone on the network can send.
    @Test
    fun plaintextAlertAfterHandshakeIsIgnored() {
        val server = ScriptedServer(psk)
        val channel = connect(server)

        server.queue(server.record(0, ALERT, byteArrayOf(1, 0)))
        assertFalse(channel.awaitPeerClose(10))
        server.queue(server.record(1, ALERT, byteArrayOf(1, 0)))
        assertTrue(channel.awaitPeerClose(10))
    }

    // Catches a client that waits out its timeout when the bridge refuses with the warning `user_cancelled`, which
    // its guide says means every stream slot is taken.
    @Test
    fun userCancelledFailsHandshake() {
        val server = ScriptedServer(psk, refuseWithUserCancelled = true)

        val e = assertFailsWith<DtlsException> { connect(server) }

        assertEquals("alert 90 from the peer", e.message)
    }
}
