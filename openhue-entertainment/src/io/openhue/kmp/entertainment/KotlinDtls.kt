package io.openhue.kmp.entertainment

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal const val DTLS12_MAJOR: Byte = 0xFE.toByte()
internal const val DTLS12_MINOR: Byte = 0xFD.toByte()

internal const val CHANGE_CIPHER_SPEC = 20
internal const val ALERT = 21
internal const val HANDSHAKE = 22
internal const val APPLICATION_DATA = 23

internal const val CLIENT_HELLO = 1
internal const val SERVER_HELLO = 2
internal const val HELLO_VERIFY_REQUEST = 3
private const val SERVER_KEY_EXCHANGE = 12
internal const val SERVER_HELLO_DONE = 14
internal const val CLIENT_KEY_EXCHANGE = 16
internal const val FINISHED = 20

internal const val TLS_PSK_WITH_AES_128_GCM_SHA256 = 0x00A8

// RFC 5746: signals secure renegotiation without an extension; servers may refuse a hello without it.
private const val TLS_EMPTY_RENEGOTIATION_INFO_SCSV = 0x00FF
private const val RECORD_HEADER = 13
private const val HANDSHAKE_HEADER = 12
internal const val RANDOM_SIZE = 32
private const val MASTER_SECRET_SIZE = 48
private const val KEY_SIZE = 16
private const val SALT_SIZE = 4
private const val VERIFY_DATA_SIZE = 12
private const val ALERT_WARNING = 1
private const val ALERT_FATAL = 2
private const val CLOSE_NOTIFY = 0
private const val USER_CANCELLED = 90

// A PSK handshake message is at most a few hundred bytes; anything larger is refused before allocating.
private const val MAX_HANDSHAKE_MESSAGE = 4096

// How far ahead of the next expected handshake message a fragment may be buffered.
private const val REORDER_WINDOW = 4
private val INITIAL_RETRANSMIT = 1000.milliseconds
private val MAX_RETRANSMIT = 4000.milliseconds

/** A DTLS failure: an alert from the peer, a message this client cannot accept, or a handshake timeout. */
internal class DtlsException(message: String) : Exception(message)

/**
 * A DTLS 1.2 client for the one configuration the Hue bridge speaks: PSK key exchange with
 * `TLS_PSK_WITH_AES_128_GCM_SHA256` (RFC 6347, RFC 5246, RFC 4279, RFC 5487), no certificates and no extensions
 * (secure renegotiation is signaled with the RFC 5746 SCSV). The handshake answers a HelloVerifyRequest cookie,
 * retransmits flights with fresh record sequence numbers on a doubling timer, and verifies the server's Finished
 * before any application data is sent.
 */
internal object KotlinDtls : DtlsConnector {
    override fun connect(host: String, port: Int, identity: String, psk: ByteArray, timeout: Duration): DtlsChannel =
        connect(openDatagrams(host, port), identity, psk, timeout)

    /** Runs the handshake over [socket], which is closed if it fails. */
    fun connect(socket: Datagrams, identity: String, psk: ByteArray, timeout: Duration): DtlsChannel {
        try {
            val deadline = TimeSource.Monotonic.markNow() + timeout
            return DtlsHandshake(socket, identity.encodeToByteArray(), psk, deadline).run()
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) { // The socket must not leak on any failure.
            socket.close()
            throw e
        }
    }
}

private class Record(val type: Int, val epoch: Int, val fragment: ByteArray)

/** One record of a flight, sealed again with a fresh sequence number every time the flight is sent. */
private class FlightRecord(val epoch: Int, val type: Int, val payload: ByteArray)

/** Frames records, one write sequence per epoch, and protects epoch 1 once [startReading] / [writeCipher] are set. */
private class RecordLayer {
    private val writeSequence = longArrayOf(0, 0)
    var writeCipher: RecordCipher? = null
    var readCipher: RecordCipher? = null
        private set

    fun startReading(cipher: RecordCipher) {
        readCipher = cipher
    }

    fun record(epoch: Int, type: Int, payload: ByteArray): ByteArray {
        val sequence = sequenceBytes(epoch, writeSequence[epoch]++)
        val fragment = if (epoch == 0) payload else checkNotNull(writeCipher).seal(sequence, type, payload)
        return byteArrayOf(type.toByte(), DTLS12_MAJOR, DTLS12_MINOR) + sequence + u16(fragment.size) + fragment
    }

    /** The records in [datagram], decrypted in epoch 1. A truncated, forged or unknown-epoch record is dropped. */
    fun parse(datagram: ByteArray): List<Record> {
        val records = mutableListOf<Record>()
        var offset = 0
        while (offset + RECORD_HEADER <= datagram.size) {
            val type = datagram.u8(offset)
            val epoch = datagram.u16(offset + 3)
            val end = offset + RECORD_HEADER + datagram.u16(offset + 11)
            if (end > datagram.size) break
            val sequence = datagram.copyOfRange(offset + 3, offset + 11)
            val raw = datagram.copyOfRange(offset + RECORD_HEADER, end)
            val fragment = when (epoch) {
                0 -> raw
                1 -> readCipher?.open(sequence, type, raw)
                else -> null
            }
            if (fragment != null) records += Record(type, epoch, fragment)
            offset = end
        }
        return records
    }
}

private class Message(val type: Int, val sequence: Int, val body: ByteArray) {
    /** The message as the handshake hash covers it: one unfragmented DTLS handshake message (RFC 6347 4.2.6). */
    val raw: ByteArray
        get() = byteArrayOf(type.toByte()) + u24(body.size) + u16(sequence) + u24(0) + u24(body.size) + body
}

private class Reassembly(val type: Int, length: Int) {
    val body = ByteArray(length)
    private val filled = BooleanArray(length)
    private var count = 0
    val complete get() = count == body.size

    fun add(offset: Int, source: ByteArray, start: Int, length: Int) {
        for (i in 0 until length) {
            if (!filled[offset + i]) {
                filled[offset + i] = true
                count++
            }
        }
        source.copyInto(body, offset, start, start + length)
    }
}

private class DtlsHandshake(
    private val socket: Datagrams,
    private val identity: ByteArray,
    private val psk: ByteArray,
    private val deadline: TimeMark,
) {
    private val records = RecordLayer()
    private val transcript = mutableListOf<ByteArray>()
    private val clientRandom = secureRandom(RANDOM_SIZE)
    private val pending = mutableMapOf<Int, Reassembly>()
    private var sendSequence = 0
    private var readSequence = 0

    fun run(): DtlsChannel {
        val firstHello = send(CLIENT_HELLO, clientHello(cookie = ByteArray(0)))
        val first = exchange(listOf(FlightRecord(0, HANDSHAKE, firstHello.raw))) { received ->
            received.any { it.type == HELLO_VERIFY_REQUEST || it.type == SERVER_HELLO_DONE }
        }
        val serverFlight = first.find { it.type == HELLO_VERIFY_REQUEST }?.let { verify ->
            // RFC 6347 4.2.1: the handshake hash starts at the ClientHello that carries the cookie.
            transcript.clear()
            val hello = send(CLIENT_HELLO, clientHello(cookie(verify.body)))
            exchange(listOf(FlightRecord(0, HANDSHAKE, hello.raw))) { received ->
                received.any { it.type == SERVER_HELLO_DONE }
            }
        } ?: first
        val serverRandom = serverRandom(serverFlight)

        val premaster = u16(psk.size) + ByteArray(psk.size) + u16(psk.size) + psk
        val master = prf(premaster, "master secret", clientRandom + serverRandom, MASTER_SECRET_SIZE)
        val keys = prf(master, "key expansion", serverRandom + clientRandom, 2 * (KEY_SIZE + SALT_SIZE))
        // key_block: client_write_key, server_write_key, client_write_IV (salt), server_write_IV (salt).
        val clientSalt = 2 * KEY_SIZE
        val serverSalt = clientSalt + SALT_SIZE
        records.writeCipher = RecordCipher(keys.copyOfRange(0, KEY_SIZE), keys.copyOfRange(clientSalt, serverSalt))
        records.startReading(
            RecordCipher(
                keys.copyOfRange(KEY_SIZE, clientSalt),
                keys.copyOfRange(serverSalt, keys.size)
            )
        )

        val keyExchange = send(CLIENT_KEY_EXCHANGE, u16(identity.size) + identity)
        val clientVerify = prf(master, "client finished", sha256(transcript.join()), VERIFY_DATA_SIZE)
        val finished = send(FINISHED, clientVerify)
        val serverVerify = prf(master, "server finished", sha256(transcript.join()), VERIFY_DATA_SIZE)

        val flight = listOf(
            FlightRecord(0, HANDSHAKE, keyExchange.raw),
            FlightRecord(0, CHANGE_CIPHER_SPEC, byteArrayOf(1)),
            FlightRecord(1, HANDSHAKE, finished.raw),
        )
        val reply = exchange(flight) { received -> received.any { it.type == FINISHED } }
        val serverFinished = reply.first { it.type == FINISHED }
        if (!constantTimeEquals(serverFinished.body, serverVerify)) {
            throw DtlsException("server Finished does not verify")
        }
        return DtlsSession(socket, records)
    }

    private fun send(type: Int, body: ByteArray): Message =
        Message(type, sendSequence++, body).also { transcript += it.raw }

    @Suppress("MagicNumber") // Field lengths of the ClientHello layout.
    private fun clientHello(cookie: ByteArray): ByteArray =
        byteArrayOf(DTLS12_MAJOR, DTLS12_MINOR) + clientRandom +
            byteArrayOf(0) + // session id
            byteArrayOf(cookie.size.toByte()) + cookie +
            u16(4) + u16(TLS_PSK_WITH_AES_128_GCM_SHA256) + u16(TLS_EMPTY_RENEGOTIATION_INFO_SCSV) +
            byteArrayOf(1, 0) // compression: null only

    // HelloVerifyRequest: server_version (2), then the cookie with a one-byte length.
    @Suppress("MagicNumber") // Field offsets of the HelloVerifyRequest layout.
    private fun cookie(body: ByteArray): ByteArray {
        if (body.size < 3 || body.size < 3 + body.u8(2)) throw DtlsException("malformed HelloVerifyRequest")
        return body.copyOfRange(3, 3 + body.u8(2))
    }

    @Suppress("MagicNumber", "ThrowsCount") // ServerHello field offsets; one refusal per field checked.
    private fun serverRandom(flight: List<Message>): ByteArray {
        val unexpected = flight.filter { it.type !in setOf(SERVER_HELLO, SERVER_KEY_EXCHANGE, SERVER_HELLO_DONE) }
        if (unexpected.isNotEmpty()) throw DtlsException("unexpected handshake message ${unexpected.first().type}")
        val hello = flight.firstOrNull { it.type == SERVER_HELLO }?.body ?: throw DtlsException("no ServerHello")
        // server_version (2), random (32), session_id (1 + n), cipher_suite (2), compression (1), extensions.
        val sessionIdEnd = 2 + RANDOM_SIZE + 1 + (hello.getOrNull(2 + RANDOM_SIZE)?.toInt()?.and(0xFF) ?: 0)
        if (hello.size < sessionIdEnd + 3) throw DtlsException("malformed ServerHello")
        if (hello[0] != DTLS12_MAJOR || hello[1] != DTLS12_MINOR) throw DtlsException("server did not choose DTLS 1.2")
        if (hello.u16(sessionIdEnd) != TLS_PSK_WITH_AES_128_GCM_SHA256) {
            throw DtlsException("server chose another cipher suite")
        }
        if (hello[sessionIdEnd + 2].toInt() != 0) throw DtlsException("server chose compression")
        return hello.copyOfRange(2, 2 + RANDOM_SIZE)
    }

    /** Sends [flight] and collects the peer's handshake messages until [done], retransmitting on a doubling timer. */
    private fun exchange(flight: List<FlightRecord>, done: (List<Message>) -> Boolean): List<Message> {
        val received = mutableListOf<Message>()
        var interval = INITIAL_RETRANSMIT
        transmit(flight)
        var sentAt = TimeSource.Monotonic.markNow()
        while (true) {
            if (deadline.hasPassedNow()) throw DtlsException("handshake timed out")
            val wait = minOf(interval - sentAt.elapsedNow(), -deadline.elapsedNow())
            val datagram = if (wait.isPositive()) socket.receive(wait.inWholeMilliseconds.toInt()) else null
            if (datagram == null) {
                if (sentAt.elapsedNow() >= interval) {
                    interval = minOf(interval * 2, MAX_RETRANSMIT)
                    transmit(flight)
                    sentAt = TimeSource.Monotonic.markNow()
                }
                continue
            }
            for (record in records.parse(datagram)) {
                // Once keys exist, only epoch 1 records count, so a plaintext forgery can neither abort the handshake
                // nor take the sequence number the server's Finished needs.
                if (records.readCipher != null && record.epoch != 1) continue
                when (record.type) {
                    ALERT -> checkAlert(record.fragment)
                    HANDSHAKE ->
                        received += deliver(record.fragment)
                }
            }
            if (done(received)) return received
        }
    }

    // RFC 6347 4.2.4: a retransmitted record gets a new sequence number, or the peer's replay window drops it.
    private fun transmit(flight: List<FlightRecord>) {
        flight.forEach { socket.send(records.record(it.epoch, it.type, it.payload)) }
    }

    /** Reassembles the handshake fragments in one record and returns the messages now complete, in order. */
    private fun deliver(fragment: ByteArray): List<Message> {
        var offset = 0
        while (offset + HANDSHAKE_HEADER <= fragment.size) {
            val type = fragment.u8(offset)
            val length = fragment.u24(offset + 1)
            val sequence = fragment.u16(offset + 4)
            val fragmentOffset = fragment.u24(offset + 6)
            val fragmentLength = fragment.u24(offset + 9)
            val end = offset + HANDSHAKE_HEADER + fragmentLength
            if (end > fragment.size || fragmentOffset + fragmentLength > length) break
            if (length <= MAX_HANDSHAKE_MESSAGE && sequence in readSequence until readSequence + REORDER_WINDOW) {
                // A fragment that disagrees with the slot replaces it: before keys exist anyone on the network can
                // send one, and a forgery must not hold the slot against the real message.
                val slot = pending[sequence]?.takeIf { it.type == type && it.body.size == length }
                    ?: Reassembly(type, length).also { pending[sequence] = it }
                slot.add(fragmentOffset, fragment, offset + HANDSHAKE_HEADER, fragmentLength)
            }
            offset = end
        }
        val complete = mutableListOf<Message>()
        while (true) {
            val next = pending[readSequence]?.takeIf { it.complete } ?: break
            pending.remove(readSequence)
            val message = Message(next.type, readSequence++, next.body)
            if (message.type != HELLO_VERIFY_REQUEST) transcript += message.raw
            complete += message
        }
        return complete
    }
}

/**
 * Fails on a fatal alert, and on the warning `user_cancelled`, which Signify's guide says the bridge sends when its
 * stream slots are taken (not confirmed on hardware); failing fast avoids waiting out the handshake timeout.
 */
private fun checkAlert(fragment: ByteArray) {
    if (fragment.size < 2) return
    if (fragment.u8(0) == ALERT_FATAL || fragment.u8(1) == USER_CANCELLED) {
        throw DtlsException("alert ${fragment.u8(1)} from the peer")
    }
}

/** An established session: application data out, authenticated alerts in. */
private class DtlsSession(private val socket: Datagrams, private val records: RecordLayer) : DtlsChannel {
    private var peerClosed = false

    override fun send(data: ByteArray) {
        socket.send(records.record(1, APPLICATION_DATA, data))
    }

    override fun awaitPeerClose(waitMillis: Int): Boolean {
        if (peerClosed) return true
        val deadline = TimeSource.Monotonic.markNow() + waitMillis.coerceAtLeast(1).milliseconds
        while (!deadline.hasPassedNow()) {
            val left = (-deadline.elapsedNow()).inWholeMilliseconds.toInt().coerceAtLeast(1)
            val datagram = socket.receive(left) ?: return false
            // Only epoch 1 alerts are authenticated; a plaintext alert could come from anyone on the network.
            for (record in records.parse(datagram)) {
                if (record.type != ALERT || record.epoch != 1 || record.fragment.size < 2) continue
                if (record.fragment.u8(1) == CLOSE_NOTIFY) {
                    peerClosed = true
                    return true
                }
                checkAlert(record.fragment)
            }
        }
        return false
    }

    override fun close() {
        try {
            if (!peerClosed) {
                socket.send(records.record(1, ALERT, byteArrayOf(ALERT_WARNING.toByte(), CLOSE_NOTIFY.toByte())))
            }
        } finally {
            socket.close()
        }
    }
}

@Suppress("MagicNumber")
internal fun sequenceBytes(epoch: Int, sequence: Long): ByteArray =
    u16(epoch) + ByteArray(6) { (sequence ushr (8 * (5 - it))).toByte() }

@Suppress("MagicNumber")
internal fun u16(value: Int) = byteArrayOf((value ushr 8).toByte(), value.toByte())

@Suppress("MagicNumber")
internal fun u24(value: Int) = byteArrayOf((value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte())

@Suppress("MagicNumber")
internal fun ByteArray.u8(offset: Int) = this[offset].toInt() and 0xFF

@Suppress("MagicNumber")
internal fun ByteArray.u16(offset: Int) = u8(offset) shl 8 or u8(offset + 1)

@Suppress("MagicNumber")
internal fun ByteArray.u24(offset: Int) = u8(offset) shl 16 or u16(offset + 1)

private fun List<ByteArray>.join(): ByteArray = fold(ByteArray(0)) { acc, bytes -> acc + bytes }
