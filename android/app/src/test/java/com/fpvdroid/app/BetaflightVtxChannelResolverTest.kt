package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BetaflightVtxChannelResolverTest {
    private val raceband = BetaflightVtxBand(
        index = 1,
        name = "Raceband",
        letter = 'R',
        isFactory = true,
        frequenciesMhz = listOf(5658, 5695, 5732, 5769, 5806, 5843, 5880, 5917),
    )

    private fun config(
        band: Int = 1,
        channel: Int = 2,
        frequency: Int = 5695,
        ready: Boolean = true,
        table: Boolean? = true,
        bands: Int? = 1,
        channels: Int? = 8,
    ) = BetaflightVtxConfig(
        deviceType = 1,
        bandIndex = band,
        channelIndex = channel,
        powerIndex = 1,
        pitMode = false,
        frequencyMhz = frequency,
        deviceReady = ready,
        lowPowerDisarm = 0,
        pitModeFrequencyMhz = 0,
        vtxTableAvailable = table,
        bandCount = bands,
        channelCount = channels,
        powerLevelCount = 1,
    )

    @Test
    fun mapsExactAppChannelToFcTableIndices() {
        assertEquals(
            BetaflightVtxSelection(bandIndex = 1, channelIndex = 2, frequencyMhz = 5695),
            BetaflightVtxChannelResolver.toFlightController(Channel('R', 2, 5695), config(), listOf(raceband)),
        )
    }

    @Test
    fun mapsFcCurrentConfigBackToExactAppChannel() {
        assertEquals(
            Channel('R', 2, 5695),
            BetaflightVtxChannelResolver.fromFlightController(config(), listOf(raceband)),
        )
    }

    @Test
    fun rejectsCustomTableWhoseFrequencyDoesNotMatchTheAppChannel() {
        val custom = raceband.copy(frequenciesMhz = raceband.frequenciesMhz.toMutableList().also { it[1] = 5700 })
        assertNull(BetaflightVtxChannelResolver.toFlightController(Channel('R', 2, 5695), config(), listOf(custom)))
    }

    @Test
    fun rejectsConfigFrequencyThatDisagreesWithTableAddress() {
        assertNull(BetaflightVtxChannelResolver.fromFlightController(config(frequency = 5700), listOf(raceband)))
    }

    @Test
    fun rejectsUnknownOrUnavailableVtxTable() {
        assertNull(BetaflightVtxChannelResolver.toFlightController(
            Channel('R', 2, 5695), config(table = null), listOf(raceband),
        ))
        assertNull(BetaflightVtxChannelResolver.toFlightController(
            Channel('R', 2, 5695), config(table = false), listOf(raceband),
        ))
    }

    @Test
    fun rejectsVtxThatIsNotReadyOrHasIncompleteTableCounts() {
        assertNull(BetaflightVtxChannelResolver.toFlightController(
            Channel('R', 2, 5695), config(ready = false), listOf(raceband),
        ))
        assertNull(BetaflightVtxChannelResolver.fromFlightController(
            config(channels = null), listOf(raceband),
        ))
    }

    @Test
    fun rejectsMissingOrDuplicateBands() {
        assertNull(BetaflightVtxChannelResolver.toFlightController(
            Channel('R', 2, 5695), config(), emptyList(),
        ))
        assertNull(BetaflightVtxChannelResolver.toFlightController(
            Channel('R', 2, 5695), config(), listOf(raceband, raceband.copy(index = 2)),
        ))
    }
}
