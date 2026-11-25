package io.openhue.kmp.entertainment

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class HueStreamEncoderTest {
    private val id = "1a8d99cc-967b-44f2-9202-43f976c0fa6b"

    // Catches a wrong header byte, id offset, channel layout or byte order. Expected bytes follow Signify's EDK
    // ProtocolSerializer: "HueStream", version 2.0, sequence, two reserved, color space 0 (RGB), one reserved, the id,
    // then per channel its id and big-endian 16-bit R, G, B. Channel 0 red and channel 1 blue, at sequence 7.
    @Test
    fun encodesHeaderIdAndChannels() {
        val encoder = HueStreamEncoder(id, intArrayOf(0, 1))
        val rgb = intArrayOf(0xFFFF, 0, 0, 0, 0, 0xFFFF)

        val frame = encoder.encode(7) { rgb[it] }

        val expected =
            byteArrayOf(0x48, 0x75, 0x65, 0x53, 0x74, 0x72, 0x65, 0x61, 0x6D, 0x02, 0x00, 0x07, 0, 0, 0x00, 0) +
                id.encodeToByteArray() +
                bytes(0x00, 0xFF, 0xFF, 0x00, 0x00, 0x00, 0x00) +
                bytes(0x01, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF)
        assertContentEquals(expected, frame)
    }

    // Catches the 20-channel limit of one message going unchecked (20 per message per Hyperion and Q42.HueApi).
    @Test
    fun rejectsMoreThanTwentyChannels() {
        assertFailsWith<IllegalArgumentException> { HueStreamEncoder(id, IntArray(21) { it }) }
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
