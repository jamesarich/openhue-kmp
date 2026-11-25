package io.openhue.kmp.tls

import io.openhue.kmp.TestData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal expect fun sha256(bytes: ByteArray): ByteArray

/** Parses [der] with the platform's own certificate parser and returns the encoding it holds. */
internal expect fun platformCertificateDer(der: ByteArray): ByteArray

class BridgeTrustTest {
    private val testRoot = listOf(TestData.text("certs/test-root.pem"))
    private val otherRoot = listOf(TestData.text("certs/other-root.pem"))
    private val goodLeaf = TestData.bytes("certs/leaf-good.der")
    private val wrongCnLeaf = TestData.bytes("certs/leaf-wrong-cn.der")
    private val untrustedLeaf = TestData.bytes("certs/leaf-untrusted.der")

    // Catches a case-sensitive id check: bridges serve an uppercase CN while discovery reports the id in lowercase.
    @Test
    fun goodLeafAccepted() {
        assertTrue(verifyBridgeChain(goodLeaf, testRoot, "0017880000abcdef"))
    }

    // Catches a dropped CN check: a leaf from the right CA but for another bridge must not pass.
    @Test
    fun wrongCnRejected() {
        assertFalse(verifyBridgeChain(wrongCnLeaf, testRoot, "0017880000abcdef"))
    }

    // Catches skipped chain evaluation: a self-signed leaf carrying the right CN must not pass.
    @Test
    fun untrustedRejected() {
        assertFalse(verifyBridgeChain(untrustedLeaf, testRoot, "0017880000abcdef"))
    }

    // Catches ignoring the given anchors (system roots, or any parsed root accepted): the leaf chains to test-root only.
    @Test
    fun wrongAnchorRejected() {
        assertFalse(verifyBridgeChain(goodLeaf, otherRoot, "0017880000abcdef"))
    }

    // Catches a null bridge id (not known yet when connecting by IP) skipping the chain check or failing outright.
    @Test
    fun chainOnlyWhenBridgeIdUnknown() {
        assertTrue(verifyBridgeChain(wrongCnLeaf, testRoot, null))
        assertFalse(verifyBridgeChain(untrustedLeaf, testRoot, null))
    }

    // Catches a corrupted or truncated Hue Root CA 01 PEM, or one this platform's certificate parser rejects.
    @Test
    fun hueRootCa01Fingerprint() {
        val der = platformCertificateDer(pemToDer(HueRootCertificates.pem[1]))
        val expected = "D8:B8:94:48:B2:AF:8E:16:76:18:5A:C0:72:19:EE:9D:CB:C8:F0:1C:12:2A:02:6A:2A:4B:7B:5C:FE:03:28:B8"
        assertEquals(expected, sha256(der).joinToString(":") { it.toUByte().toString(16).padStart(2, '0').uppercase() })
    }
}
