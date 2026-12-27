package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class BetaflightVtxBandTest {
    @Test
    fun buildsBandLookupRequest() {
        assertArrayEquals(
            byteArrayOf('$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(), 1, 137.toByte(), 2, 0x8A.toByte()),
            BetaflightVtxBand.requestFrame(2),
        )
        assertNull(BetaflightVtxBand.requestFrame(0))
        assertNull(BetaflightVtxBand.requestFrame(9))
    }

    @Test
    fun parsesBandNameLetterFactoryFlagAndChannelFrequencies() {
        val band = BetaflightVtxBand.parse(byteArrayOf(
            2, 4, 'R'.code.toByte(), 'A'.code.toByte(), 'C'.code.toByte(), 'E'.code.toByte(),
            'R'.code.toByte(), 1, 3,
            0x1A, 0x16, // 5658 MHz
            0x3F, 0x16, // 5695 MHz
            0x64, 0x16, // 5732 MHz
        ))!!

        assertEquals(2, band.index)
        assertEquals("RACE", band.name)
        assertEquals('R', band.letter)
        assertTrue(band.isFactory)
        assertEquals(listOf(5658, 5695, 5732), band.frequenciesMhz)
        assertEquals(5695, band.frequencyFor(2))
        assertNull(band.frequencyFor(0))
        assertNull(band.frequencyFor(4))
    }

    @Test
    fun rejectsMalformedCountsAndFrequencies() {
        assertNull(BetaflightVtxBand.parse(byteArrayOf(2, 4, 82, 65, 67, 69, 82, 1, 3, 0x1A, 0x16)))
        assertNull(BetaflightVtxBand.parse(byteArrayOf(
            2, 4, 82, 65, 67, 69, 82, 1, 1, 0x01, 0x00,
        )))
        assertNull(BetaflightVtxBand.parse(byteArrayOf(
            9, 4, 82, 65, 67, 69, 82, 1, 1, 0x1A, 0x16,
        )))
    }
}
