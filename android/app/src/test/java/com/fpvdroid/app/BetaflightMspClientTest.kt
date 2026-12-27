package com.fpvdroid.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BetaflightMspClientTest {
    private class FakeTransport(vararg incoming: ByteArray) : BetaflightMspByteTransport {
        val writes = mutableListOf<ByteArray>()
        private val reads = ArrayDeque(incoming.toList())
        override fun write(bytes: ByteArray) { writes += bytes }
        override fun read(timeoutMs: Long): ByteArray? = if (reads.isEmpty()) null else reads.removeFirst()
    }

    private fun response(command: Int, payload: ByteArray, error: Boolean = false): ByteArray {
        var checksum = payload.size xor command
        payload.forEach { checksum = checksum xor (it.toInt() and 0xff) }
        return byteArrayOf(
            '$'.code.toByte(), 'M'.code.toByte(), (if (error) '!' else '>').code.toByte(),
            payload.size.toByte(), command.toByte(),
        ) + payload + byteArrayOf(checksum.toByte())
    }

    @Test
    fun sendsMspV1RequestAndReturnsMatchingPayload() {
        val payload = byteArrayOf(1, 0x80.toByte(), 3)
        val transport = FakeTransport(response(88, payload))
        val client = BetaflightMspClient(transport)

        assertArrayEquals(payload, client.request(88))
        assertArrayEquals(byteArrayOf('$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(), 0, 88, 88),
            transport.writes.single())
    }

    @Test
    fun sendsRequestPayloadAndItsChecksum() {
        val transport = FakeTransport(response(137, byteArrayOf(1)))
        val client = BetaflightMspClient(transport)
        client.request(137, byteArrayOf(1))

        assertArrayEquals(
            byteArrayOf('$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(), 1, 137.toByte(), 1, 137.toByte()),
            transport.writes.single(),
        )
    }

    @Test
    fun ignoresResponsesForOtherCommands() {
        val expected = byteArrayOf(4, 5)
        val transport = FakeTransport(response(1, byteArrayOf(9)), response(88, expected))
        assertArrayEquals(expected, BetaflightMspClient(transport).request(88))
    }

    @Test
    fun throwsForMspErrorResponse() {
        val transport = FakeTransport(response(88, byteArrayOf(), error = true))
        assertThrows(BetaflightMspCommandException::class.java) {
            BetaflightMspClient(transport).request(88)
        }
    }

    @Test
    fun returnsNullWhenResponseTimesOut() {
        val transport = FakeTransport()
        assertNull(BetaflightMspClient(transport).request(88, timeoutMs = 1))
    }

    @Test
    fun rejectsInvalidCommandPayloadAndTimeout() {
        val client = BetaflightMspClient(FakeTransport())
        assertThrows(IllegalArgumentException::class.java) { client.request(256) }
        assertThrows(IllegalArgumentException::class.java) { client.request(88, ByteArray(256)) }
        assertThrows(IllegalArgumentException::class.java) { client.request(88, timeoutMs = 0) }
    }
}
