package com.fpvdroid.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BetaflightMspFrameParserTest {
    private fun response(command: Int, payload: ByteArray, error: Boolean = false): ByteArray {
        var checksum = payload.size xor command
        payload.forEach { checksum = checksum xor (it.toInt() and 0xff) }
        return byteArrayOf(
            '$'.code.toByte(), 'M'.code.toByte(), (if (error) '!' else '>').code.toByte(),
            payload.size.toByte(), command.toByte(),
        ) + payload + byteArrayOf(checksum.toByte())
    }

    @Test
    fun parsesACompleteResponse() {
        val parser = BetaflightMspFrameParser()
        val payload = byteArrayOf(1, 2, 0xff.toByte())
        val frames = parser.feed(response(88, payload))

        assertEquals(1, frames.size)
        assertEquals(88, frames.single().command)
        assertArrayEquals(payload, frames.single().payload)
        assertTrue(!frames.single().error)
    }

    @Test
    fun buffersFragmentedHeaderAndPayloadAcrossReads() {
        val parser = BetaflightMspFrameParser()
        val frame = response(137, byteArrayOf(2, 3, 4, 5))
        assertTrue(parser.feed(frame.copyOfRange(0, 2)).isEmpty())
        assertTrue(parser.feed(frame.copyOfRange(2, 6)).isEmpty())
        val parsed = parser.feed(frame.copyOfRange(6, frame.size))

        assertEquals(1, parsed.size)
        assertEquals(137, parsed.single().command)
        assertArrayEquals(byteArrayOf(2, 3, 4, 5), parsed.single().payload)
    }

    @Test
    fun parsesSeveralFramesFromOneRead() {
        val parser = BetaflightMspFrameParser()
        val first = response(88, byteArrayOf(1))
        val second = response(137, byteArrayOf(2, 3))
        val frames = parser.feed(first + second)

        assertEquals(listOf(88, 137), frames.map { it.command })
    }

    @Test
    fun marksMspErrorResponses() {
        val parser = BetaflightMspFrameParser()
        val frame = parser.feed(response(88, byteArrayOf(1), error = true)).single()

        assertTrue(frame.error)
        assertEquals(88, frame.command)
    }

    @Test
    fun ignoresHostRequestsAndRecoversToFollowingResponse() {
        val parser = BetaflightMspFrameParser()
        val hostRequest = byteArrayOf('$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(), 0, 88, 88)
        val valid = response(88, byteArrayOf(7))
        val frames = parser.feed(byteArrayOf(0x55) + hostRequest + byteArrayOf(0x12) + valid)

        assertEquals(1, frames.size)
        assertEquals(88, frames.single().command)
        assertArrayEquals(byteArrayOf(7), frames.single().payload)
    }

    @Test
    fun badChecksumDoesNotHideNextValidFrame() {
        val parser = BetaflightMspFrameParser()
        val corrupt = response(88, byteArrayOf(1, 2)).also { it[it.lastIndex] = 0 }
        val valid = response(137, byteArrayOf(3))
        val frames = parser.feed(corrupt + valid)

        assertEquals(1, frames.size)
        assertEquals(137, frames.single().command)
    }

    @Test
    fun retainsTrailingDollarForSplitHeader() {
        val parser = BetaflightMspFrameParser()
        assertTrue(parser.feed(byteArrayOf(0x01, '$'.code.toByte())).isEmpty())
        val parsed = parser.feed(response(88, byteArrayOf(9)).copyOfRange(1, response(88, byteArrayOf(9)).size))

        assertEquals(1, parsed.size)
        assertEquals(88, parsed.single().command)
    }

    @Test
    fun resetDiscardsPartialFrame() {
        val parser = BetaflightMspFrameParser()
        val frame = response(88, byteArrayOf(1, 2))
        parser.feed(frame.copyOfRange(0, 4))
        parser.reset()

        assertTrue(parser.feed(frame.copyOfRange(4, frame.size)).isEmpty())
    }
}
