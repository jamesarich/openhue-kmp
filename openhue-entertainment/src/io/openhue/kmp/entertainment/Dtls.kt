package io.openhue.kmp.entertainment

import kotlin.time.Duration

/** A connected DTLS session. Every call blocks, so callers keep it on one thread. */
internal interface DtlsChannel {
    fun send(data: ByteArray)

    /** Waits up to [waitMillis] for an incoming record; `true` once the peer has closed the session. */
    fun awaitPeerClose(waitMillis: Int): Boolean

    /** Sends `close_notify` and releases the socket. */
    fun close()
}

/** Opens DTLS 1.2 sessions with `TLS_PSK_WITH_AES_128_GCM_SHA256`, the one suite the bridge accepts. */
internal fun interface DtlsConnector {
    /** Blocks until the handshake with [host]:[port] completes or [timeout] passes; fails with the platform error. */
    fun connect(host: String, port: Int, identity: String, psk: ByteArray, timeout: Duration): DtlsChannel
}

/** The DTLS client every platform uses. */
internal fun platformDtls(): DtlsConnector = KotlinDtls
