package com.fpvdroid.app

/** One Betaflight VTX-table band returned by MSP_VTXTABLE_BAND (command 137). */
data class BetaflightVtxBand(
    val index: Int,
    val name: String,
    val letter: Char,
    val isFactory: Boolean,
    val frequenciesMhz: List<Int>,
) {
    fun frequencyFor(channelIndex: Int): Int? =
        frequenciesMhz.getOrNull(channelIndex - 1)?.takeIf { channelIndex in 1..frequenciesMhz.size }

    companion object {
        const val MSP_VTXTABLE_BAND = 137
        private const val MAX_BANDS = 8
        private const val MAX_CHANNELS = 8
        private const val MAX_NAME_BYTES = 32

        /** Builds an MSPv1 request for a 1-based VTX-table band. */
        fun requestFrame(bandIndex: Int): ByteArray? {
            if (bandIndex !in 1..MAX_BANDS) return null
            return mspV1Frame(MSP_VTXTABLE_BAND, byteArrayOf(bandIndex.toByte()))
        }

        /** Parses the MSP_VTXTABLE_BAND response payload, excluding the MSP frame header/checksum. */
        fun parse(payload: ByteArray): BetaflightVtxBand? {
            if (payload.size < 5) return null
            fun u8(index: Int) = payload[index].toInt() and 0xff

            val band = u8(0)
            val nameLength = u8(1)
            if (band !in 1..MAX_BANDS || nameLength > MAX_NAME_BYTES) return null
            val letterOffset = 2 + nameLength
            val factoryOffset = letterOffset + 1
            val countOffset = factoryOffset + 1
            if (countOffset >= payload.size) return null
            val count = u8(countOffset)
            if (count !in 1..MAX_CHANNELS) return null
            val frequenciesOffset = countOffset + 1
            if (payload.size != frequenciesOffset + count * 2) return null

            val name = payload.copyOfRange(2, letterOffset)
                .toString(Charsets.US_ASCII).trimEnd('\u0000', ' ')
            val letter = u8(letterOffset).toChar()
            if (letter.code !in 0x20..0x7e) return null
            val frequencies = List(count) { index ->
                u8(frequenciesOffset + index * 2) or (u8(frequenciesOffset + index * 2 + 1) shl 8)
            }
            if (frequencies.any { it !in 5000..5999 }) return null

            return BetaflightVtxBand(
                index = band,
                name = name,
                letter = letter,
                isFactory = u8(factoryOffset) != 0,
                frequenciesMhz = frequencies,
            )
        }

        private fun mspV1Frame(command: Int, payload: ByteArray): ByteArray {
            var checksum = payload.size xor command
            payload.forEach { checksum = checksum xor (it.toInt() and 0xff) }
            return byteArrayOf(
                '$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(),
                payload.size.toByte(), command.toByte(),
            ) + payload + byteArrayOf(checksum.toByte())
        }
    }
}
