package com.fpvdroid.app

/**
 * Builds the Betaflight MSPv1 command that selects a VTX band/channel.
 *
 * Betaflight API 1.42 added standalone band, channel, and frequency fields to
 * MSP_SET_VTX_CONFIG. The legacy encoded frequency and intervening existing
 * configuration fields are included so Betaflight parses the extended fields
 * at their documented offsets without changing power/pit-mode settings.
 */
object BetaflightVtxCommand {
    const val MSP_SET_VTX_CONFIG = 89
    private const val MIN_API_MAJOR = 1
    private const val MIN_API_MINOR = 42
    private const val MAX_VTX_BANDS = 8
    private const val MAX_VTX_CHANNELS = 8

    /**
     * Returns null when the FC API or target is unsupported/invalid.
     * [bandIndex] and [channelIndex] are Betaflight's 1-based VTX-table indices.
     * [frequencyMhz] must be resolved from the FC's VTX table by the caller.
     */
    fun setBandChannelFrame(
        current: BetaflightVtxConfig,
        apiMajor: Int,
        apiMinor: Int,
        bandIndex: Int,
        channelIndex: Int,
        frequencyMhz: Int,
    ): ByteArray? {
        val apiSupportsExtendedVtxConfig =
            apiMajor > MIN_API_MAJOR || (apiMajor == MIN_API_MAJOR && apiMinor >= MIN_API_MINOR)
        if (!apiSupportsExtendedVtxConfig) return null
        if (bandIndex !in 1..MAX_VTX_BANDS || channelIndex !in 1..MAX_VTX_CHANNELS) return null
        if (frequencyMhz !in MIN_FREQUENCY_MHZ..MAX_FREQUENCY_MHZ) return null
        if (!current.deviceReady || current.vtxTableAvailable != true) return null
        val bandCount = current.bandCount?.takeIf { it in 1..MAX_VTX_BANDS } ?: return null
        val channelCount = current.channelCount?.takeIf { it in 1..MAX_VTX_CHANNELS } ?: return null
        if (bandIndex > bandCount || channelIndex > channelCount) return null
        if (current.powerIndex !in 0..255 || current.lowPowerDisarm !in 0..255 ||
            current.pitModeFrequencyMhz !in 0..0xffff) return null

        // Legacy MSP field: (band - 1) * 8 + (channel - 1), retained for older parsers.
        val legacyBandChannel = ((bandIndex - 1) shl 3) or (channelIndex - 1)
        val payload = byteArrayOf(
            legacyBandChannel.toByte(), 0,
            current.powerIndex.toByte(),
            if (current.pitMode) 1 else 0,
            current.lowPowerDisarm.toByte(),
            current.pitModeFrequencyMhz.toByte(),
            (current.pitModeFrequencyMhz ushr 8).toByte(),
            bandIndex.toByte(),
            channelIndex.toByte(),
            frequencyMhz.toByte(),
            (frequencyMhz ushr 8).toByte(),
        )
        return mspV1Frame(MSP_SET_VTX_CONFIG, payload)
    }

    private fun mspV1Frame(command: Int, payload: ByteArray): ByteArray {
        require(command in 0..255 && payload.size <= 255)
        var checksum = payload.size xor command
        payload.forEach { checksum = checksum xor (it.toInt() and 0xff) }
        return byteArrayOf(
            '$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(),
            payload.size.toByte(), command.toByte(),
        ) + payload + byteArrayOf(checksum.toByte())
    }

    private const val MIN_FREQUENCY_MHZ = 5000
    private const val MAX_FREQUENCY_MHZ = 5999
}
