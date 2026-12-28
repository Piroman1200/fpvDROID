package com.fpvdroid.app

import java.util.Locale
import kotlin.math.exp

/** One decoded CRSF telemetry parameter. The identifier remains stable across packets. */
data class CrsfField(val id: String, val name: String, val value: String, val unit: String = "")

/** A normalized sample from one CRSF telemetry datagram. GPS is kept separately for radar consumers. */
data class CrsfTelemetrySample(val fields: List<CrsfField>, val dronePosition: RadarGeoPoint?)

/**
 * Decoder for CRSF frames carried by the ExpressLRS Backpack UDP telemetry stream.
 * Frame layout: address, length, type, payload, CRC8-DVB-S2. CRC covers type + payload.
 * The UDP adapter feeds each datagram to [parseDatagram]; this class owns no sockets or Android lifecycle.
 */
object CrsfTelemetryParser {
    private const val TYPE_GPS = 0x02
    private const val TYPE_VARIO = 0x07
    private const val TYPE_BATTERY = 0x08
    private const val TYPE_BARO_ALTITUDE = 0x09
    private const val TYPE_AIRSPEED = 0x0A
    private const val TYPE_RPM = 0x0C
    private const val TYPE_TEMPERATURE = 0x0D
    private const val TYPE_CELLS = 0x0E
    private const val TYPE_LINK_STATISTICS = 0x14
    private const val TYPE_ATTITUDE = 0x1E
    private const val TYPE_FLIGHT_MODE = 0x21

    /** Decodes all complete, CRC-valid CRSF frames found in a UDP datagram. */
    fun parseDatagram(data: ByteArray, length: Int = data.size): List<CrsfTelemetrySample> {
        if (length !in 0..data.size) return emptyList()
        val samples = ArrayList<CrsfTelemetrySample>()
        var offset = 0
        while (offset + 2 <= length) {
            val frameLength = data[offset + 1].toInt() and 0xff
            if (frameLength !in 2..62) {
                offset++
                continue
            }
            val totalLength = frameLength + 2
            if (offset + totalLength > length) {
                // A false length candidate inside corrupt payload must not hide a later complete frame.
                offset++
                continue
            }
            val crcIndex = offset + totalLength - 1
            if (crc8(data, offset + 2, crcIndex) == (data[crcIndex].toInt() and 0xff)) {
                decodeFrame(data, offset, totalLength)?.let(samples::add)
                offset += totalLength
            } else {
                // A corrupt frame must not hide a valid frame that follows it in the same datagram.
                offset++
            }
        }
        return samples
    }

    private fun decodeFrame(data: ByteArray, offset: Int, totalLength: Int): CrsfTelemetrySample? {
        val type = data[offset + 2].toInt() and 0xff
        val payload = offset + 3
        val payloadLength = totalLength - 4
        val fields = ArrayList<CrsfField>()
        var position: RadarGeoPoint? = null

        when (type) {
            TYPE_VARIO -> {
                // VARIO is a standalone signed cm/s value; it does not carry altitude.
                if (payloadLength != 2) return null
                val verticalSpeed = int16(data, payload) / 100.0
                fields += CrsfField("vario.vertical_speed", "Vertical speed", format(verticalSpeed, 2), "m/s")
            }
            TYPE_GPS -> {
                if (payloadLength < 15) return null
                val latitude = int32(data, payload) / 10_000_000.0
                val longitude = int32(data, payload + 4) / 10_000_000.0
                val speedKmh = uint16(data, payload + 8) / 10.0
                val headingDegrees = uint16(data, payload + 10) / 100.0
                val altitudeMeters = uint16(data, payload + 12) - 1000.0
                val satellites = data[payload + 14].toInt() and 0xff
                if (latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
                    latitude.isFinite() && longitude.isFinite()
                ) position = RadarGeoPoint(latitude, longitude, altitudeMeters)
                fields += CrsfField("gps.latitude", "Latitude", format(latitude, 7), "°")
                fields += CrsfField("gps.longitude", "Longitude", format(longitude, 7), "°")
                fields += CrsfField("gps.speed", "Ground speed", format(speedKmh, 1), "km/h")
                fields += CrsfField("gps.heading", "GPS heading", format(headingDegrees, 1), "°")
                fields += CrsfField("gps.altitude", "GPS altitude", format(altitudeMeters, 1), "m")
                fields += CrsfField("gps.satellites", "GPS satellites", satellites.toString())
            }
            TYPE_BARO_ALTITUDE -> {
                // Altitude-only (2 B), packed altitude + vertical speed (3 B), and int16 speed (4 B).
                if (payloadLength !in 2..4) return null
                val altitudeMeters = decodeCrsfAltitude(uint16(data, payload))
                fields += CrsfField("barometer.altitude", "Barometric altitude", format(altitudeMeters, 1), "m")
                if (payloadLength == 3 || payloadLength == 4) {
                    val verticalSpeed = if (payloadLength == 3) {
                        // Betaflight packs signed m/s logarithmically into one byte (Kl=100, Kr=0.026).
                        val packed = data[payload + 2].toInt()
                        val sign = if (packed < 0) -1.0 else 1.0
                        sign * (exp(BARO_VARIO_KR * kotlin.math.abs(packed)) - 1.0)
                    } else {
                        int16(data, payload + 2) / 100.0
                    }
                    fields += CrsfField("barometer.vertical_speed", "Barometric vertical speed", format(verticalSpeed, 2), "m/s")
                }
            }
            TYPE_AIRSPEED -> {
                if (payloadLength != 2) return null
                val speedKmh = uint16(data, payload) / 10.0
                fields += CrsfField("airspeed", "Airspeed", format(speedKmh, 1), "km/h")
            }
            TYPE_BATTERY -> {
                if (payloadLength != 8) return null
                val voltage = uint16(data, payload) / 10.0
                val current = uint16(data, payload + 2) / 10.0
                val capacity = uint24(data, payload + 4)
                val remaining = data[payload + 7].toInt() and 0xff
                fields += CrsfField("battery.voltage", "Battery voltage", format(voltage, 1), "V")
                fields += CrsfField("battery.current", "Battery current", format(current, 1), "A")
                fields += CrsfField("battery.capacity", "Consumed capacity", capacity.toString(), "mAh")
                fields += CrsfField("battery.remaining", "Battery remaining", remaining.toString(), "%")
            }
            TYPE_RPM -> {
                if (payloadLength < 4 || (payloadLength - 1) % 3 != 0 || (payloadLength - 1) / 3 > 19) return null
                val source = data[payload].toInt() and 0xff
                val count = (payloadLength - 1) / 3
                for (motor in 0 until count) {
                    val rpm = int24(data, payload + 1 + motor * 3)
                    fields += CrsfField(
                        "rpm.source$source.motor${motor + 1}",
                        "RPM source $source motor ${motor + 1}",
                        rpm.toString(),
                        "rpm",
                    )
                }
            }
            TYPE_TEMPERATURE -> {
                if (payloadLength < 3 || (payloadLength - 1) % 2 != 0 || (payloadLength - 1) / 2 > 20) return null
                val source = data[payload].toInt() and 0xff
                val count = (payloadLength - 1) / 2
                for (sensor in 0 until count) {
                    val temperature = int16(data, payload + 1 + sensor * 2) / 10.0
                    fields += CrsfField(
                        "temperature.source$source.sensor${sensor + 1}",
                        "Temperature source $source sensor ${sensor + 1}",
                        format(temperature, 1),
                        "°C",
                    )
                }
            }
            TYPE_CELLS -> {
                if (payloadLength < 3 || (payloadLength - 1) % 2 != 0 || (payloadLength - 1) / 2 > 29) return null
                val source = data[payload].toInt() and 0xff
                val count = (payloadLength - 1) / 2
                for (cell in 0 until count) {
                    val voltage = uint16(data, payload + 1 + cell * 2) / 1000.0
                    fields += CrsfField(
                        "battery.source$source.cell${cell + 1}",
                        "Battery source $source cell ${cell + 1}",
                        format(voltage, 3),
                        "V",
                    )
                }
            }
            TYPE_LINK_STATISTICS -> {
                if (payloadLength < 10) return null
                fields += CrsfField("link.uplink_rssi1", "Uplink RSSI 1", (-(data[payload].toInt() and 0xff)).toString(), "dBm")
                fields += CrsfField("link.uplink_rssi2", "Uplink RSSI 2", (-(data[payload + 1].toInt() and 0xff)).toString(), "dBm")
                fields += CrsfField("link.uplink_quality", "Uplink link quality", (data[payload + 2].toInt() and 0xff).toString(), "%")
                fields += CrsfField("link.uplink_snr", "Uplink SNR", data[payload + 3].toString(), "dB")
                fields += CrsfField("link.active_antenna", "Active antenna", (data[payload + 4].toInt() and 0xff).toString())
                fields += CrsfField("link.rf_mode", "RF mode", (data[payload + 5].toInt() and 0xff).toString())
                fields += CrsfField("link.tx_power", "TX power", (data[payload + 6].toInt() and 0xff).toString())
                fields += CrsfField("link.downlink_rssi", "Downlink RSSI", (-(data[payload + 7].toInt() and 0xff)).toString(), "dBm")
                fields += CrsfField("link.downlink_quality", "Downlink link quality", (data[payload + 8].toInt() and 0xff).toString(), "%")
                fields += CrsfField("link.downlink_snr", "Downlink SNR", data[payload + 9].toString(), "dB")
                if (payloadLength >= 11) {
                    fields += CrsfField("link.downlink_rssi2", "Downlink RSSI 2", (-(data[payload + 10].toInt() and 0xff)).toString(), "dBm")
                }
            }
            TYPE_ATTITUDE -> {
                if (payloadLength < 6) return null
                fields += CrsfField("attitude.pitch", "Pitch", format(int16(data, payload) / 10_000.0, 3), "rad")
                fields += CrsfField("attitude.roll", "Roll", format(int16(data, payload + 2) / 10_000.0, 3), "rad")
                fields += CrsfField("attitude.yaw", "Yaw", format(int16(data, payload + 4) / 10_000.0, 3), "rad")
            }
            TYPE_FLIGHT_MODE -> {
                if (payloadLength < 1) return null
                val end = (payload until payload + payloadLength).firstOrNull { data[it].toInt() == 0 }
                    ?: payload + payloadLength
                val mode = data.copyOfRange(payload, end).toString(Charsets.UTF_8).trim()
                if (mode.isNotEmpty()) fields += CrsfField("flight.mode", "Flight mode", mode)
            }
            else -> return null
        }
        return CrsfTelemetrySample(fields, position)
    }

    private const val BARO_VARIO_KR = 0.026

    private fun crc8(data: ByteArray, start: Int, endExclusive: Int): Int {
        var crc = 0
        for (i in start until endExclusive) {
            crc = crc xor (data[i].toInt() and 0xff)
            repeat(8) { crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0xD5) and 0xff else (crc shl 1) and 0xff }
        }
        return crc
    }

    /** CRSF altitude is decimetres with a +1000 m offset, or metres when the high bit is set. */
    private fun decodeCrsfAltitude(raw: Int): Double =
        if (raw and 0x8000 != 0) (raw and 0x7fff).toDouble() else raw / 10.0 - 1000.0

    private fun uint16(data: ByteArray, at: Int) =
        ((data[at].toInt() and 0xff) shl 8) or (data[at + 1].toInt() and 0xff)

    private fun int16(data: ByteArray, at: Int): Int =
        uint16(data, at).let { if (it and 0x8000 != 0) it - 0x10000 else it }

    private fun uint24(data: ByteArray, at: Int) =
        ((data[at].toInt() and 0xff) shl 16) or
            ((data[at + 1].toInt() and 0xff) shl 8) or (data[at + 2].toInt() and 0xff)

    private fun int24(data: ByteArray, at: Int): Int {
        val value = uint24(data, at)
        return if (value and 0x800000 != 0) value - 0x1000000 else value
    }

    private fun int32(data: ByteArray, at: Int): Long {
        val value = ((data[at].toLong() and 0xff) shl 24) or
            ((data[at + 1].toLong() and 0xff) shl 16) or
            ((data[at + 2].toLong() and 0xff) shl 8) or (data[at + 3].toLong() and 0xff)
        return if (value and 0x80000000L != 0L) value - 0x1_0000_0000L else value
    }

    private fun format(value: Double, decimals: Int) =
        String.format(Locale.US, "%.${decimals}f", value)
}
