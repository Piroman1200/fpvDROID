package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class BetaflightVtxConfigTest {
    @Test
    fun buildsReadOnlyMspV1Request() {
        assertArrayEquals(
            byteArrayOf('$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(), 0, 88, 88),
            BetaflightVtxConfig.requestFrame(),
        )
    }

    @Test
    fun parsesCurrentVtxStateAndTableCounts() {
        val payload = byteArrayOf(
            3, 4, 6, 2, 1, 0xA1.toByte(), 0x16, 1, 2, 0x58, 0x16,
            1, 5, 8, 3,
        )
        val config = BetaflightVtxConfig.parse(payload)!!

        assertEquals(3, config.deviceType)
        assertEquals(4, config.bandIndex)
        assertEquals(6, config.channelIndex)
        assertEquals(2, config.powerIndex)
        assertTrue(config.pitMode)
        assertEquals(5793, config.frequencyMhz)
        assertTrue(config.deviceReady)
        assertEquals(2, config.lowPowerDisarm)
        assertEquals(5720, config.pitModeFrequencyMhz)
        assertEquals(true, config.vtxTableAvailable)
        assertEquals(5, config.bandCount)
        assertEquals(8, config.channelCount)
        assertEquals(3, config.powerLevelCount)
    }

    @Test
    fun acceptsOlderPayloadWithoutTableMetadata() {
        val config = BetaflightVtxConfig.parse(ByteArray(11))!!
        assertNull(config.vtxTableAvailable)
        assertNull(config.bandCount)
        assertNull(config.channelCount)
        assertNull(config.powerLevelCount)
    }

    @Test
    fun doesNotInventTableCountsWhenTableIsUnavailable() {
        val payload = ByteArray(15).apply { this[11] = 0 }
        val config = BetaflightVtxConfig.parse(payload)!!
        assertEquals(false, config.vtxTableAvailable)
        assertNull(config.bandCount)
        assertNull(config.channelCount)
        assertNull(config.powerLevelCount)
    }

    @Test
    fun rejectsTruncatedPayloads() {
        for (size in 0 until BetaflightVtxConfig.MIN_PAYLOAD_SIZE) {
            assertNull(BetaflightVtxConfig.parse(ByteArray(size)))
        }
    }
}
