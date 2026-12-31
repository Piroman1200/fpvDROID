package com.fpvdroid.app

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Channel tile rating: BEST is the unchanged legacy green star when no interference is known; TAKEN is an orange dot for lesser interference (idle Wi-Fi,
 * adapter blind spot or clock line); BAD is a red cross for an active transmitter overlapping the channel.
 */
enum class Rating { BEST, FAIR, TAKEN, BAD, RECOMMENDED }

/**
 * What is in the way on a channel. The desktop app shares the RF interference limits (desktop/app/channels.h),
 * but its legacy tile rating is not the Android full-spectrum recommendation: the recommender, scan-pilot cross and
 * single-winner BEST mark are Android-only for now.
 *
 * What the adapter does by itself, an RTL8812BU, is the same everywhere and known beforehand:
 *  - Its blind spot, where it is tuned to, on whole 5 MHz (native/dsp/dc_restore.h, hdz/resample.h).
 *    HDZero is tuned as near its channel as can be. One on whole 5 MHz has it in the signal's empty middle, where it takes
 *    nothing, any other on its data. That is mostly made good: of the picture's cells 0.10 to 0.14 % are still wrong on a
 *    strong signal, and 4 to 14 blocks of a picture stand out.
 *    Analog is tuned beside the picture, clear of it, at 40 MS/s with Tune beside the channel. Else ([on], beside) it is in
 *    the picture, at the brightness it falls on. MEASURED on the flight of 2026-12-24 as 20 MS/s would have it, for a
 *    channel so many MHz over the tuning, as grey levels (of 255) off along the picture's left edge, as it comes | with
 *    Blind spot repair, two strong recordings: +1 14.5 to 17.6 | 1.7 to 7.7; 0 4 to 5 | 1 to 2; -1 2 to 4 | 1 to 3; 2 either
 *    way 2 to 5 | 1. (1 MHz under the carrier is black: from -0.9 to -1.2 in 18 of 20 recordings of several VTXs.) On weak
 *    ones, where nothing is repaired, a picture for 1 to 2 % less of the time at 0 and -1, and as long at 2 and +1.
 *  - Its clock's line, on every multiple of 40 MHz (native/dsp/adapter_lines.h).
 *    A weak analog picture may be taken for it if it is near the carrier. It is taken off the samples. MEASURED on the same
 *    flight (8 recordings, a picture for so much of the time): with a line put in 0, 3 and -3 MHz from the carrier 80.5,
 *    82.3 and 81.5 %, with none 79.5 to 82.5. So here this is what to go by when nothing else tells two channels apart.
 *    In HDZero it stays in, and lies on one carrier of the band's; in the empty middle it is gone with the blind spot.
 *    MEASURED at the size real recordings have it (1.5 to 3 counts), on a strong signal: up to 0.05 to 0.09 % of the cells,
 *    so about half of what the blind spot costs.
 *
 * What others do is known from a sweep, as far as the radio recognised it on the air ([Signal]): Wi-Fi and digital video.
 * Analog video is not marked, as the radio cannot tell the user's own from another pilot's.
 */
sealed interface InTheWay {
    /** Wi-Fi or digital video: in use, or a Wi-Fi network that is idle now. */
    data class OnAir(val signal: Signal) : InTheWay
    /** The line of the adapter's clock, at [mhz]. */
    data class ClockLine(val mhz: Int) : InTheWay
    data object BlindSpot : InTheWay

    companion object {
        // (the desktop's are held against these: desktop/tests/channels_tests.cpp reads them here)
        private const val CLOCK_MHZ = 40
        /** The clock's line this near an analog channel is in its picture's way. */
        private const val CLOCK_REACH_MHZ = 4
        /** ... and in an HDZero signal's: its carriers go so far either side of the channel. */
        private const val CLOCK_REACH_HDZERO_MHZ = 11
        private const val TUNING_STEP_MHZ = 5
        /** An analog channel this far from where the adapter is tuned has the blind spot where it shows least. */
        private const val BLIND_SPOT_CLEAR_MHZ = 2
        /** A signal takes so much either side of its channel. */
        private const val ANALOG_HALF_MHZ = 9.0
        private const val HDZERO_HALF_MHZ = 13.5

        /**
         * On the channel at [mhz], watched as HDZero ([hdzero]) or analog, with [heard] on the air; null: nothing known.
         * [beside]: analog is tuned beside the channel ([MenuState.tunesBeside]).
         */
        fun on(mhz: Int, hdzero: Boolean, beside: Boolean, heard: List<Signal>): InTheWay? {
            val half = if (hdzero) HDZERO_HALF_MHZ else ANALOG_HALF_MHZ
            // (HDZero on this very channel is what is looked for there; on the one next to it, it is in the way)
            val there = heard.filter {
                it.loMhz < mhz + half && it.hiMhz > mhz - half && !(hdzero && HdzBand.channelOf(it)?.mhz == mhz)
            }
            val off = abs(mhz - nearest(mhz, TUNING_STEP_MHZ))   // from where the adapter is tuned, unless beside it
            val blind = if (hdzero) off != 0 else !beside && off < BLIND_SPOT_CLEAR_MHZ
            val clock = nearest(mhz, CLOCK_MHZ)
            val clocked = if (hdzero) clock != mhz && abs(mhz - clock) <= CLOCK_REACH_HDZERO_MHZ
                else abs(mhz - clock) <= CLOCK_REACH_MHZ
            return there.firstOrNull { it.active }?.let(::OnAir)
                ?: BlindSpot.takeIf { blind }
                ?: ClockLine(clock).takeIf { clocked }
                ?: there.firstOrNull()?.let(::OnAir)
        }

        private fun nearest(mhz: Int, step: Int) = (mhz.toDouble() / step).roundToInt() * step

        /** A scan-found analog or HDZero transmitter overlaps this channel's occupied bandwidth. */
        fun hasPilot(ch: Channel, hdzero: Boolean, pilots: List<Found>, selectedTargetMhz: Int? = null): Boolean {
            val half = if (hdzero) HDZERO_HALF_MHZ else ANALOG_HALF_MHZ
            return pilots.any { pilot ->
                // Only the frequency-matched HDZero transmitter being followed is allowed on its own channel.
                val selectedTarget = hdzero && pilot.hdz && selectedTargetMhz != null &&
                    kotlin.math.abs(pilot.mhz - selectedTargetMhz) <= 1.0 &&
                    HdzBand.channelAt(pilot.mhz, Channels.SAME_CHANNEL_MHZ)?.mhz == ch.mhz
                if (selectedTarget) false
                else {
                    val otherHalf = if (pilot.hdz) HDZERO_HALF_MHZ else ANALOG_HALF_MHZ
                    pilot.mhz + otherHalf > ch.mhz - half && pilot.mhz - otherHalf < ch.mhz + half
                }
            }
        }

        fun rating(inTheWay: InTheWay?): Rating = when {
            inTheWay == null -> Rating.BEST
            inTheWay is OnAir && inTheWay.signal.active -> Rating.BAD
            else -> Rating.TAKEN
        }
    }
}

/**
 * What the last sweep recognised on the air, kept for the Channel tab: the radio is asked for it only while the Spectrum
 * tab shows. Good for [KEEP_MS] after the sweep's end: by then who was flying may have landed.
 */
class LastSweep {
    private var last: Spectrum? = null
    private var at = 0L   // when it was still being swept (ms)

    /**
     * [spectrum], as it is at [now] (ms). Kept once the sweep has been over all of it: until then the sweep before knows
     * more. A new scan generation is distinct evidence even when its bins are identical to the last scan.
     */
    fun note(spectrum: Spectrum, now: Long) {
        if ((spectrum.sweeps == 0 && !spectrum.scanComplete) || spectrum.empty) return
        val previous = last
        // UI polling is not a new measurement. Keep the original age and object identity while the
        // retained snapshot is unchanged; ChannelPage can then cache its recommendation by snapshot.
        if (previous != null && previous.firstMhz == spectrum.firstMhz &&
            previous.binMhz == spectrum.binMhz && previous.sweeps == spectrum.sweeps &&
            previous.scanComplete == spectrum.scanComplete && previous.scanGeneration == spectrum.scanGeneration &&
            previous.db.contentEquals(spectrum.db) &&
            previous.carriers == spectrum.carriers && previous.signals == spectrum.signals) return
        last = spectrum
        at = now
    }

    /** Drop all previous evidence when a new or interrupted scan starts. */
    fun invalidate() {
        last = null
        at = 0L
    }

    /** What was on the air by the last sweep; null: none lately that went over all of [channels]. */
    fun over(channels: List<Channel>, now: Long): List<Signal>? {
        val s = last?.takeIf { now - at < KEEP_MS } ?: return null
        val end = s.firstMhz + s.binMhz * s.db.size
        return s.signals.takeIf { channels.all { it.mhz > s.firstMhz && it.mhz < end } }
    }

    /** A recent complete spectrum snapshot; leaving Spectrum stops refreshes, so old recommendations expire. */
    fun snapshot(now: Long): Spectrum? = last?.takeIf {
        now - at < RECOMMENDATION_KEEP_MS && (it.sweeps > 0 || it.scanComplete) && !it.empty
    }

    companion object {
        const val KEEP_MS = 600_000L
        const val RECOMMENDATION_KEEP_MS = KEEP_MS
    }
}
