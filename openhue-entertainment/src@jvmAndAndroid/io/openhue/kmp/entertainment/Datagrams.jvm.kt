package io.openhue.kmp.entertainment

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

internal actual fun openDatagrams(host: String, port: Int): Datagrams = JvmDatagrams(host, port)

private class JvmDatagrams(host: String, port: Int) : Datagrams {
    private val socket = DatagramSocket().apply {
        runCatching { connect(InetSocketAddress(host, port)) }.onFailure { close() }.getOrThrow()
    }
    private val buffer = ByteArray(MAX_DATAGRAM)

    override fun send(packet: ByteArray) {
        socket.send(DatagramPacket(packet, packet.size))
    }

    override fun receive(timeoutMillis: Int): ByteArray? {
        socket.soTimeout = timeoutMillis.coerceAtLeast(1)
        val packet = DatagramPacket(buffer, buffer.size)
        return try {
            socket.receive(packet)
            buffer.copyOf(packet.length)
        } catch (@Suppress("SwallowedException") _: SocketTimeoutException) {
            null
        }
    }

    override fun close() {
        socket.close()
    }
}
