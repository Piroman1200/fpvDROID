package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class CrsfTelemetryParserTest {
    @Test
    fun decodesGpsPositionAndFields() {
        val payload = byteArrayOf(
            0x07, 0x5B, 0xCD.toByte(), 0x10, // 12.3456784 degrees latitude
            0x08, 0x58, 0x3B, 0x00, // 14.0000000 degrees longitude
            0x00, 0xFA.toByte(), // 25.0 km/h
            0x30, 0x39, // 123.45 degrees
            0x04, 0xB0.toByte(), // 200 m altitude (raw + 1000)
            0x0C,
        )
        val sample = CrsfTelemetryParser.parseDatagram(frame(0x02, payload)).single()
        val position = sample.dronePosition!!
        assertEquals(12.3456784, position.latitude, 0.0000001)
        assertEquals(14.0000000, position.longitude, 0.0000001)
        assertEquals(200.0, position.altitudeMeters!!, 0.01)
        assertEquals("25.0", sample.fields.first { it.id == "gps.speed" }.value)
        assertEquals("12", sample.fields.first { it.id == "gps.satellites" }.value)
    }

    @Test
    fun decodesBatteryAndFlightMode() {
        val battery = frame(0x08, byteArrayOf(0x00, 0xA0.toByte(), 0x00, 0x32, 0x00, 0x27, 0x10, 0x55))
        val mode = frame(0x21, "ANGLE".toByteArray() + byteArrayOf(0))
        val samples = CrsfTelemetryParser.parseDatagram(battery + mode)
        assertEquals(2, samples.size)
        assertEquals("16.0", samples[0].fields.first { it.id == "battery.voltage" }.value)
        assertEquals("5.0", samples[0].fields.first { it.id == "battery.current" }.value)
        assertEquals("ANGLE", samples[1].fields.single().value)
    }

    @Test
    fun decodesVarioBarometerAndAirspeed() {
        val vario = frame(0x07, byteArrayOf(0x00, 0xFA.toByte())) // +250 cm/s
        val packedBarometer = frame(0x09, byteArrayOf(0x80.toByte(), 0x64, 0x20))
        val barometer = frame(0x09, byteArrayOf(0x80.toByte(), 0x64, 0xFF.toByte(), 0x83.toByte()))
        val altitudeOnlyBarometer = frame(0x09, byteArrayOf(0x04, 0xB0.toByte()))
        val airspeed = frame(0x0A, byteArrayOf(0x00, 0x7B))
        val samples = CrsfTelemetryParser.parseDatagram(vario + packedBarometer + barometer + altitudeOnlyBarometer + airspeed)

        assertEquals(5, samples.size)
        assertEquals("2.50", samples[0].fields.single().value)
        assertEquals("100.0", samples[1].fields.first { it.id == "barometer.altitude" }.value)
        assertEquals("1.30", samples[1].fields.first { it.id == "barometer.vertical_speed" }.value)
        assertEquals("100.0", samples[2].fields.first { it.id == "barometer.altitude" }.value)
        assertEquals("-1.25", samples[2].fields.first { it.id == "barometer.vertical_speed" }.value)
        assertEquals("200.0", samples[3].fields.single().value)
        assertEquals("12.3", samples[4].fields.single().value)
    }

    @Test
    fun decodesRpmTemperatureAndCellVoltageFrames() {
        val rpm = frame(0x0C, byteArrayOf(0, 0x00, 0x27, 0x10, 0xFF.toByte(), 0xFF.toByte(), 0x9C.toByte()))
        val temperature = frame(0x0D, byteArrayOf(0, 0x00, 0xFA.toByte(), 0xFF.toByte(), 0xCE.toByte()))
        val cells = frame(0x0E, byteArrayOf(0, 0x0F, 0x0A, 0x0E, 0xA6.toByte()))
        val samples = CrsfTelemetryParser.parseDatagram(rpm + temperature + cells)

        assertEquals(3, samples.size)
        assertEquals("10000", samples[0].fields.first { it.id == "rpm.source0.motor1" }.value)
        assertEquals("-100", samples[0].fields.first { it.id == "rpm.source0.motor2" }.value)
        assertEquals("25.0", samples[1].fields.first { it.id == "temperature.source0.sensor1" }.value)
        assertEquals("-5.0", samples[1].fields.first { it.id == "temperature.source0.sensor2" }.value)
        assertEquals("3.850", samples[2].fields.first { it.id == "battery.source0.cell1" }.value)
        assertEquals("3.750", samples[2].fields.first { it.id == "battery.source0.cell2" }.value)
    }

    @Test
    fun rejectsMalformedVariableLengthAndTruncatedSensorFrames() {
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x07, byteArrayOf(0))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x07, byteArrayOf(0, 1, 2))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x09, byteArrayOf(0))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x09, byteArrayOf(0, 1, 2, 3, 4))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x0C, byteArrayOf(0, 1, 2, 3, 4))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x0D, byteArrayOf(0, 1, 2))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x0E, byteArrayOf(0, 1, 2))).isEmpty())
    }


    @Test
    fun decodesSignedLinkRssiAndOptionalElrsSecondDownlinkAntenna() {
        val link = frame(0x14, byteArrayOf(
            60, 70, 95, 0xF6.toByte(), 1, 2, 3, 80, 90, 0xF8.toByte(), 77,
        ))
        val fields = CrsfTelemetryParser.parseDatagram(link).single().fields
        assertEquals("-60", fields.first { it.id == "link.uplink_rssi1" }.value)
        assertEquals("-70", fields.first { it.id == "link.uplink_rssi2" }.value)
        assertEquals("-80", fields.first { it.id == "link.downlink_rssi" }.value)
        assertEquals("-77", fields.first { it.id == "link.downlink_rssi2" }.value)
        assertEquals("-10", fields.first { it.id == "link.uplink_snr" }.value)
        assertEquals("-8", fields.first { it.id == "link.downlink_snr" }.value)
    }

    @Test
    fun skipsCorruptFramesAndResynchronizes() {
        val bad = frame(0x21, "BAD".toByteArray()).also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        val good = frame(0x21, "ACRO".toByteArray())
        val samples = CrsfTelemetryParser.parseDatagram(bad + good)
        assertEquals(1, samples.size)
        assertEquals("ACRO", samples.single().fields.single().value)
    }

    @Test
    fun ignoresUnknownAndTruncatedFrames() {
        assertTrue(CrsfTelemetryParser.parseDatagram(frame(0x99, byteArrayOf(1, 2, 3))).isEmpty())
        assertTrue(CrsfTelemetryParser.parseDatagram(byteArrayOf(0xC8.toByte(), 0x0A, 0x02, 0x01)).isEmpty())
    }

    private fun frame(type: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        val bytes = ByteArray(length + 2)
        bytes[0] = 0xC8.toByte()
        bytes[1] = length.toByte()
        bytes[2] = type.toByte()
        payload.copyInto(bytes, 3)
        bytes[bytes.lastIndex] = crc8(bytes, 2, bytes.lastIndex).toByte()
        return bytes
    }

    private fun crc8(data: ByteArray, start: Int, endExclusive: Int): Int {
        var crc = 0
        for (i in start until endExclusive) {
            crc = crc xor (data[i].toInt() and 0xff)
            repeat(8) { crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0xD5) and 0xff else (crc shl 1) and 0xff }
        }
        return crc
    }
}
