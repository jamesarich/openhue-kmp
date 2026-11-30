package io.openhue.kmp.syncbox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CertificatePinTest {
    // Catches trust on first use not pinning, or pinning a later certificate over the first.
    @Test
    fun firstCertificateIsPinnedAndOthersRefused() {
        val pin = CertificatePin(null)
        assertTrue(pin.accept("AA"))
        assertEquals("aa", pin.fingerprint)
        assertTrue(pin.accept("aa"))
        assertFalse(pin.accept("bb"))
        assertEquals("aa", pin.fingerprint)
        val rejection = pin.takeRejection()
        assertEquals("aa", rejection?.pinned)
        assertEquals("bb", rejection?.presented)
        assertNull(pin.takeRejection())
    }

    // Catches a supplied fingerprint being ignored in favor of whatever the box shows first.
    @Test
    fun suppliedFingerprintIsEnforcedFromTheStart() {
        val pin = CertificatePin("AB12")
        assertFalse(pin.accept("cd34"))
        assertEquals("ab12", pin.fingerprint)
        assertTrue(pin.accept("ab12"))
    }

    // Catches a server with no certificate being trusted by an unpinned client.
    @Test
    fun noCertificateIsNeverAccepted() {
        val pin = CertificatePin(null)
        assertFalse(pin.accept(null))
        assertNull(pin.fingerprint)
    }
}
