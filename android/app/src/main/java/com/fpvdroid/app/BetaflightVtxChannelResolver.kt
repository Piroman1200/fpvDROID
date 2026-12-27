package com.fpvdroid.app

/** The FC's 1-based VTX-table address for one app channel. */
data class BetaflightVtxSelection(
    val bandIndex: Int,
    val channelIndex: Int,
    val frequencyMhz: Int,
)

/**
 * Resolves between fpvDROID's standard analog channel model and the flight controller's actual VTX table.
 *
 * A band letter alone is not enough: custom tables are common. Resolution succeeds only when the FC table
 * has the exact expected frequency at the requested band/channel address. This prevents sending an index
 * that names a different frequency on the aircraft.
 */
object BetaflightVtxChannelResolver {
    fun toFlightController(
        channel: Channel,
        config: BetaflightVtxConfig,
        bands: List<BetaflightVtxBand>,
    ): BetaflightVtxSelection? {
        val bandCount = validBandCount(config) ?: return null
        val channelCount = validChannelCount(config) ?: return null
        if (!config.deviceReady || config.vtxTableAvailable != true) return null
        if (!hasCompleteBandSet(bands, bandCount)) return null
        val band = bands.singleOrNull { it.letter == channel.band } ?: return null
        if (band.index !in 1..bandCount || band.frequenciesMhz.size != channelCount) return null
        val frequency = band.frequencyFor(channel.number) ?: return null
        if (frequency != channel.mhz) return null
        return BetaflightVtxSelection(band.index, channel.number, frequency)
    }

    fun fromFlightController(
        config: BetaflightVtxConfig,
        bands: List<BetaflightVtxBand>,
    ): Channel? {
        val bandCount = validBandCount(config) ?: return null
        val channelCount = validChannelCount(config) ?: return null
        if (!config.deviceReady || config.vtxTableAvailable != true) return null
        if (bands.size != bandCount || bands.map { it.index }.toSet().size != bandCount) return null
        val band = bands.singleOrNull { it.index == config.bandIndex } ?: return null
        if (config.channelIndex !in 1..channelCount || band.frequenciesMhz.size != channelCount) return null
        val frequency = band.frequencyFor(config.channelIndex) ?: return null
        if (config.frequencyMhz != frequency) return null
        val channel = Channels.nearest(frequency.toDouble(), preferBand = band.letter, maxOff = 0.5) ?: return null
        return channel.takeIf {
            it.band == band.letter && it.number == config.channelIndex && it.mhz == frequency
        }
    }

    private fun hasCompleteBandSet(bands: List<BetaflightVtxBand>, bandCount: Int): Boolean =
        bands.size == bandCount && bands.map { it.index }.toSet() == (1..bandCount).toSet()

    private fun validBandCount(config: BetaflightVtxConfig) =
        config.bandCount?.takeIf { it in 1..MAX_BANDS }

    private fun validChannelCount(config: BetaflightVtxConfig) =
        config.channelCount?.takeIf { it in 1..MAX_CHANNELS }

    private const val MAX_BANDS = 8
    private const val MAX_CHANNELS = 8
}
