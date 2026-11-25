package io.openhue.kmp.entertainment

/** A UDP socket connected to one peer. Every call blocks, so callers keep it on one thread. */
internal interface Datagrams {
    fun send(packet: ByteArray)

    /** The next datagram, or `null` when none arrives within [timeoutMillis] (at least 1). */
    fun receive(timeoutMillis: Int): ByteArray?

    fun close()
}

/** Larger than any datagram the bridge sends. */
internal const val MAX_DATAGRAM = 2048

/** A UDP socket connected to [host]:[port]: `java.net` on JVM and Android, POSIX sockets on Apple. */
internal expect fun openDatagrams(host: String, port: Int): Datagrams
