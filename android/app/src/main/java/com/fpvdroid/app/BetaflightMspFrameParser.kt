package com.fpvdroid.app

/**
 * Incremental MSPv1 response decoder.
 *
 * Feed arbitrary USB/serial/Wi-Fi read chunks; a frame may span reads and one read may contain
 * several frames. Only FC response directions ('>' and '!') are emitted. Host requests ('<')
 * and unrelated bytes are discarded. The parser is bounded and recovers after malformed frames.
 */
data class BetaflightMspFrame(
    val command: Int,
    val payload: ByteArray,
    /** true for an MSP error response ('$M!'), false for a normal response ('$M>'). */
    val error: Boolean,
)

class BetaflightMspFrameParser(
    private val maxBufferedBytes: Int = MAX_BUFFERED_BYTES,
) {
    private var buffered = ByteArray(0)

    init {
        require(maxBufferedBytes >= MAX_FRAME_BYTES) { "MSP parser buffer must fit one maximum-size frame." }
    }

    @Synchronized
    fun reset() {
        buffered = ByteArray(0)
    }

    @Synchronized
    fun feed(bytes: ByteArray): List<BetaflightMspFrame> {
        if (bytes.isEmpty()) return emptyList()
        appendBounded(bytes)
        val frames = ArrayList<BetaflightMspFrame>()
        while (buffered.size >= HEADER_SIZE) {
            val start = findHeader()
            if (start < 0) {
                // Keep a trailing '$' because the next read may begin with 'M'.
                val keepDollar = buffered.lastOrNull() == DOLLAR
                buffered = if (keepDollar) byteArrayOf(DOLLAR) else ByteArray(0)
                break
            }
            if (start > 0) discard(start)
            if (buffered.size < HEADER_SIZE) break

            val direction = buffered[2]
            if (direction != RESPONSE && direction != ERROR) {
                discard(1)
                continue
            }
            val payloadLength = buffered[3].toInt() and 0xff
            val frameLength = HEADER_SIZE + payloadLength + CHECKSUM_SIZE
            if (buffered.size < frameLength) break

            val command = buffered[4].toInt() and 0xff
            var checksum = payloadLength xor command
            for (i in 0 until payloadLength) checksum = checksum xor (buffered[HEADER_SIZE + i].toInt() and 0xff)
            val receivedChecksum = buffered[frameLength - 1].toInt() and 0xff
            if (checksum != receivedChecksum) {
                // Drop only the first byte; a valid frame may begin inside corrupt input.
                discard(1)
                continue
            }

            frames += BetaflightMspFrame(
                command = command,
                payload = buffered.copyOfRange(HEADER_SIZE, HEADER_SIZE + payloadLength),
                error = direction == ERROR,
            )
            discard(frameLength)
        }
        return frames
    }

    private fun appendBounded(bytes: ByteArray) {
        if (bytes.size >= maxBufferedBytes) {
            buffered = bytes.copyOfRange(bytes.size - maxBufferedBytes, bytes.size)
            return
        }
        val excess = buffered.size + bytes.size - maxBufferedBytes
        if (excess > 0) discard(excess)
        buffered += bytes
    }

    private fun findHeader(): Int {
        for (i in 0 until buffered.size - 1) {
            if (buffered[i] == DOLLAR && buffered[i + 1] == M) return i
        }
        return -1
    }

    private fun discard(count: Int) {
        buffered = if (count >= buffered.size) ByteArray(0) else buffered.copyOfRange(count, buffered.size)
    }

    companion object {
        private const val HEADER_SIZE = 5
        private const val CHECKSUM_SIZE = 1
        private const val MAX_FRAME_BYTES = HEADER_SIZE + 255 + CHECKSUM_SIZE
        private const val MAX_BUFFERED_BYTES = MAX_FRAME_BYTES * 2
        private val DOLLAR = '$'.code.toByte()
        private val M = 'M'.code.toByte()
        private val RESPONSE = '>'.code.toByte()
        private val ERROR = '!'.code.toByte()
    }
}
