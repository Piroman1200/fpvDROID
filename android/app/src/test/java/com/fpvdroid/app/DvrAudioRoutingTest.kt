package com.fpvdroid.app

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class DvrAudioRoutingTest {
    private val device = shortArrayOf(16384, -16384, 8192)
    private val vtx = floatArrayOf(0.5f, -0.5f, 0.25f)

    private fun route(source: DvrAudioSource): ShortArray =
        ShortArray(6).also { interleaveDvrAudio(device, vtx, device.size, source, 1f, 1f, it) }

    @Test fun offWritesSilenceToBothChannels() {
        assertArrayEquals(shortArrayOf(0, 0, 0, 0, 0, 0), route(DvrAudioSource.OFF))
    }

    @Test fun deviceSelectionDuplicatesMonoDeviceToBothChannels() {
        assertArrayEquals(shortArrayOf(16384, 16384, -16383, -16383, 8192, 8192), route(DvrAudioSource.DEVICE))
    }

    @Test fun vtxSelectionDuplicatesMonoVtxToBothChannels() {
        assertArrayEquals(shortArrayOf(16384, 16384, -16383, -16383, 8192, 8192), route(DvrAudioSource.VTX))
    }

    @Test fun bothSourcesRemainInSeparateStereoChannels() {
        assertArrayEquals(shortArrayOf(16384, 16384, -16383, -16383, 8192, 8192), route(DvrAudioSource.BOTH))
    }

    @Test fun missingDeviceSamplesAreSilenceInBothChannelsWhenDeviceIsSelected() {
        val output = ShortArray(6)
        interleaveDvrAudio(device, vtx, 1, DvrAudioSource.DEVICE, 1f, 1f, output)
        assertArrayEquals(shortArrayOf(16384, 16384, 0, 0, 0, 0), output)
    }
}
