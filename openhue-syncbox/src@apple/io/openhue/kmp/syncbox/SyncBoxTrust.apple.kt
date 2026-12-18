@file:OptIn(ExperimentalForeignApi::class)

package io.openhue.kmp.syncbox

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSURLAuthenticationMethodServerTrust
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionAuthChallengeUseCredential
import platform.Foundation.credentialForTrust
import platform.Foundation.serverTrust
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateRef
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.SecTrustRef

internal actual fun platformSyncBoxClient(pin: CertificatePin, configure: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(Darwin) {
        engine {
            handleChallenge { _, _, challenge, completionHandler ->
                val space = challenge.protectionSpace
                if (space.authenticationMethod != NSURLAuthenticationMethodServerTrust) {
                    completionHandler(NSURLSessionAuthChallengePerformDefaultHandling.convert(), null)
                    return@handleChallenge
                }
                val trust = space.serverTrust
                val leaf = trust?.let(::serverLeafDer)
                if (pin.accept(leaf?.let(::sha256Hex)) && trust != null) {
                    completionHandler(
                        NSURLSessionAuthChallengeUseCredential.convert(),
                        NSURLCredential.credentialForTrust(trust),
                    )
                } else {
                    completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge.convert(), null)
                }
            }
        }
        configure()
    }

internal actual fun sha256Hex(der: ByteArray): String {
    val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
    digest.usePinned { digestPinned ->
        if (der.isEmpty()) {
            val _ = CC_SHA256(null, 0u, digestPinned.addressOf(0))
        } else {
            der.usePinned { derPinned ->
                val _ = CC_SHA256(derPinned.addressOf(0), der.size.convert(), digestPinned.addressOf(0))
            }
        }
    }
    return digest.joinToString("") { it.toInt().toString(HEX_RADIX).padStart(2, '0') }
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

private fun copyDer(certificate: SecCertificateRef): ByteArray? {
    val data = SecCertificateCopyData(certificate) ?: return null
    try {
        val bytes = CFDataGetBytePtr(data) ?: return null
        return bytes.reinterpret<ByteVar>().readBytes(CFDataGetLength(data).convert())
    } finally {
        CFRelease(data)
    }
}

private const val HEX_RADIX = 16
