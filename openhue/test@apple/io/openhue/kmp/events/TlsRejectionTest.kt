package io.openhue.kmp.events

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorServerCertificateUntrusted
import platform.Foundation.NSURLErrorTimedOut
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TlsRejectionTest {
    private fun darwinError(code: Long) =
        DarwinHttpRequestException(NSError.errorWithDomain(NSURLErrorDomain, code, null))

    // Catches the Darwin engine's trust failures read as dropped connections: the bridge challenge handler cancels
    // the challenge (the task ends with NSURLErrorCancelled) and Darwin's own check reports -1202, both IOExceptions.
    @Test
    fun darwinTrustFailuresAreNotRetried() {
        assertFalse(isRetryableTransportFailure(darwinError(NSURLErrorCancelled)))
        assertFalse(isRetryableTransportFailure(darwinError(NSURLErrorServerCertificateUntrusted)))
    }

    // Catches the classifier swallowing real disconnects on Apple, which would end the stream on a Wi-Fi blip.
    @Test
    fun darwinNetworkFailuresAreRetried() {
        assertTrue(isRetryableTransportFailure(darwinError(NSURLErrorNetworkConnectionLost)))
        assertTrue(isRetryableTransportFailure(darwinError(NSURLErrorTimedOut)))
    }
}
