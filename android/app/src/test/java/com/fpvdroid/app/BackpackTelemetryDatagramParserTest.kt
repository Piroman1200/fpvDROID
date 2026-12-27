package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackpackTelemetryDatagramParserTest {
    @Test
    fun unwrapsBackpackMspV2AndDecodesCrsf() {
        val crsf = crsfFrame(0x21, "ANGLE".toByteArray() + byteArrayOf(0))
        val datagram = mspFrame(BackpackTelemetryDatagramParser.CRSF_TELEMETRY_FUNCTION, crsf)

        val decoded = BackpackTelemetryDatagramParser.parseDatagram(datagram)

        assertEquals(1, decoded.size)
        assertEquals("ANGLE", decoded.single().fields.single().value)
    }

    @Test
    fun ignoresOtherMspFunctionsAndBadChecksums() {
        val crsf = crsfFrame(0x21, "ACRO".toByteArray())
        val unrelated = mspFrame(0x1234, crsf)
        val corrupt = mspFrame(BackpackTelemetryDatagramParser.CRSF_TELEMETRY_FUNCTION, crsf)
            .also { it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte() }

        assertTrue(BackpackTelemetryDatagramParser.parseDatagram(unrelated).isEmpty())
        assertTrue(BackpackTelemetryDatagramParser.parseDatagram(corrupt).isEmpty())
        val valid = mspFrame(BackpackTelemetryDatagramParser.CRSF_TELEMETRY_FUNCTION, crsf)
        assertEquals("ACRO", BackpackTelemetryDatagramParser.parseDatagram(corrupt + valid)
            .single().fields.single().value)
    }

    @Test
    fun handlesMultipleWrappedFramesInOneDatagram() {
        val first = mspFrame(BackpackTelemetryDatagramParser.CRSF_TELEMETRY_FUNCTION, crsfFrame(0x21, "ANGLE".toByteArray()))
        val second = mspFrame(BackpackTelemetryDatagramParser.CRSF_TELEMETRY_FUNCTION, crsfFrame(0x21, "ACRO".toByteArray()))
        val decoded = BackpackTelemetryDatagramParser.parseDatagram(first + second)

        assertEquals(listOf("ANGLE", "ACRO"), decoded.map { it.fields.single().value })
    }

    @Test
    fun usesTheDvbS2Crc8CheckValue() {
        assertEquals(0xBC, crc8("123456789".toByteArray(), 0, 9))
    }

    private fun mspFrame(function: Int, payload: ByteArray): ByteArray {
        val frame = ByteArray(9 + payload.size)
        frame[0] = '$'.code.toByte()
        frame[1] = 'X'.code.toByte()
        frame[2] = '<'.code.toByte()
        frame[3] = 0
        frame[4] = function.toByte()
        frame[5] = (function shr 8).toByte()
        frame[6] = payload.size.toByte()
        frame[7] = (payload.size shr 8).toByte()
        payload.copyInto(frame, 8)
        frame[frame.lastIndex] = crc8(frame, 3, frame.lastIndex).toByte()
        return frame
    }

    private fun crsfFrame(type: Int, payload: ByteArray): ByteArray {
        val frameLength = payload.size + 2
        val frame = ByteArray(frameLength + 2)
        frame[0] = 0xC8.toByte()
        frame[1] = frameLength.toByte()
        frame[2] = type.toByte()
        payload.copyInto(frame, 3)
        frame[frame.lastIndex] = crc8(frame, 2, frame.lastIndex).toByte()
        return frame
    }

    private fun crc8(data: ByteArray, start: Int, endExclusive: Int): Int {
        var crc = 0
        for (i in start until endExclusive) {
            crc = crc xor (data[i].toInt() and 0xff)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0xD5) and 0xff
                else (crc shl 1) and 0xff
            }
        }
        return crc
    }
}
