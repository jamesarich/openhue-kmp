package io.openhue.kmp.events

import javax.net.ssl.SSLException

// Covers SSLHandshakeException (untrusted chain) and SSLPeerUnverifiedException (wrong bridge id).
internal actual fun isTlsRejection(error: Throwable): Boolean = error is SSLException
