@file:OptIn(ExperimentalForeignApi::class)

package io.openhue.kmp.tls

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayCreate
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFArrayRef
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRefVar
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.kCFTypeArrayCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSURLAuthenticationChallenge
import platform.Foundation.NSURLAuthenticationMethodServerTrust
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengeDisposition
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionAuthChallengeUseCredential
import platform.Foundation.credentialForTrust
import platform.Foundation.serverTrust
import platform.Security.SecCertificateCopyCommonName
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecCertificateRef
import platform.Security.SecPolicyCreateBasicX509
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.SecTrustCreateWithCertificates
import platform.Security.SecTrustEvaluateWithError
import platform.Security.SecTrustRef
import platform.Security.SecTrustRefVar
import platform.Security.SecTrustSetAnchorCertificates
import platform.Security.SecTrustSetAnchorCertificatesOnly
import platform.Security.errSecSuccess

// SecPolicyCreateSSL is not usable: since iOS 13 it ignores the CN and requires a subjectAltName,
// which bridge leaves lack. A basic X.509 policy checks the chain; the CN is compared by hand.
internal actual fun verifyBridgeChain(leafDer: ByteArray, anchorsPem: List<String>, bridgeId: String?): Boolean {
    val owned = mutableListOf<CFTypeRef>()
    try {
        val leaf = certificate(leafDer)?.also { owned += it } ?: return false
        val anchors = anchorsPem.map { pem -> certificate(pemToDer(pem))?.also { owned += it } ?: return false }
        val anchorArray = cfArrayOf(anchors)?.also { owned += it } ?: return false
        val policy = SecPolicyCreateBasicX509()?.also { owned += it } ?: return false
        val trust = memScoped {
            val out = alloc<SecTrustRefVar>()
            if (SecTrustCreateWithCertificates(leaf, policy, out.ptr) != errSecSuccess) return false
            out.value
        }?.also { owned += it } ?: return false
        if (SecTrustSetAnchorCertificates(trust, anchorArray) != errSecSuccess) return false
        if (SecTrustSetAnchorCertificatesOnly(trust, true) != errSecSuccess) return false
        if (!SecTrustEvaluateWithError(trust, null)) return false
        return bridgeId == null || bridgeIdMatches(commonName(leaf), bridgeId)
    } finally {
        owned.forEach { CFRelease(it) }
    }
}

/** Judges the server trust from an `NSURLSession` challenge by its leaf alone, via [verifyBridgeChain]. */
internal fun evaluateServerTrust(trust: SecTrustRef, anchorsPem: List<String>, bridgeId: String?): Boolean {
    val der = serverLeafDer(trust) ?: return false
    return verifyBridgeChain(der, anchorsPem, bridgeId)
}

/**
 * A Darwin engine `handleChallenge` body: server trust is granted only when [acceptLeaf] accepts the leaf's DER
 * (`null` when the challenge carries none), other challenges are left alone.
 */
internal fun handleBridgeChallenge(
    challenge: NSURLAuthenticationChallenge,
    acceptLeaf: (ByteArray?) -> Boolean,
    completionHandler: (NSURLSessionAuthChallengeDisposition, NSURLCredential?) -> Unit,
) {
    val space = challenge.protectionSpace
    if (space.authenticationMethod != NSURLAuthenticationMethodServerTrust) {
        completionHandler(NSURLSessionAuthChallengePerformDefaultHandling, null)
        return
    }
    val trust = space.serverTrust
    val leaf = trust?.let(::serverLeafDer)
    if (acceptLeaf(leaf) && trust != null) {
        completionHandler(NSURLSessionAuthChallengeUseCredential, NSURLCredential.credentialForTrust(trust))
    } else {
        completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge, null)
    }
}

internal actual fun leafCommonName(leafDer: ByteArray): String? {
    val leaf = certificate(leafDer) ?: return null
    try {
        return commonName(leaf)
    } finally {
        CFRelease(leaf)
    }
}

private fun serverLeafDer(trust: SecTrustRef): ByteArray? {
    val chain = SecTrustCopyCertificateChain(trust) ?: return null
    try {
        if (CFArrayGetCount(chain) < 1) return null
        val leaf: SecCertificateRef = CFArrayGetValueAtIndex(chain, 0)?.reinterpret() ?: return null
        return copyDer(leaf)
    } finally {
        CFRelease(chain)
    }
}

private fun certificate(der: ByteArray): SecCertificateRef? {
    if (der.isEmpty()) return null
    val data = der.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), der.size.convert()) } ?: return null
    try {
        return SecCertificateCreateWithData(null, data)
    } finally {
        CFRelease(data)
    }
}

private fun copyDer(certificate: SecCertificateRef): ByteArray? {
    val data = SecCertificateCopyData(certificate) ?: return null
    try {
        val bytes = CFDataGetBytePtr(data) ?: return null
        return bytes.reinterpret<ByteVar>().readBytes(CFDataGetLength(data).convert())
    } finally {
        CFRelease(data)
    }
}

private fun cfArrayOf(items: List<SecCertificateRef>): CFArrayRef? = memScoped {
    CFArrayCreate(
        null,
        allocArrayOf(items).reinterpret<COpaquePointerVar>(),
        items.size.convert(),
        kCFTypeArrayCallBacks.ptr
    )
}

private fun commonName(certificate: SecCertificateRef): String? = memScoped {
    val out = alloc<CFStringRefVar>()
    if (SecCertificateCopyCommonName(certificate, out.ptr) != errSecSuccess) return null
    CFBridgingRelease(out.value) as? String
}
