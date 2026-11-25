package io.openhue.kmp.entertainment

/** The most channels one HueStream message may carry. */
internal const val MAX_CHANNELS = 20

private const val HEADER_SIZE = 16
private const val ID_SIZE = 36
private const val CHANNEL_SIZE = 7
private val PROTOCOL = "HueStream".encodeToByteArray()
private const val VERSION_OFFSET = 9
private const val PROTOCOL_VERSION_MAJOR: Byte = 2
private const val SEQUENCE_OFFSET = 11
private const val BITS_PER_BYTE = 8

/**
 * Writes HueStream v2 RGB messages for one entertainment configuration into a reused buffer: a 16-byte header
 * (`HueStream`, version 2.0, sequence, color space 0 = RGB), the 36-character configuration id, then per channel its
 * id and three big-endian 16-bit components.
 */
internal class HueStreamEncoder(configurationId: String, private val channelIds: IntArray) {
    init {
        require(configurationId.length == ID_SIZE) { "configuration id must be a 36-character UUID" }
        require(channelIds.size <= MAX_CHANNELS) { "a HueStream message carries at most $MAX_CHANNELS channels" }
        require(channelIds.all { it in 0..0xFF }) { "channel ids must fit in one byte" }
    }

    val buffer = ByteArray(HEADER_SIZE + ID_SIZE + CHANNEL_SIZE * channelIds.size).also { buffer ->
        PROTOCOL.copyInto(buffer)
        buffer[VERSION_OFFSET] = PROTOCOL_VERSION_MAJOR
        configurationId.encodeToByteArray().copyInto(buffer, HEADER_SIZE)
        channelIds.forEachIndexed { i, id -> buffer[HEADER_SIZE + ID_SIZE + CHANNEL_SIZE * i] = id.toByte() }
    }

    /** Fills [buffer] with [sequence] and [rgb16] (three 0..65535 components per channel, in channel order). */
    fun encode(sequence: Int, rgb16: (Int) -> Int): ByteArray {
        buffer[SEQUENCE_OFFSET] = sequence.toByte()
        for (i in channelIds.indices) {
            var offset = HEADER_SIZE + ID_SIZE + CHANNEL_SIZE * i + 1
            for (component in 0 until 3) {
                val value = rgb16(i * 3 + component)
                buffer[offset++] = (value ushr BITS_PER_BYTE).toByte()
                buffer[offset++] = value.toByte()
            }
        }
        return buffer
    }
}
