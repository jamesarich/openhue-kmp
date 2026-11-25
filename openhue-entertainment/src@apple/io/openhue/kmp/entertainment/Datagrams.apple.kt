@file:OptIn(ExperimentalForeignApi::class)

package io.openhue.kmp.entertainment

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_UNSPEC
import platform.posix.EINTR
import platform.posix.POLLIN
import platform.posix.SOCK_DGRAM
import platform.posix.addrinfo
import platform.posix.errno
import platform.posix.freeaddrinfo
import platform.posix.getaddrinfo
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.recv
import platform.posix.socket

internal actual fun openDatagrams(host: String, port: Int): Datagrams = PosixDatagrams(connectUdp(host, port))

private fun connectUdp(host: String, port: Int): Int = memScoped {
    val hints = alloc<addrinfo>().apply {
        ai_family = AF_UNSPEC
        ai_socktype = SOCK_DGRAM
    }
    val result = allocPointerTo<addrinfo>()
    if (getaddrinfo(host, port.toString(), hints.ptr, result.ptr) != 0) throw DtlsException("cannot resolve the bridge")
    try {
        val info = checkNotNull(result.value).pointed
        val fd = socket(info.ai_family, info.ai_socktype, info.ai_protocol)
        if (fd < 0) throw DtlsException("socket failed: errno $errno")
        if (platform.posix.connect(fd, info.ai_addr, info.ai_addrlen) != 0) {
            val error = errno
            platform.posix.close(fd)
            throw DtlsException("connect failed: errno $error")
        }
        fd
    } finally {
        freeaddrinfo(result.value)
    }
}

private class PosixDatagrams(private val fd: Int) : Datagrams {
    private val buffer = ByteArray(MAX_DATAGRAM)
    private var closed = false

    override fun send(packet: ByteArray) {
        val sent = packet.usePinned { platform.posix.send(fd, it.addressOf(0), packet.size.convert(), 0) }
        if (sent < 0) throw DtlsException("send failed: errno $errno")
    }

    override fun receive(timeoutMillis: Int): ByteArray? = memScoped {
        val request = alloc<pollfd>().apply {
            fd = this@PosixDatagrams.fd
            events = POLLIN.convert()
        }
        val ready = poll(request.ptr, 1.convert(), timeoutMillis.coerceAtLeast(1))
        when {
            ready == 0 -> null
            ready < 0 && errno == EINTR -> null
            ready < 0 -> throw DtlsException("poll failed: errno $errno")
            else -> {
                // ECONNREFUSED here is the ICMP port-unreachable a connected UDP socket reports.
                val n = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.convert(), 0) }
                if (n < 0) throw DtlsException("receive failed: errno $errno")
                buffer.copyOf(n.toInt())
            }
        }
    }

    // Closing twice could close a descriptor the process has reused since.
    override fun close() {
        if (closed) return
        closed = true
        platform.posix.close(fd)
    }
}
