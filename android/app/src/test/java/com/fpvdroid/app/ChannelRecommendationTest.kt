package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelRecommendationTest {
    private fun spectrum(
        signals: List<Signal> = emptyList(),
        carriers: List<Carrier> = emptyList(),
        db: FloatArray = FloatArray(321),
    ) = Spectrum(
        firstMhz = 5635.0,
        binMhz = 1.0,
        db = db,
        carriers = carriers,
        sweeps = 1,
        signals = signals,
    )

    @Test
    fun recommendationAvoidsAnActiveVideoChannelAcrossItsOccupiedWidth() {
        val recommendation = ChannelRecommendation.best(
            spectrum(signals = listOf(Signal(5658.0, 5678.0, SignalKind.DIGITAL, "Analog video"))),
            hdzero = false,
        )
        assertNotNull(recommendation)
        assertTrue(recommendation!!.channel.mhz != 5658)
    }

    @Test
    fun unclassifiedAnalogCarrierRaisesTheOccupiedChannelScore() {
        val clean = ChannelRecommendation.score(spectrum(), centreMhz = 5769.0, widthMhz = 20.0)
        val carrier = ChannelRecommendation.score(
            spectrum(carriers = listOf(Carrier(5769.0, 20.0, 30f))),
            centreMhz = 5769.0,
            widthMhz = 20.0,
        )
        assertNotNull(clean)
        assertNotNull(carrier)
        assertTrue(carrier!! > clean!!)
    }

    @Test
    fun recognizedSignalAndItsCarrierAreNotCountedTwice() {
        val signal = Signal(5759.0, 5779.0, SignalKind.DIGITAL, "Digital link")
        val onlySignal = ChannelRecommendation.score(spectrum(signals = listOf(signal)), 5769.0, 20.0)
        val signalAndCarrier = ChannelRecommendation.score(
            spectrum(signals = listOf(signal), carriers = listOf(Carrier(5769.0, 20.0, 30f, SignalKind.DIGITAL))),
            5769.0,
            20.0,
        )
        assertNotNull(onlySignal)
        assertNotNull(signalAndCarrier)
        assertEquals(onlySignal!!, signalAndCarrier!!, 0.0001)
    }

    @Test
    fun hdzeroRecommendationUsesHdzeroCandidates() {
        val recommendation = ChannelRecommendation.best(spectrum(), hdzero = true)
        assertNotNull(recommendation)
        assertTrue(HdzBand.entries.any { band -> band.channels.contains(recommendation!!.channel) })
    }

    @Test
    fun activeWifiIsPenalizedMoreThanAnIdleNetwork() {
        val active = ChannelRecommendation.score(
            spectrum(signals = listOf(Signal(5759.0, 5779.0, SignalKind.WIFI, "Wi-Fi", active = true))),
            centreMhz = 5769.0,
            widthMhz = 20.0,
        )
        val idle = ChannelRecommendation.score(
            spectrum(signals = listOf(Signal(5759.0, 5779.0, SignalKind.WIFI, "Wi-Fi", active = false))),
            centreMhz = 5769.0,
            widthMhz = 20.0,
        )
        assertNotNull(active)
        assertNotNull(idle)
        assertTrue(active!! > idle!!)
    }

    @Test
    fun partiallyOverlappingWifiStillPenalizesTheChannel() {
        val clean = ChannelRecommendation.score(spectrum(), 5769.0, 20.0)
        val partial = ChannelRecommendation.score(
            spectrum(signals = listOf(Signal(5774.0, 5784.0, SignalKind.WIFI, "Wi-Fi", active = true))),
            5769.0,
            20.0,
        )
        assertNotNull(clean)
        assertNotNull(partial)
        assertTrue(partial!! > clean!!)
    }

    @Test
    fun missingSpectrumCoverageDoesNotProduceAGuess() {
        val short = spectrum(db = FloatArray(4))
        assertTrue(ChannelRecommendation.best(short, hdzero = false) == null)
    }

    @Test
    fun partialOccupiedWidthCoverageIsRejected() {
        val partial = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5760..5778) 0f else Float.NaN
        }
        assertTrue(ChannelRecommendation.score(spectrum(db = partial), 5769.0, 20.0) == null)
    }

    @Test
    fun highNoiseAcrossTheWholeChannelRaisesItsScore() {
        val quiet = spectrum()
        val noisyBins = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5759..5779) 18f else 0f
        }
        val noisy = spectrum(db = noisyBins)
        val quietScore = ChannelRecommendation.score(quiet, 5769.0, 20.0)
        val noisyScore = ChannelRecommendation.score(noisy, 5769.0, 20.0)
        assertNotNull(quietScore)
        assertNotNull(noisyScore)
        assertTrue(noisyScore!! > quietScore!!)
    }
}
