package io.openhue.kmp.events

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorClientCertificateRequired
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorSecureConnectionFailed
import platform.Foundation.NSURLErrorUserCancelledAuthentication

// A cancelled server-trust challenge ends the task with NSURLErrorCancelled; -1200..-1206 are the TLS errors.
internal actual fun isTlsRejection(error: Throwable): Boolean {
    val origin = (error as? DarwinHttpRequestException)?.origin ?: return false
    if (origin.domain != NSURLErrorDomain) return false
    val code = origin.code
    return code == NSURLErrorCancelled ||
        code == NSURLErrorUserCancelledAuthentication ||
        code in NSURLErrorClientCertificateRequired..NSURLErrorSecureConnectionFailed
}
