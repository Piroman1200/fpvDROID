package com.fpvdroid.app

/**
 * The read-only Betaflight MSP_VTX_CONFIG response.
 *
 * Band/channel values are kept as the raw FC indices. They are not converted to
 * app channel names here: that requires the FC's VTX table, which must be read
 * and validated separately before a channel can be selected safely.
 */
data class BetaflightVtxConfig(
    val deviceType: Int,
    val bandIndex: Int,
    val channelIndex: Int,
    val powerIndex: Int,
    val pitMode: Boolean,
    val frequencyMhz: Int,
    val deviceReady: Boolean,
    val lowPowerDisarm: Int,
    val pitModeFrequencyMhz: Int,
    val vtxTableAvailable: Boolean?,
    val bandCount: Int?,
    val channelCount: Int?,
    val powerLevelCount: Int?,
) {
    companion object {
        const val MSP_VTX_CONFIG = 88
        const val MIN_PAYLOAD_SIZE = 11

        /**
         * Builds an MSPv1 request for MSP_VTX_CONFIG. This only reads the FC's
         * current state; it does not change a VTX band or channel.
         */
        fun requestFrame(): ByteArray {
            val command = MSP_VTX_CONFIG
            val frame = byteArrayOf(
                '$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(),
                0, command.toByte(), command.toByte(),
            )
            return frame
        }

        /** Parses the MSP_VTX_CONFIG payload, excluding its MSP frame header/checksum. */
        fun parse(payload: ByteArray): BetaflightVtxConfig? {
            if (payload.size < MIN_PAYLOAD_SIZE) return null
            fun u8(index: Int) = payload[index].toInt() and 0xff
            fun u16le(index: Int) = u8(index) or (u8(index + 1) shl 8)

            val tableAvailable = if (payload.size >= 12) u8(11) != 0 else null
            val hasTableCounts = payload.size >= 15 && tableAvailable == true
            return BetaflightVtxConfig(
                deviceType = u8(0),
                bandIndex = u8(1),
                channelIndex = u8(2),
                powerIndex = u8(3),
                pitMode = u8(4) != 0,
                frequencyMhz = u16le(5),
                deviceReady = u8(7) != 0,
                lowPowerDisarm = u8(8),
                pitModeFrequencyMhz = u16le(9),
                vtxTableAvailable = tableAvailable,
                bandCount = if (hasTableCounts) u8(12) else null,
                channelCount = if (hasTableCounts) u8(13) else null,
                powerLevelCount = if (hasTableCounts) u8(14) else null,
            )
        }
    }
}
