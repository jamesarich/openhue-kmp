@file:OptIn(DelicateCryptographyApi::class)

package io.openhue.kmp.entertainment

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.operations.IvAuthenticatedCipher
import dev.whyoleg.cryptography.random.CryptographyRandom

// The primitives come from cryptography-kotlin (JDK, CryptoKit); only the DTLS framing around them is ours.
private val provider get() = CryptographyProvider.Default

internal fun sha256(data: ByteArray): ByteArray = provider.get(SHA256).hasher().hashBlocking(data)

internal fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
    provider.get(HMAC).keyDecoder(SHA256).decodeFromByteArrayBlocking(HMAC.Key.Format.RAW, key)
        .signatureGenerator().generateSignatureBlocking(data)

internal fun secureRandom(size: Int): ByteArray = CryptographyRandom.nextBytes(size)

/** The TLS 1.2 PRF with SHA-256 (RFC 5246 section 5): `P_SHA256(secret, label + seed)` cut to [length] bytes. */
internal fun prf(secret: ByteArray, label: String, seed: ByteArray, length: Int): ByteArray {
    val labelSeed = label.encodeToByteArray() + seed
    val out = ByteArray(length)
    var a = labelSeed
    var filled = 0
    while (filled < length) {
        a = hmacSha256(secret, a)
        val block = hmacSha256(secret, a + labelSeed)
        block.copyInto(out, filled, 0, minOf(block.size, length - filled))
        filled += block.size
    }
    return out
}

/** Constant-time equality, for the Finished `verify_data`. */
internal fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

/**
 * AES-128-GCM record protection as TLS uses it (RFC 5288): a 4-byte implicit salt from the key block plus an 8-byte
 * explicit nonce carried in each record, a 16-byte tag, and the record's sequence, type, version and length as AAD.
 */
internal class RecordCipher(key: ByteArray, private val salt: ByteArray) {
    private val cipher: IvAuthenticatedCipher =
        provider.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher()

    /** The record fragment for [plaintext]: the explicit nonce (here the record's own [sequence]), ciphertext, tag. */
    fun seal(sequence: ByteArray, type: Int, plaintext: ByteArray): ByteArray =
        sequence + cipher.encryptWithIvBlocking(salt + sequence, plaintext, aad(sequence, type, plaintext.size))

    /** The plaintext of [fragment], or `null` when it does not authenticate. */
    fun open(sequence: ByteArray, type: Int, fragment: ByteArray): ByteArray? {
        if (fragment.size < EXPLICIT_NONCE + TAG) return null
        val nonce = salt + fragment.copyOfRange(0, EXPLICIT_NONCE)
        val sealed = fragment.copyOfRange(EXPLICIT_NONCE, fragment.size)
        return try {
            cipher.decryptWithIvBlocking(nonce, sealed, aad(sequence, type, sealed.size - TAG))
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") _: Exception) {
            null // Providers differ in the exception they throw for a bad tag; a forged record is simply dropped.
        }
    }

    @Suppress("MagicNumber") // Big-endian u16 length.
    private fun aad(sequence: ByteArray, type: Int, length: Int) =
        sequence + byteArrayOf(type.toByte(), DTLS12_MAJOR, DTLS12_MINOR, (length ushr 8).toByte(), length.toByte())

    private companion object {
        const val EXPLICIT_NONCE = 8
        const val TAG = 16
    }
}
