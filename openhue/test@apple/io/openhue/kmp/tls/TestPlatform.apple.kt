@file:OptIn(ExperimentalForeignApi::class)

package io.openhue.kmp.tls

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSError
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLAuthenticationChallenge
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengeDisposition
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDelegateProtocol
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.serverTrust
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecCertificateRef
import platform.Security.SecTrustCopyCertificateChain
import platform.darwin.NSObject
import platform.posix.getenv
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal actual fun sha256(bytes: ByteArray): ByteArray {
    val digest = ByteArray(CC_SHA256_DIGEST_LENGTH)
    bytes.usePinned { input ->
        digest.usePinned { out ->
            CC_SHA256(input.addressOf(0), bytes.size.convert(), out.addressOf(0).reinterpret())
        }
    }
    return digest
}

internal actual fun platformCertificateDer(der: ByteArray): ByteArray {
    val data = der.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), der.size.convert()) }
    try {
        val certificate = checkNotNull(SecCertificateCreateWithData(null, data)) { "Security rejected the certificate" }
        try {
            return copyBytes(SecCertificateCopyData(certificate))
        } finally {
            CFRelease(certificate)
        }
    } finally {
        CFRelease(data)
    }
}

internal actual fun env(name: String): String? = getenv(name)?.toKString()

internal actual suspend fun fetchLeafDer(host: String, port: Int): ByteArray = suspendCancellableCoroutine { cont ->
    val queue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
    val capture = LeafCapture { result ->
        if (cont.isActive) result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
    }
    val session = NSURLSession.sessionWithConfiguration(
        NSURLSessionConfiguration.ephemeralSessionConfiguration,
        capture,
        queue,
    )
    val task = session.dataTaskWithURL(checkNotNull(NSURL.URLWithString("https://$host:$port/")))
    cont.invokeOnCancellation { session.invalidateAndCancel() }
    task.resume()
}

/** Test-only delegate: copies the server's leaf from the trust challenge, then cancels the request. */
private class LeafCapture(private val done: (Result<ByteArray>) -> Unit) :
    NSObject(), NSURLSessionDelegateProtocol, NSURLSessionTaskDelegateProtocol {
    private var delivered = false

    override fun URLSession(
        session: NSURLSession,
        didReceiveChallenge: NSURLAuthenticationChallenge,
        completionHandler: (NSURLSessionAuthChallengeDisposition, NSURLCredential?) -> Unit,
    ) {
        val result = runCatching {
            val trust = checkNotNull(didReceiveChallenge.protectionSpace.serverTrust) { "no server trust in challenge" }
            val chain = checkNotNull(SecTrustCopyCertificateChain(trust)) { "no certificate chain" }
            try {
                check(CFArrayGetCount(chain) > 0) { "empty certificate chain" }
                val leaf: SecCertificateRef = checkNotNull(CFArrayGetValueAtIndex(chain, 0)).reinterpret()
                copyBytes(SecCertificateCopyData(leaf))
            } finally {
                CFRelease(chain)
            }
        }
        completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge, null)
        session.invalidateAndCancel()
        deliver(result)
    }

    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        deliver(Result.failure(IllegalStateException("no TLS challenge: ${didCompleteWithError?.localizedDescription}")))
    }

    private fun deliver(result: Result<ByteArray>) {
        if (delivered) return
        delivered = true
        done(result)
    }
}

private fun copyBytes(data: CFDataRef?): ByteArray {
    checkNotNull(data) { "no certificate data" }
    try {
        return checkNotNull(CFDataGetBytePtr(data)).reinterpret<ByteVar>().readBytes(CFDataGetLength(data).convert())
    } finally {
        CFRelease(data)
    }
}
