package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A long-press selects the exact channel tile without starting an uncoordinated SDR retune. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = AppHarness.PHONE, shadows = [RecordingUsbManager::class])
class ChannelLongPressTest : MenuScenarioSteps() {
    @Test
    fun longPressSelectsExactBandAndChannelWithoutRetuningReceiver() {
        running()
        val target = tile("F3")
        val watchCallsBefore = fake.radioCalls().count { it.name == "watch" }

        assertTrue(target.performLongClick())

        assertEquals('F', savedSettings().band)
        assertEquals(target.channel!!.mhz, savedSettings().channelMhz)
        assertEquals(watchCallsBefore, fake.radioCalls().count { it.name == "watch" })
    }
}
