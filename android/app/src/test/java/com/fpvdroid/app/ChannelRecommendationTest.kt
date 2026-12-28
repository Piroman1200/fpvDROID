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
            Spectrum(5759.0, 1.0, FloatArray(21), emptyList(), sweeps = 1, signals = emptyList()),
            centreMhz = 5769.0,
            widthMhz = 20.0,
        )
        assertNotNull(interior)
        assertNotNull(edge)
        assertNotNull(noGuard)
        assertEquals(interior!!, edge!!, 0.0001)
        assertEquals(interior, noGuard!!, 0.0001)
    }


    @Test
    fun existingPilotPairImdProductInsideCandidateBandwidthIsPenalized() {
        val active = listOf(5658, 5732)
        val measured = spectrum(signals = active.map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Pilot")
        })
        // 2 * 5732 - 5658 = 5806 MHz.
        val collided = ChannelRecommendation.score(measured, 5806.0, 20.0)!!
        val clear = ChannelRecommendation.score(spectrum(signals = measured.signals), 5870.0, 20.0)!!
        assertTrue(collided > clear)
    }

    @Test
    fun candidateMixingProductInsideAnotherPilotsOccupiedBandwidthIsPenalized() {
        val active = listOf(5732, 5843)
        val measured = spectrum(signals = active.map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Pilot")
        })
        // 2 * 5789 - 5843 = 5735 MHz, inside the 5732 MHz pilot.
        val collided = ChannelRecommendation.score(measured, 5789.0, 20.0)!!
        val clear = ChannelRecommendation.score(spectrum(signals = measured.signals), 5800.0, 20.0)!!
        assertTrue(collided > clear)
    }

    @Test
    fun inactiveSignalDoesNotBecomeAnImdPilot() {
        val active = listOf(5658, 5732).map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Active")
        }
        val inactive = Signal(5796.0, 5816.0, SignalKind.DIGITAL, "Inactive", active = false)
        // 2 * 5806 - 5732 = 5880 MHz. The inactive transmitter must not create this product.
        val baseline = ChannelRecommendation.score(spectrum(signals = active), 5880.0, 20.0)!!
        val withInactive = ChannelRecommendation.score(spectrum(signals = active + inactive), 5880.0, 20.0)!!
        assertEquals(baseline, withInactive, 0.0001)
    }

    @Test
    fun wifiIsNotTreatedAsAnImdPilot() {
        val active = listOf(5658, 5732).map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Video")
        }
        val wifi = Signal(5796.0, 5816.0, SignalKind.WIFI, "Wi-Fi", active = true)
        val baseline = ChannelRecommendation.score(spectrum(signals = active), 5880.0, 20.0)!!
        val withWifi = ChannelRecommendation.score(spectrum(signals = active + wifi), 5880.0, 20.0)!!
        assertEquals(baseline, withWifi, 0.0001)
    }

    @Test
    fun analogCarrierCentresParticipateInImdDetection() {
        val carriers = listOf(
            Carrier(5658.0, 20.0, 30f),
            Carrier(5732.0, 20.0, 30f),
        )
        val withPilots = ChannelRecommendation.score(spectrum(carriers = carriers), 5806.0, 20.0)!!
        val withoutPilots = ChannelRecommendation.score(spectrum(), 5806.0, 20.0)!!
        assertTrue(withPilots > withoutPilots)
    }

    @Test
    fun recommendationRemainsStableAcrossSmallNoiseChangesWithActivePilots() {
        val pilots = listOf(5658, 5732, 5843).map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Pilot")
        }
        val firstBins = FloatArray(321) { i -> if (i % 7 == 0) 0.15f else 0f }
        val secondBins = FloatArray(321) { i -> if (i % 7 == 0) 0.25f else 0f }
        val first = ChannelRecommendation.best(spectrum(signals = pilots, db = firstBins), hdzero = false)
        assertNotNull(first)
        val second = ChannelRecommendation.best(
            spectrum(signals = pilots, db = secondBins),
            hdzero = false,
            previous = first,
        )
        assertEquals(first!!.channel, second?.channel)
        assertEquals(first.band, second?.band)
    }

    @Test
    fun groupFlyingR1R3R6DoesNotRecommendAnImdCollision() {
        val active = listOf(5658, 5732, 5843)
        val measured = spectrum(signals = active.map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Pilot")
        })
        val recommendation = ChannelRecommendation.best(
            measured, hdzero = false, region = RecommendationRegion.EU,
        )
        assertNotNull(recommendation)
        val all = active + recommendation!!.channel.mhz
        for (f1 in all) for (f2 in all) {
            if (f1 == f2) continue
            val product = 2 * f1 - f2
            assertTrue(
                "2*$f1-$f2=$product lands on an active pilot (pick=${recommendation.channel.mhz})",
                active.none { kotlin.math.abs(product - it) <= 10 },
            )
        }
    }

    @Test
    fun euRegionNeverRecommendsOutsideItsFrequencyWindow() {
        val active = listOf(Signal(5648.0, 5668.0, SignalKind.DIGITAL, "R1"))
        val recommendation = ChannelRecommendation.best(
            spectrum(signals = active), hdzero = false, region = RecommendationRegion.EU,
        )
        val selected = requireNotNull(recommendation)
        assertTrue(selected.channel.mhz - 10 >= 5732 && selected.channel.mhz + 10 <= 5868)
    }

    @Test
    fun allMeasuredRegionPrefersCommonFpVChannelsWhenScoresAreEquivalent() {
        val recommendation = ChannelRecommendation.best(
            spectrum(), hdzero = false, region = RecommendationRegion.ALL,
        )
        assertNotNull(recommendation)
        assertTrue(recommendation!!.channel.mhz in 5658..5917)
    }


    @Test
    fun completedChannelScanCanRecommendUsingOnlyItsFoundVideoPilots() {
        val scan = Spectrum(
            firstMhz = 5635.0, binMhz = 1.0, db = FloatArray(321),
            carriers = listOf(Carrier(5769.0, 20.0, 35f)),
            sweeps = 0,
            signals = listOf(Signal(5759.0, 5779.0, SignalKind.DIGITAL, "R4")),
            scanComplete = true,
        )
        val pick = ChannelRecommendation.best(scan, hdzero = false, region = RecommendationRegion.EU)
        assertNotNull(pick)
        assertTrue(pick!!.channel.mhz != 5769)
    }

    @Test
    fun scanOnlyDoesNotTreatUnclassifiedCarriersAsVideoPilots() {
        val scan = Spectrum(
            firstMhz = 5635.0, binMhz = 1.0, db = FloatArray(321),
            carriers = listOf(Carrier(5769.0, 20.0, 35f)),
            sweeps = 0, scanComplete = true,
        )
        val baseline = Spectrum(5635.0, 1.0, FloatArray(321), emptyList(), scanComplete = true)
        assertEquals(
            ChannelRecommendation.best(baseline, hdzero = false)?.channel,
            ChannelRecommendation.best(scan, hdzero = false)?.channel,
        )
    }

    @Test
    fun hysteresisSwitchesWhenTheCurrentChannelBecomesMuchCloserToANewPilot() {
        val current = ChannelRecommendation(Channel('R', 4, 5769), 'R', 0.0)
        val measured = spectrum(signals = listOf(Signal(5780.0, 5800.0, SignalKind.DIGITAL, "Nearby pilot")))
        val pick = ChannelRecommendation.best(measured, hdzero = false, previous = current)
        assertNotNull(pick)
        assertTrue(pick!!.channel != current.channel)
    }

    @Test
    fun noCompletedSpectrumSweepDoesNotProduceARecommendation() {
        val noSweep = Spectrum(
            firstMhz = 5635.0, binMhz = 1.0, db = FloatArray(321),
            carriers = emptyList(), sweeps = 0,
        )
        assertTrue(ChannelRecommendation.best(noSweep, hdzero = false) == null)
    }

    @Test
    fun equalClearanceCandidatesPreferTheQuieterChannel() {
        val bins = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5715..5735) 1f else 0f
        }
        val measured = spectrum(
            signals = listOf(Signal(5785.5, 5805.5, SignalKind.DIGITAL, "Middle pilot")),
            db = bins,
        )
        val recommendation = ChannelRecommendation.best(
            measured, hdzero = false, region = RecommendationRegion.EU,
        )
        assertNotNull(recommendation)
        assertEquals(5866, recommendation!!.channel.mhz)
    }


    @Test
    fun usRegionStaysInsideItsChannels() {
        val bins = FloatArray(321) { i -> if (5635 + i in 5700..5900) 10f else 0f }
        val pick = ChannelRecommendation.best(spectrum(db = bins), hdzero = false, region = RecommendationRegion.US)
        val selected = requireNotNull(pick)
        assertTrue(selected.channel.mhz - 10 >= 5650 && selected.channel.mhz + 10 <= 5925)
    }

    @Test
    fun euRegionExcludesChannelsWithoutSevenMhzEdgeMargin() {
        val bins = FloatArray(321) { i -> if (5635 + i in 5715..5735) 0f else 20f }
        val pick = ChannelRecommendation.best(spectrum(db = bins), hdzero = false, region = RecommendationRegion.EU)
        val selected = requireNotNull(pick)
        assertTrue(selected.channel.mhz - 10 >= 5732 && selected.channel.mhz + 10 <= 5868)
    }

    @Test
    fun offModeKeepsACommonFpVChannelAheadOfASlightlyQuieterE8WhenNoPilotsAreKnown() {
        val bins = FloatArray(321) { i -> if (5635 + i in 5935..5955) 1.5f else 0f }
        val pick = ChannelRecommendation.best(spectrum(db = bins), hdzero = false, region = RecommendationRegion.ALL)
        assertNotNull(pick)
        assertTrue(pick!!.channel.mhz in 5658..5917)
    }

    @Test
    fun offModeCanUseAnOutOfSpanChannelWhenNoCommonFpVChannelWasMeasured() {
        val measured = Spectrum(5935.0, 1.0, FloatArray(21), emptyList(), sweeps = 1)
        val pick = ChannelRecommendation.best(measured, hdzero = false, region = RecommendationRegion.ALL)
        assertNotNull(pick)
        assertEquals(5945, pick!!.channel.mhz)
    }

    @Test
    fun euRegionChecksTheFullHdzeroOccupiedWidth() {
        val pick = ChannelRecommendation.best(spectrum(), hdzero = true, region = RecommendationRegion.EU)
        val selected = requireNotNull(pick)
        assertTrue(selected.channel.mhz - 13.5 >= 5732.0 && selected.channel.mhz + 13.5 <= 5868.0)
    }

    @Test
    fun filterOffStillKeepsEdgeChannelsAsALastResort() {
        val pilot = Signal(5648.0, 5668.0, SignalKind.DIGITAL, "R1")
        val pick = ChannelRecommendation.best(spectrum(signals = listOf(pilot)), hdzero = false)
        assertNotNull(pick)
        assertEquals(5917, pick!!.channel.mhz)
    }

}
