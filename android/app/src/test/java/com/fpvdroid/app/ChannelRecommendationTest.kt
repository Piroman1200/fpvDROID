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
        // R1 (5658 MHz) is the quiet-spectrum tie-break winner. Put the interferer on R1 itself:
        // without real avoidance logic, the recommendation would remain on that channel.
        val measured = spectrum(signals = listOf(Signal(5648.0, 5668.0, SignalKind.DIGITAL, "Video")))
        val recommendation = ChannelRecommendation.best(measured, hdzero = false)
        val interfered = ChannelRecommendation.score(measured, centreMhz = 5658.0, widthMhz = 20.0)
        val clean = ChannelRecommendation.score(measured, centreMhz = 5769.0, widthMhz = 20.0)
        assertNotNull(recommendation)
        assertNotNull(interfered)
        assertNotNull(clean)
        assertTrue(interfered!! > clean!!)
        assertTrue(recommendation!!.channel.mhz != 5658)
    }

    @Test
    fun analogVideoCarrierRaisesTheOccupiedChannelScore() {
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
    fun quietSpectrumPrefersCommonRacebandOverLowestFrequencyTie() {
        val recommendation = ChannelRecommendation.best(spectrum(), hdzero = false)
        assertNotNull(recommendation)
        assertEquals('R', recommendation!!.band)
        assertEquals(5658, recommendation.channel.mhz)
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
    fun adjacentVideoJustOutsideOccupiedWidthStillPenalizesTheChannel() {
        val clean = ChannelRecommendation.score(spectrum(), centreMhz = 5769.0, widthMhz = 20.0)
        // The transmitter begins 1 MHz beyond the occupied channel, inside the 5 MHz guard margin.
        val adjacent = ChannelRecommendation.score(
            spectrum(signals = listOf(Signal(5780.0, 5790.0, SignalKind.DIGITAL, "Adjacent video"))),
            centreMhz = 5769.0,
            widthMhz = 20.0,
        )
        assertNotNull(clean)
        assertNotNull(adjacent)
        assertTrue(adjacent!! > clean!!)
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
    fun hysteresisKeepsCurrentChannelForSmallGainButSwitchesForClearGain() {
        val current = ChannelRecommendation(Channel('R', 4, 5769), 'R', 0.0)
        val smallGainBins = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5759..5779) 1.5f else 0f
        }
        val smallGain = ChannelRecommendation.best(spectrum(db = smallGainBins), hdzero = false, previous = current)
        assertEquals(current.channel, smallGain?.channel)
        assertEquals(current.band, smallGain?.band)

        val clearGainBins = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5759..5779) 3.0f else 0f
        }
        val clearGain = ChannelRecommendation.best(spectrum(db = clearGainBins), hdzero = false, previous = current)
        assertNotNull(clearGain)
        assertTrue(clearGain!!.channel.mhz != current.channel.mhz)
    }

    @Test
    fun oneSidedSpectrumCoverageIsRejectedEvenWhenTheBinCountIsHigh() {
        val oneSided = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5760..5779) 0f else Float.NaN
        }
        assertTrue(ChannelRecommendation.score(spectrum(db = oneSided), 5769.0, 20.0) == null)
    }

    @Test
    fun anInternalUnmeasuredBinBreaksFullWidthCoverage() {
        val gap = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5759..5779 && mhz != 5769) 0f else Float.NaN
        }
        assertTrue(ChannelRecommendation.score(spectrum(db = gap), 5769.0, 20.0) == null)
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

    @Test
    fun missingGuardBinsAtSweepEdgeDoNotMakeChannelLookCleaner() {
        // Both channels see the same flat in-band power. The upper-edge channel has only
        // half of its guard band in the sweep; missing bins must not be treated as zero power.
        val interior = ChannelRecommendation.score(spectrum(), centreMhz = 5769.0, widthMhz = 20.0)
        val edge = ChannelRecommendation.score(spectrum(), centreMhz = 5945.0, widthMhz = 20.0)
        val noGuard = ChannelRecommendation.score(
            Spectrum(5759.0, 1.0, FloatArray(21), emptyList(), 1, emptyList()),
            centreMhz = 5769.0,
            widthMhz = 20.0,
        )
        assertNotNull(interior)
        assertNotNull(edge)
        assertNotNull(noGuard)
        assertEquals(interior!!, edge!!, 0.0001)
        assertEquals(interior, noGuard!!, 0.0001)
    }
}
