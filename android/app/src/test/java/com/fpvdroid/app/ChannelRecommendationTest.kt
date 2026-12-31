package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChannelRecommendationTest {
    private fun spectrum(
        db: FloatArray = FloatArray(321),
        signals: List<Signal> = emptyList(),
        carriers: List<Carrier> = emptyList(),
        sweeps: Int = 1,
        scanComplete: Boolean = true,
    ): Spectrum {
        // Test fixtures model a complete raw scan. Overlay the 5635..5955 MHz test profile into
        // a full 5300..6000 MHz map so every global candidate has explicit measured bins.
        val fullDb = FloatArray(1401) { i ->
            val mhz = 5300.0 + i * 0.5
            if (mhz < 5635.0 || mhz > 5955.0) 0f
            else db[((mhz - 5635.0).toInt()).coerceIn(0, db.lastIndex)]
        }
        return Spectrum(
            firstMhz = 5300.0,
            binMhz = 0.5,
            db = fullDb,
            carriers = carriers,
            sweeps = sweeps,
            signals = signals,
            scanComplete = scanComplete,
        )
    }

    @Test
    fun fullWidthNoiseChangesTheRanking() {
        val noisy = FloatArray(321) { i -> if (5635 + i in 5759..5779) 15f else 0f }
        val pick = ChannelRecommendation.best(spectrum(db = noisy), hdzero = false, region = RecommendationRegion.ALL)
        assertNotNull(pick)
        assertTrue(pick!!.channel.mhz != 5769)
        assertTrue(ChannelRecommendation.score(spectrum(db = noisy), 5769.0, 20.0)!! >
            ChannelRecommendation.score(spectrum(), 5769.0, 20.0)!!)
    }

    @Test
    fun incompleteOccupiedBandwidthCannotBeScoredAsQuiet() {
        val partial = FloatArray(321) { i ->
            val mhz = 5635 + i
            if (mhz in 5760..5779) 0f else Float.NaN
        }
        assertNull(ChannelRecommendation.score(spectrum(db = partial), 5769.0, 20.0))
    }

    @Test
    fun candidateRequiresCompleteMeasuredGuardBands() {
        val full = ChannelRecommendation.score(spectrum(), 5769.0, 20.0)
        val edge = ChannelRecommendation.score(
            Spectrum(5759.0, 1.0, FloatArray(21), emptyList(), sweeps = 1),
            5769.0, 20.0,
        )
        assertNotNull(full)
        assertNull("Missing adjacent guard bins must not be synthesized from channel noise", edge)
    }

    @Test
    fun activeVideoAndThirdOrderImdCollisionsAreExcluded() {
        val signals = listOf(5658, 5732).map {
            Signal(it - 10.0, it + 10.0, SignalKind.DIGITAL, "Pilot")
        }
        val pick = ChannelRecommendation.best(
            spectrum(signals = signals),
            hdzero = false,
            region = RecommendationRegion.ALL,
        )
        assertNotNull(pick)
        assertTrue("Candidate 5806 MHz would receive the 2f1-f2 product", pick!!.channel.mhz != 5806)
        assertTrue(pick.channel.mhz != 5658 && pick.channel.mhz != 5732)
    }

    @Test
    fun wifiAndVideoOccupancyHaveDifferentPenalties() {
        val wifi = Signal(5759.0, 5779.0, SignalKind.WIFI, "Wi-Fi", active = false)
        val activeVideo = Signal(5759.0, 5779.0, SignalKind.DIGITAL, "Digital")
        val baseline = ChannelRecommendation.score(spectrum(), 5769.0, 20.0)!!
        val idleWifi = ChannelRecommendation.score(spectrum(signals = listOf(wifi)), 5769.0, 20.0)!!
        val video = ChannelRecommendation.score(spectrum(signals = listOf(activeVideo)), 5769.0, 20.0)!!
        assertTrue(idleWifi > baseline)
        assertTrue(video > idleWifi)
    }

    @Test
    fun euAndUsFiltersApplyToOccupiedEdges() {
        val eu = ChannelRecommendation.best(spectrum(), false, region = RecommendationRegion.EU)
        val us = ChannelRecommendation.best(spectrum(), false, region = RecommendationRegion.US)
        assertNotNull(eu)
        assertNotNull(us)
        assertTrue(eu!!.channel.mhz - 7 >= 5725 && eu.channel.mhz + 7 <= 5875)
        assertTrue(us!!.channel.mhz - 7 >= 5650 && us.channel.mhz + 7 <= 5925)
    }

    @Test
    fun regionalSelectionEligibilityUsesOccupiedEdgesForAnalogAndHdZero() {
        val low = Channels.of('R').first { it.mhz == 5658 }
        val middle = Channels.of('R').first { it.mhz == 5732 }
        assertTrue(ChannelRecommendation.allowed(low, false, RecommendationRegion.US))
        assertTrue(!ChannelRecommendation.allowed(low, false, RecommendationRegion.EU))
        assertTrue(ChannelRecommendation.allowed(middle, false, RecommendationRegion.EU))
        assertTrue(!ChannelRecommendation.allowed(low, true, RecommendationRegion.US))
        assertTrue(!ChannelRecommendation.allowed(middle, true, RecommendationRegion.EU))
        val euHdzSafe = HdzBand.entries.flatMap { it.channels }.first { it.mhz == 5740 }
        assertTrue(ChannelRecommendation.allowed(euHdzSafe, true, RecommendationRegion.EU))
        assertTrue(ChannelRecommendation.allowed(low, false, RecommendationRegion.ALL))
    }

    @Test
    fun recommendationIsRestrictedToTheDisplayedBandWhenRequested() {
        val pick = ChannelRecommendation.best(
            spectrum = spectrum(),
            hdzero = false,
            region = RecommendationRegion.ALL,
            candidateChannels = Channels.of('F'),
        )
        assertNotNull(pick)
        assertEquals('F', pick!!.band)
    }

    @Test
    fun noSweepAndNoScanEvidenceDoesNotRecommend() {
        assertNull(ChannelRecommendation.best(spectrum(sweeps = 0, scanComplete = false), hdzero = false))
        val pilot = Found(5769.0, "scan pilot", 18f, "PAL")
        assertNull("Decoded pilots without completed raw coverage must not imply a clear channel",
            ChannelRecommendation.best(spectrum(sweeps = 0, scanComplete = false), hdzero = false, scanPilots = listOf(pilot)))
    }

    @Test
    fun completedScanCanRankCandidatesAcrossBands() {
        val full = Spectrum(5300.0, 0.5, FloatArray(1401), emptyList(), scanComplete = true)
        val low = Channels.of('L').first()
        val race = Channels.of('R').first()
        val pick = ChannelRecommendation.best(full, hdzero = false,
            candidateChannels = listOf(low, race), region = RecommendationRegion.ALL)
        assertNotNull("A completed full-range scan measures lowband and Raceband candidates", pick)
        assertTrue(pick!!.channel == low || pick.channel == race)
    }

    @Test
    fun hysteresisRetainsTheCurrentChannelWhenTheGainIsSmall() {
        val current = ChannelRecommendation(Channel('R', 4, 5769), 'R', 0.0)
        val bins = FloatArray(321) { i -> if (5635 + i in 5759..5779) 1.5f else 0f }
        val pick = ChannelRecommendation.best(
            spectrum(db = bins), false, previous = current, region = RecommendationRegion.ALL,
        )
        assertNotNull(pick)
        assertEquals(current.channel, pick!!.channel)
    }

    @Test
    fun hysteresisSwitchesWhenTheNewChannelIsMoreThanTwoDbCleaner() {
        val current = ChannelRecommendation(Channel('R', 4, 5769), 'R', 0.0)
        val cleaner = Channel('R', 3, 5732)
        val channels = listOf(current.channel, cleaner)
        val bins = FloatArray(321) { i -> if (5635 + i in 5759..5779) 36f else 0f }
        val pick = ChannelRecommendation.best(
            spectrum(db = bins), false, previous = current,
            region = RecommendationRegion.ALL, candidateChannels = channels,
        )
        assertNotNull(pick)
        assertEquals(cleaner, pick!!.channel)
    }

    @Test
    fun bandPreferenceUsesOneDbToleranceRatherThanExactScoreTies() {
        val channels = listOf(Channel('E', 4, 5800), Channel('R', 4, 5769))
        val bins = FloatArray(321) { i -> if (5635 + i in 5759..5779) 0.5f else 0f }
        val pick = ChannelRecommendation.best(
            spectrum(db = bins), false, region = RecommendationRegion.ALL, candidateChannels = channels,
        )
        assertNotNull(pick)
        assertEquals('R', pick!!.band)
    }

    @Test
    fun hysteresisSwitchesWhenTheNewChannelGainsFiveMhzOfClearance() {
        val current = ChannelRecommendation(Channel('R', 4, 5769), 'R', 0.0)
        val nearbyPilot = Signal(5785.0, 5805.0, SignalKind.DIGITAL, "Nearby pilot")
        val pick = ChannelRecommendation.best(
            spectrum(signals = listOf(nearbyPilot)),
            hdzero = false,
            previous = current,
            region = RecommendationRegion.ALL,
        )
        assertNotNull(pick)
        assertTrue(pick!!.channel != current.channel)
    }

    @Test
    fun unclassifiedCarrierHumpsArePenalizedWithoutBecomingHardExclusions() {
        val carrier = Carrier(5769.0, 20.0, 30f)
        val pick = ChannelRecommendation.best(
            spectrum(carriers = listOf(carrier)),
            hdzero = false,
            region = RecommendationRegion.ALL,
        )
        assertNotNull(pick)
        assertTrue(pick!!.channel.mhz != 5769)
    }

    @Test
    fun liveCarrierDetectionsCanMarkTilesBeforeTheScanCompletes() {
        val live = Spectrum(
            firstMhz = 5300.0,
            binMhz = 0.5,
            db = FloatArray(1401),
            carriers = listOf(Carrier(5769.0, 20.0, 30f)),
            scanComplete = false,
            sweeps = 0,
        )
        assertEquals(Rating.BAD, ChannelRecommendation.rawRating(
            live, Channels.of('R').first { it.mhz == 5769 }, hdzero = false,
        ))
    }

    @Test
    fun identicalRawSpectrumFromANewCompletedScanRefreshesItsAge() {
        val sweep = LastSweep()
        val bins = FloatArray(321)
        val first = Spectrum(5635.0, 1.0, bins, emptyList(), scanComplete = true, scanGeneration = 1000L)
        sweep.note(first, 1000L)
        assertNull(sweep.snapshot(1000L + LastSweep.RECOMMENDATION_KEEP_MS + 1))

        val repeated = Spectrum(5635.0, 1.0, bins.copyOf(), emptyList(), scanComplete = true, scanGeneration = 32_000L)
        sweep.note(repeated, 32_000L)
        assertNotNull("A new completed scan refreshes evidence even when its bins are identical", sweep.snapshot(32_001L))
    }

    @Test
    fun aPerBandSpectrumSweepCannotAuthorizeGlobalRecommendation() {
        assertNull(ChannelRecommendation.best(spectrum(sweeps = 2, scanComplete = false), hdzero = false))
    }

    @Test
    fun spectrumParserReadsNativeScanCompletionAndGeneration() {
        val parsed = Spectrum.parse("""{"first_mhz":5300,"bin_mhz":0.5,"db":[0],"scan_complete":true,"scan_generation":123}""")
        assertNotNull(parsed)
        assertTrue(parsed!!.scanComplete)
        assertEquals(123L, parsed.scanGeneration)
    }

    @Test
    fun invalidatingAtNewScanStartDropsThePreviousRecommendationSnapshot() {
        val sweep = LastSweep()
        val completed = Spectrum(5635.0, 1.0, FloatArray(321), emptyList(),
            scanComplete = true, scanGeneration = 1000L)
        sweep.note(completed, 1000L)
        assertNotNull(sweep.snapshot(1001L))
        sweep.invalidate()
        assertNull(sweep.snapshot(1002L))
    }

    @Test
    fun completedFullRangeScanCanRankAcrossBands() {
        val full = Spectrum(5300.0, 0.5, FloatArray(1401), emptyList(), scanComplete = true)
        val low = Channels.of('L').first()
        val race = Channels.of('R').first()
        val pick = ChannelRecommendation.best(full, hdzero = false,
            candidateChannels = listOf(low, race), region = RecommendationRegion.ALL)
        assertNotNull(pick)
        assertTrue(pick!!.channel == low || pick.channel == race)
    }

    @Test
    fun scannedHdZeroTargetRemainsEligibleOnItsOwnChannel() {
        val target = Found(5880.0, "R7", 18f, "HDZero", hdz = true)
        val pick = ChannelRecommendation.best(
            spectrum = spectrum(sweeps = 0, scanComplete = true),
            hdzero = true,
            scanPilots = listOf(target),
            region = RecommendationRegion.ALL,
            selectedHdzTargetMhz = 5880,
        )
        assertNotNull(pick)
        assertEquals(5880, pick!!.channel.mhz)
    }

    @Test
    fun secondHdZeroPilotOnTheSelectedTargetsChannelIsNotExempted() {
        val selected = Found(5880.0, "selected R7", 18f, "HDZero", hdz = true)
        val second = Found(5884.0, "second transmitter", 16f, "HDZero", hdz = true)
        val targetChannel = HdzBand.RACEBAND.channels.first { it.mhz == 5880 }
        assertTrue(InTheWay.hasPilot(targetChannel, true, listOf(selected, second), selectedTargetMhz = 5880))
        val pick = ChannelRecommendation.best(
            spectrum = spectrum(sweeps = 0, scanComplete = true),
            hdzero = true,
            scanPilots = listOf(selected, second),
            region = RecommendationRegion.ALL,
            selectedHdzTargetMhz = 5880,
        )
        assertTrue("The second transmitter must keep R7 occupied", pick?.channel?.mhz != 5880)
    }

    @Test
    fun recommendationCombinesScanPilotsAndMeasuredCarrierHumps() {
        val carrier = Carrier(5769.0, 20.0, 30f)
        val scanPilot = Found(5806.0, "scan pilot", 18f, "PAL")
        val pick = ChannelRecommendation.best(
            spectrum = spectrum(carriers = listOf(carrier)),
            hdzero = false,
            scanPilots = listOf(scanPilot),
            region = RecommendationRegion.ALL,
        )
        assertNotNull(pick)
        assertTrue("Measured carrier must keep R4 from winning", pick!!.channel.mhz != 5769)
        assertTrue("Scan-found pilot must keep an overlapping channel from winning", pick.channel.mhz != 5806)
    }

    @Test
    fun incompleteGlobalCoverageBlocksRecommendationEvenWhenScanFindsAPilot() {
        val partial = Spectrum(5635.0, 1.0, FloatArray(321), emptyList(), scanComplete = true)
        val pilot = Found(5806.0, "scan pilot", 18f, "PAL")
        val pick = ChannelRecommendation.best(
            spectrum = partial,
            hdzero = false,
            scanPilots = listOf(pilot),
            region = RecommendationRegion.ALL,
        )
        assertNull("An unmeasured Lowband candidate could be cleaner, so no global winner is valid", pick)
    }

    @Test
    fun staleActiveSweepSignalStillExcludesItsChannelFromRecommendation() {
        val activeWifi = Signal(5722.0, 5742.0, SignalKind.WIFI, "Wi-Fi 149", active = true)
        val pilot = Found(5806.0, "scan pilot", 18f, "PAL")
        val pick = ChannelRecommendation.best(
            spectrum = spectrum(sweeps = 0, scanComplete = true),
            hdzero = false,
            scanPilots = listOf(pilot),
            region = RecommendationRegion.ALL,
            candidateChannels = Channels.of('R'),
            knownSignals = listOf(activeWifi),
        )
        assertNotNull(pick)
        assertTrue("The channel overlapped by a still-active Wi-Fi signal must not win", pick!!.channel.mhz != 5732)
    }

    @Test
    fun completedScanRankingUsesClearanceRatherThanTheDbEquivalenceWindow() {
        val pilots = listOf(
            Found(5769.0, "nearby", 20f, "PAL"),
            Found(5843.0, "other", 20f, "PAL"),
        )
        val pick = ChannelRecommendation.best(
            spectrum = spectrum(sweeps = 0, scanComplete = true), hdzero = false, scanPilots = pilots, region = RecommendationRegion.ALL,
        )
        assertNotNull(pick)
        assertTrue(pick!!.channel.mhz != 5769 && pick.channel.mhz != 5843)
    }

    @Test
    fun missingLowbandCoverageBlocksGlobalRecommendation() {
        val partial = Spectrum(5635.0, 1.0, FloatArray(321), emptyList(), scanComplete = true)
        val pilot = Found(5806.0, "scan pilot", 18f, "PAL")
        val pick = ChannelRecommendation.best(
            partial, false, scanPilots = listOf(pilot), region = RecommendationRegion.ALL,
        )
        assertNull("Global ranking must wait until every eligible channel has measured coverage", pick)
    }
    @Test
    fun completedRawScanCanRecommendAndUnclassifiedCarriersCountAsOccupied() {
        val raw = Spectrum(5300.0, 0.5, FloatArray(1401) { 0f },
            listOf(Carrier(5732.0, 14.0, 24f)), scanComplete = true)
        val candidates = Channels.of('R')
        val best = ChannelRecommendation.best(raw, hdzero = false, candidateChannels = candidates)
        assertNotNull(best)
        assertTrue(best!!.channel.name != "R3")
        assertEquals(Rating.BAD, ChannelRecommendation.rawRating(raw, candidates.first { it.name == "R3" }, false))
        val onlyOccupied = ChannelRecommendation.best(raw, hdzero = false,
            candidateChannels = listOf(candidates.first { it.name == "R3" }))
        assertNotNull("An unclassified carrier is penalized, not treated as a hard exclusion", onlyOccupied)
        assertEquals("R3", onlyOccupied!!.channel.name)
    }

}
