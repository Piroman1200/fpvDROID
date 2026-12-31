package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletedScanEvidenceTest {
    private fun spectrum(complete: Boolean = true, generation: Long = 1L) = Spectrum(
        firstMhz = 5300.0,
        binMhz = 0.5,
        db = FloatArray(1401) { 0f },
        carriers = listOf(Carrier(5769.0, 10.0, 12f)),
        scanComplete = complete,
        scanGeneration = generation,
    )

    @Test
    fun completedEvidenceSurvivesAFollowingScanAndStop() {
        val evidence = CompletedScanEvidence()
        val pilot = Found(5769.0, "R8", 18f, "PAL")
        assertTrue(evidence.replace(spectrum(), listOf(pilot), 100L))
        assertNotNull(evidence.current(101L))
        assertEquals(5769.0, evidence.current(101L)!!.pilots.single().mhz, 0.0)
    }

    @Test
    fun incompleteOrInterruptedPassCannotReplaceCompletedEvidence() {
        val evidence = CompletedScanEvidence()
        assertTrue(evidence.replace(spectrum(), emptyList(), 100L))
        assertFalse(evidence.replace(spectrum(complete = false, generation = 2L), emptyList(), 200L))
        assertEquals(1L, evidence.current(200L)!!.spectrum.scanGeneration)
    }

    @Test
    fun newerCompletedPassAtomicallyReplacesSpectrumAndPilots() {
        val evidence = CompletedScanEvidence()
        assertTrue(evidence.replace(spectrum(), listOf(Found(5769.0, "R8", 18f, "PAL")), 100L))
        assertTrue(evidence.replace(spectrum(generation = 2L), listOf(Found(5806.0, "F4", 20f, "PAL")), 200L))
        val current = evidence.current(200L)!!
        assertEquals(2L, current.spectrum.scanGeneration)
        assertEquals(5806.0, current.pilots.single().mhz, 0.0)
    }

    @Test
    fun evidenceExpiresAfterTenMinutesAndCanBeClearedOnDisconnect() {
        val evidence = CompletedScanEvidence()
        assertTrue(evidence.replace(spectrum(), emptyList(), 100L))
        assertNotNull(evidence.current(100L + CompletedScanEvidence.KEEP_MS))
        assertNull(evidence.current(101L + CompletedScanEvidence.KEEP_MS))
        assertTrue(evidence.replace(spectrum(generation = 2L), emptyList(), 20_000L))
        evidence.clear()
        assertNull(evidence.current(20_001L))
    }

    @Test
    fun livePilotsAreAddedToSavedOnesWithoutDuplicates() {
        val saved = listOf(Found(5769.0, "R4", 18f, "PAL"), Found(5806.0, "R5", 15f, "PAL"))
        val live = listOf(Found(5770.0, "R4", 20f, "PAL"), Found(5917.0, "R8", 12f, "PAL"))
        assertEquals(listOf(5770.0, 5917.0, 5806.0), combinedPilots(live, saved).map { it.mhz })
    }

    @Test
    fun savedSpectrumOwnsItsRawBins() {
        val evidence = CompletedScanEvidence()
        val source = spectrum()
        assertTrue(evidence.replace(source, emptyList(), 100L))
        source.db[0] = 99f
        assertEquals(0f, evidence.current(100L)!!.spectrum.db[0], 0f)
    }
}
