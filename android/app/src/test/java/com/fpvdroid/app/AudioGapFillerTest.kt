package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioGapFillerTest {
    @Test fun fillsNearSilentGapFromRecentAudio() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        val history = FloatArray(100) { if (it % 2 == 0) 0.2f else -0.2f }
        filler.process(history, history.size, enabled = true)

        val gap = FloatArray(100)
        filler.process(gap, gap.size, enabled = true)

        assertTrue(gap.any { kotlin.math.abs(it) > 0.01f })
    }

    @Test fun stopsFillingImmediatelyWhenRealAudioReturns() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        filler.process(FloatArray(100) { 0.2f }, 100, enabled = true)

        val gap = FloatArray(100)
        filler.process(gap, gap.size, enabled = true)
        assertTrue(gap.any { kotlin.math.abs(it) > 0.01f })

        val resumedAudio = FloatArray(100) { if (it % 2 == 0) 0.15f else -0.15f }
        filler.process(resumedAudio, resumedAudio.size, enabled = true)
        assertEquals(0.15f, resumedAudio[0], 0.0001f)
        assertEquals(-0.15f, resumedAudio[1], 0.0001f)

        val nextGap = FloatArray(100)
        filler.process(nextGap, nextGap.size, enabled = true)
        assertTrue(nextGap.any { kotlin.math.abs(it) > 0.01f })
    }

    @Test fun doesNotFillWhenDisabled() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        val history = FloatArray(100) { 0.2f }
        filler.process(history, history.size, enabled = true)

        val gap = FloatArray(100)
        filler.process(gap, gap.size, enabled = false)

        assertTrue(gap.all { it == 0f })
    }

    @Test fun passesStaticNoiseInsteadOfLoopingIt() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        val noise = FloatArray(100) { if (it % 2 == 0) 0.03f else -0.03f }
        filler.process(noise, noise.size, enabled = true)

        val next = FloatArray(100) { if (it % 2 == 0) 0.02f else -0.02f }
        filler.process(next, next.size, enabled = true)

        assertEquals(0.02f, next[0], 0.0001f)
        assertEquals(-0.02f, next[1], 0.0001f)
    }

    @Test fun stopsFillingAfterOneSecond() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        val history = FloatArray(100) { 0.2f }
        filler.process(history, history.size, enabled = true)

        val gap = FloatArray(1_000)
        filler.process(gap, gap.size, enabled = true)
        val tail = FloatArray(100)
        filler.process(tail, tail.size, enabled = true)

        assertTrue(tail.all { it == 0f })
    }

    @Test fun resetDropsHistoryFromPreviousChannel() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        filler.process(FloatArray(100) { 0.2f }, 100, enabled = true)
        filler.reset()

        val gap = FloatArray(100)
        filler.process(gap, gap.size, enabled = true)

        assertTrue(gap.all { it == 0f })
    }

    @Test fun waitsUntilEnoughRealAudioHasBeenSeen() {
        val filler = AudioGapFiller(sampleRate = 1_000, historyMs = 100, maxGapMs = 1_000)
        filler.process(FloatArray(10) { 0.2f }, 10, enabled = true)

        val gap = FloatArray(20)
        filler.process(gap, gap.size, enabled = true)

        assertTrue(gap.all { it == 0f })
    }
}
