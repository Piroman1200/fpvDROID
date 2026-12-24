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

    @Test fun deviceIsLeftAndVtxRightIsSilent() {
        assertArrayEquals(shortArrayOf(16383, 0, -16383, 0, 8191, 0), route(DvrAudioSource.DEVICE))
    }

    @Test fun monoVtxIsRoutedOnlyToRight() {
        assertArrayEquals(shortArrayOf(0, 16383, 0, -16383, 0, 8191), route(DvrAudioSource.VTX))
    }

    @Test fun bothSourcesRemainInSeparateStereoChannels() {
        assertArrayEquals(shortArrayOf(16383, 16383, -16383, -16383, 8191, 8191), route(DvrAudioSource.BOTH))
    }

    @Test fun missingDeviceSamplesAreSilenceOnlyOnLeft() {
        val output = ShortArray(6)
        interleaveDvrAudio(device, vtx, 1, DvrAudioSource.BOTH, 1f, 1f, output)
        assertArrayEquals(shortArrayOf(16383, 16383, 0, -16383, 0, 8191), output)
    }
}
