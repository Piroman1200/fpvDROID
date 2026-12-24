package com.fpvdroid.app

import org.junit.Assert.assertTrue
import org.junit.Test

class VtxAudioPlayerTest {
    @Test fun positiveBacklogSlowsAudioProduction() {
        assertTrue(audioRateCorrectionPpm(3_360, 2_880, 0.0) < 0f)
    }

    @Test fun negativeBacklogSpeedsAudioProduction() {
        assertTrue(audioRateCorrectionPpm(2_400, 2_880, 0.0) > 0f)
    }

    @Test fun integralCorrectionHasTheSameFeedbackDirection() {
        assertTrue(audioRateCorrectionPpm(3_360, 2_880, 100.0) < 0f)
        assertTrue(audioRateCorrectionPpm(2_400, 2_880, -100.0) > 0f)
    }

    @Test fun correctionIsBounded() {
        assertTrue(audioRateCorrectionPpm(Int.MAX_VALUE, 2_880, -500.0) >= -500f)
        assertTrue(audioRateCorrectionPpm(Int.MIN_VALUE, 2_880, 500.0) <= 500f)
    }
}
