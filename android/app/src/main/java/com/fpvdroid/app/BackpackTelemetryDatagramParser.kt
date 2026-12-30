package com.fpvdroid.app

/**
 * Decodes the MSPv2 envelope used by ExpressLRS TX Backpack Wi-Fi telemetry.
 *
 * The Backpack sends MSP_ELRS_BACKPACK_CRSF_TLM (function 0x0011) over UDP;
 * its MSP payload contains the original CRSF telemetry frame. The default
 * destination port is the Backpack's configured MAVLink send port (14550).
 */
object BackpackTelemetryDatagramParser {
    const val CRSF_TELEMETRY_FUNCTION = 0x0011
    private const val MSP_HEADER_SIZE = 8
    private const val MSP_MAX_PAYLOAD = 64

    fun parseDatagram(data: ByteArray, length: Int = data.size): List<CrsfTelemetrySample> {
        if (length !in 0..data.size) return emptyList()
        val samples = ArrayList<CrsfTelemetrySample>()
        var offset = 0
        while (offset + MSP_HEADER_SIZE + 1 <= length) {
            if (data[offset] != '$'.code.toByte() || data[offset + 1] != 'X'.code.toByte()) {
                offset++
                continue
            }
            val packetType = data[offset + 2].toInt().toChar()
            if (packetType != '<' && packetType != '>') {
                offset++
                continue
            }
            val function = uint16le(data, offset + 4)
            val payloadLength = uint16le(data, offset + 6)
            if (payloadLength > MSP_MAX_PAYLOAD) {
                offset++
                continue
            }
            val payloadStart = offset + MSP_HEADER_SIZE
            val crcIndex = payloadStart + payloadLength
            if (crcIndex >= length) break
            if (crc8DvbS2(data, offset + 3, crcIndex) != (data[crcIndex].toInt() and 0xff)) {
                offset++
                continue
            }
            if (function == CRSF_TELEMETRY_FUNCTION && payloadLength > 0) {
                val crsf = data.copyOfRange(payloadStart, crcIndex)
                samples += CrsfTelemetryParser.parseDatagram(crsf)
            }
            offset = crcIndex + 1
        }
        return samples
    }

    private fun uint16le(data: ByteArray, at: Int): Int =
        (data[at].toInt() and 0xff) or ((data[at + 1].toInt() and 0xff) shl 8)

    private fun crc8DvbS2(data: ByteArray, start: Int, endExclusive: Int): Int {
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
