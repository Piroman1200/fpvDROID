package com.fpvdroid.app

/**
 * Byte transport contract for a Betaflight MSP link. Implementations own connection setup and I/O;
 * read() must block for no longer than timeoutMs and return null on timeout/closed input.
 */
interface BetaflightMspByteTransport {
    fun write(bytes: ByteArray)
    fun read(timeoutMs: Long): ByteArray?
}

class BetaflightMspCommandException(val command: Int) :
    IllegalStateException("Flight controller rejected MSP command $command.")

/**
 * Synchronous, serialized MSPv1 request/response client.
 *
 * It deliberately does not choose USB, TCP, UDP, or Bluetooth. The caller must supply a real,
 * bidirectional transport to the flight controller; a receive-only telemetry socket is not one.
 */
class BetaflightMspClient(
    private val transport: BetaflightMspByteTransport,
    private val parser: BetaflightMspFrameParser = BetaflightMspFrameParser(),
) {
    private val requestLock = Any()

    /** Returns the response payload, or null when the matching response times out. */
    fun request(command: Int, payload: ByteArray = ByteArray(0), timeoutMs: Long = DEFAULT_TIMEOUT_MS): ByteArray? {
        require(command in 0..255) { "MSPv1 command must fit in one byte." }
        require(payload.size <= MAX_PAYLOAD_BYTES) { "MSPv1 payload must not exceed 255 bytes." }
        require(timeoutMs > 0) { "MSP response timeout must be positive." }

        return synchronized(requestLock) {
            parser.reset()
            transport.write(requestFrame(command, payload))
            val deadline = System.nanoTime() + timeoutMs * NANOS_PER_MILLI
            while (true) {
                val remainingNs = deadline - System.nanoTime()
                if (remainingNs <= 0) return@synchronized null
                val remainingMs = ((remainingNs + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI).coerceAtLeast(1)
                val bytes = transport.read(remainingMs) ?: return@synchronized null
                if (bytes.isEmpty()) continue
                val response = parser.feed(bytes).firstOrNull { it.command == command } ?: continue
                if (response.error) throw BetaflightMspCommandException(command)
                return@synchronized response.payload
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
    }

    private fun requestFrame(command: Int, payload: ByteArray): ByteArray {
        var checksum = payload.size xor command
        payload.forEach { checksum = checksum xor (it.toInt() and 0xff) }
        return byteArrayOf(
            '$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(),
            payload.size.toByte(), command.toByte(),
        ) + payload + byteArrayOf(checksum.toByte())
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 500L
        private const val MAX_PAYLOAD_BYTES = 255
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
