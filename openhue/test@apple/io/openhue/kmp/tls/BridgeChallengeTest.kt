package io.openhue.kmp.tls

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.openhue.kmp.BridgeTrustException
import io.openhue.kmp.HueTransportException
import io.openhue.kmp.PinnedBridgeId
import io.openhue.kmp.TestData
import io.openhue.kmp.hueFailure
import platform.Foundation.NSError
import platform.Foundation.NSURLAuthenticationChallenge
import platform.Foundation.NSURLAuthenticationChallengeSenderProtocol
import platform.Foundation.NSURLAuthenticationMethodHTTPBasic
import platform.Foundation.NSURLAuthenticationMethodServerTrust
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLErrorCancelled
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLProtectionSpace
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengeDisposition
import platform.darwin.NSObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class BridgeChallengeTest {
    private val anchors = listOf(TestData.text("certs/test-root.pem"))

    // What a task ends with after its server-trust challenge is cancelled, and after any other cancellation.
    private val cancelled =
        DarwinHttpRequestException(NSError.errorWithDomain(NSURLErrorDomain, NSURLErrorCancelled, null))

    private class NoSender : NSObject(), NSURLAuthenticationChallengeSenderProtocol {
        override fun useCredential(
            credential: NSURLCredential,
            forAuthenticationChallenge: NSURLAuthenticationChallenge
        ) = Unit

        override fun continueWithoutCredentialForAuthenticationChallenge(challenge: NSURLAuthenticationChallenge) = Unit

        override fun cancelAuthenticationChallenge(challenge: NSURLAuthenticationChallenge) = Unit
    }

    // A challenge built by hand carries no server trust, so the handler sees no leaf to accept.
    private fun challenge(method: String?) = NSURLAuthenticationChallenge(
        protectionSpace = NSURLProtectionSpace(
            host = "192.0.2.10",
            port = 443,
            protocol = "https",
            realm = null,
            authenticationMethod = method,
        ),
        proposedCredential = null,
        previousFailureCount = 0,
        failureResponse = null,
        error = null,
        sender = NoSender(),
    )

    // Catches a server-trust challenge cancelled without recording a rejection: the task's NSURLErrorCancelled would
    // then reach the caller as a transport failure, not BridgeTrustException with the pinned id.
    @Test
    fun cancelledServerTrustMapsToTrustException() {
        val pinned = PinnedBridgeId("0017880000abcdef")
        var disposition: NSURLSessionAuthChallengeDisposition? = null

        handleBridgeChallenge(challenge(NSURLAuthenticationMethodServerTrust), { pinned.verify(it, anchors) }) { d, _ ->
            disposition = d
        }

        assertEquals(NSURLSessionAuthChallengeCancelAuthenticationChallenge, disposition)
        val error = assertIs<BridgeTrustException>(hueFailure(cancelled, pinned))
        assertEquals("0017880000abcdef", error.expectedBridgeId)
        assertNull(error.presentedBridgeId)
    }

    // Catches every NSURLErrorCancelled read as a trust failure: with no rejection recorded (another challenge type,
    // a closed session) it is a transport failure.
    @Test
    fun cancellationWithoutRejectionIsTransportException() {
        val pinned = PinnedBridgeId("0017880000abcdef")

        handleBridgeChallenge(challenge(NSURLAuthenticationMethodHTTPBasic), { pinned.verify(it, anchors) }) { _, _ -> }

        val _ = assertIs<HueTransportException>(hueFailure(cancelled, pinned))
    }
}
