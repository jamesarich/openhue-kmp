package io.openhue.kmp.tls

import kotlin.io.encoding.Base64

/** Bridges serve their id in uppercase as the leaf CN while discovery reports it in lowercase. */
internal fun bridgeIdMatches(commonName: String?, bridgeId: String): Boolean =
    commonName != null && commonName.equals(bridgeId, ignoreCase = true)

/**
 * The library's only trust decision: [leafDer] must chain to one of [anchorsPem] under a basic X.509
 * policy (no hostname or subjectAltName check, since bridge leaves carry only a CN), and when
 * [bridgeId] is known its CN must match it.
 */
internal expect fun verifyBridgeChain(leafDer: ByteArray, anchorsPem: List<String>, bridgeId: String?): Boolean

internal fun pemToDer(pem: String): ByteArray {
    val body = pem.substringAfter("-----BEGIN CERTIFICATE-----").substringBefore("-----END CERTIFICATE-----")
    return Base64.Mime.decode(body.trim())
}

/** The leaf's subject CN (a bridge serves its id there), or `null` when the platform cannot parse it. */
internal expect fun leafCommonName(leafDer: ByteArray): String?
