package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class BetaflightVtxCommandTest {
    private val current = BetaflightVtxConfig(
        deviceType = 3,
        bandIndex = 1,
        channelIndex = 1,
        powerIndex = 2,
        pitMode = true,
        frequencyMhz = 5865,
        deviceReady = true,
        lowPowerDisarm = 1,
        pitModeFrequencyMhz = 5800,
        vtxTableAvailable = true,
        bandCount = 5,
        channelCount = 8,
        powerLevelCount = 4,
    )

    @Test
    fun buildsApi142ExtendedBandChannelCommandAndPreservesOtherVtxSettings() {
        val frame = BetaflightVtxCommand.setBandChannelFrame(
            current, apiMajor = 1, apiMinor = 42,
            bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        )!!

        assertArrayEquals(
            byteArrayOf(
                '$'.code.toByte(), 'M'.code.toByte(), '<'.code.toByte(),
                11, 89,
                10, 0,       // legacy encoded band 2 / channel 3
                2, 1, 1,     // preserve power, pit mode, low-power-disarm
                0xA8.toByte(), 0x16, // preserve pit-mode frequency: 5800 MHz
                2, 3,        // API 1.42 explicit 1-based band/channel
                0x6C, 0x16,  // 5740 MHz
                0x9F.toByte(), // MSPv1 XOR checksum
            ),
            frame,
        )
    }

    @Test
    fun rejectsApiBefore142BecauseItCannotUseExplicitBandChannelFields() {
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            current, apiMajor = 1, apiMinor = 41,
            bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        ))
    }

    @Test
    fun rejectsTargetsOutsideTheAvailableVtxTable() {
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            current, 1, 42, bandIndex = 6, channelIndex = 3, frequencyMhz = 5740,
        ))
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            current, 1, 42, bandIndex = 2, channelIndex = 9, frequencyMhz = 5740,
        ))
        val noTable = current.copy(vtxTableAvailable = false)
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            noTable, 1, 42, bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        ))
        val notReady = current.copy(deviceReady = false)
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            notReady, 1, 42, bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        ))
        val unknownTable = current.copy(vtxTableAvailable = null)
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            unknownTable, 1, 42, bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        ))
    }

    @Test
    fun rejectsInvalidFrequencyAndUnknownTableCounts() {
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            current, 1, 42, bandIndex = 2, channelIndex = 3, frequencyMhz = 4999,
        ))
        val noChannel = current.copy(channelCount = 2)
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            noChannel, 1, 42, bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        ))
        val unknownCounts = current.copy(bandCount = null, channelCount = null)
        assertNull(BetaflightVtxCommand.setBandChannelFrame(
            unknownCounts, 1, 42, bandIndex = 2, channelIndex = 3, frequencyMhz = 5740,
        ))
    }
}
