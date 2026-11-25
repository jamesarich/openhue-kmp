package io.openhue.kmp.tls

import java.security.GeneralSecurityException
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.X509TrustManager

internal actual fun verifyBridgeChain(leafDer: ByteArray, anchorsPem: List<String>, bridgeId: String?): Boolean {
    val leaf = try {
        val factory = CertificateFactory.getInstance("X.509")
        val leaf = factory.generateCertificate(leafDer.inputStream()) as X509Certificate
        val anchors = anchorsPem.mapTo(HashSet()) { TrustAnchor(parseCertificate(pemToDer(it)), null) }
        val params = PKIXParameters(anchors).apply { isRevocationEnabled = false }
        CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(listOf(leaf)), params)
        leaf
    } catch (_: GeneralSecurityException) {
        return false
    }
    return bridgeId == null || bridgeIdMatches(commonName(leaf), bridgeId)
}

/**
 * Accepts a server whose leaf chains to [anchorsPem]; the bridge id is checked by [bridgeHostnameVerifier]. Each
 * refused leaf (`null` when the server sent none) goes to [onReject] before the handshake fails.
 */
internal fun bridgeTrustManager(anchorsPem: List<String>, onReject: (ByteArray?) -> Unit = {}): X509TrustManager {
    val accepted = anchorsPem.map { parseCertificate(pemToDer(it)) }.toTypedArray()
    return object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
            throw CertificateException("client certificates are not trusted")

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull()
            if (leaf == null) {
                onReject(null)
                throw CertificateException("no server certificate")
            }
            if (!verifyBridgeChain(leaf.encoded, anchorsPem, null)) {
                onReject(leaf.encoded)
                throw CertificateException("server certificate does not chain to a trusted Hue root")
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = accepted.copyOf()
    }
}

/** Accepts the session when its leaf passes [verifyBridgeChain] for the current [bridgeId]; the IP is ignored. */
internal fun bridgeHostnameVerifier(
    anchorsPem: List<String> = HueRootCertificates.pem,
    bridgeId: () -> String?,
): HostnameVerifier = leafHostnameVerifier { it != null && verifyBridgeChain(it, anchorsPem, bridgeId()) }

/** Accepts the session when [acceptLeaf] accepts its leaf's DER, `null` when it has none; the IP is ignored. */
internal fun leafHostnameVerifier(acceptLeaf: (ByteArray?) -> Boolean): HostnameVerifier =
    HostnameVerifier { _, session ->
        val leaf = try {
            session.peerCertificates.firstOrNull() as? X509Certificate
        } catch (_: javax.net.ssl.SSLPeerUnverifiedException) {
            null
        }
        acceptLeaf(leaf?.encoded)
    }

internal actual fun leafCommonName(leafDer: ByteArray): String? = try {
    commonName(parseCertificate(leafDer))
} catch (_: CertificateException) {
    null
}

private fun parseCertificate(der: ByteArray): X509Certificate =
    CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

// The last CN in the subject's DER, read directly: Android has no javax.naming to parse a DN string.
private fun commonName(cert: X509Certificate): String? = try {
    val der = cert.subjectX500Principal.encoded
    var cn: String? = null
    for (rdn in der.tlv(0).children(der)) {
        for (ava in rdn.children(der)) {
            val (oid, value) = ava.children(der).takeIf { it.size == 2 } ?: continue
            if (oid.tag == TAG_OID && der.copyOfRange(oid.start, oid.end).contentEquals(COMMON_NAME_OID)) {
                cn = value.string(der)
            }
        }
    }
    cn
} catch (_: IllegalArgumentException) {
    null
}

private val COMMON_NAME_OID = byteArrayOf(0x55, 0x04, 0x03)

private const val TAG_OID = 0x06
private const val TAG_UTF8_STRING = 0x0c
private const val TAG_PRINTABLE_STRING = 0x13
private const val TAG_TELETEX_STRING = 0x14
private const val TAG_IA5_STRING = 0x16
private const val TAG_BMP_STRING = 0x1e
private const val LONG_FORM_LENGTH = 0x80
private const val BYTE_MASK = 0xff

private class Tlv(val tag: Int, val start: Int, val end: Int)

/** Reads the TLV at [at]; malformed or truncated input throws [IllegalArgumentException]. */
private fun ByteArray.tlv(at: Int): Tlv {
    var p = at + 1
    var length = byteAt(p++)
    if (length and LONG_FORM_LENGTH != 0) {
        val n = length and LONG_FORM_LENGTH.inv()
        require(n in 1..3) { "unsupported DER length" }
        length = 0
        repeat(n) { length = (length shl Byte.SIZE_BITS) or byteAt(p++) }
    }
    require(p + length <= size) { "truncated DER" }
    return Tlv(byteAt(at), p, p + length)
}

private fun ByteArray.byteAt(index: Int): Int {
    require(index in indices) { "truncated DER" }
    return this[index].toInt() and BYTE_MASK
}

private fun Tlv.children(der: ByteArray): List<Tlv> = buildList {
    var p = start
    while (p < end) add(der.tlv(p).also { p = it.end })
}

private fun Tlv.string(der: ByteArray): String? {
    val bytes = der.copyOfRange(start, end)
    return when (tag) {
        TAG_UTF8_STRING, TAG_PRINTABLE_STRING, TAG_IA5_STRING -> bytes.decodeToString()
        TAG_TELETEX_STRING -> String(bytes, Charsets.ISO_8859_1) // as most decoders treat it
        TAG_BMP_STRING -> String(bytes, Charsets.UTF_16BE)
        else -> null
    }
}
