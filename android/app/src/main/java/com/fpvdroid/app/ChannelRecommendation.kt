package com.fpvdroid.app

import kotlin.math.pow
import kotlin.math.log10

/**
 * A recommendation derived from a completed/partial spectrum sweep. The score is relative to the measured noise
 * floor: lower is cleaner. It evaluates the full occupied channel bandwidth, not only its centre frequency.
 */
internal data class ChannelRecommendation(
    val channel: Channel,
    val band: Char,
    val scoreDb: Double,
) {
    companion object {
        private const val ANALOG_WIDTH_MHZ = 20.0
        private const val HDZERO_WIDTH_MHZ = 27.0
        private const val GUARD_BAND_MHZ = 5.0
        private const val HYSTERESIS_DB = 2.0
        private const val MAX_INTERFERENCE_PENALTY_DB = 36.0

        fun best(spectrum: Spectrum?, hdzero: Boolean, previous: ChannelRecommendation? = null): ChannelRecommendation? {
            if (spectrum == null || spectrum.empty || spectrum.binMhz <= 0.0) return null
            val candidates = if (hdzero) {
                HdzBand.entries.flatMap { hdzBand ->
                    hdzBand.channels.map { channel -> channel.band to channel }
                }
            } else {
                Channels.bands.flatMap { (candidateBand, _) ->
                    Channels.of(candidateBand).map { channel -> candidateBand to channel }
                }
            }
            val ranked = candidates.mapNotNull { (candidateBand, channel) ->
                // Use the wider HDZero occupied bandwidth as the conservative case: a channel that is
                // clean for 27 MHz is also safe for the narrower 540p mode.
                val width = if (hdzero) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ
                val score = score(spectrum, channel.mhz.toDouble(), width) ?: return@mapNotNull null
                ChannelRecommendation(channel, candidateBand, score)
            }.sortedWith(compareBy<ChannelRecommendation> { it.scoreDb }
                // On an otherwise quiet spectrum prefer the commonly used Raceband/Fatshark channels,
                // rather than always selecting the lowest-frequency E-band candidate.
                .thenBy { bandPriority(it.band) }
                .thenBy { it.channel.mhz })
            val best = ranked.firstOrNull() ?: return null
            val old = previous?.let { prior ->
                ranked.firstOrNull { it.channel == prior.channel && it.band == prior.band }
            }
            // Avoid changing the displayed recommendation for insignificant sweep-to-sweep noise.
            return if (old != null && best !== old && best.scoreDb > old.scoreDb - HYSTERESIS_DB) old else best
        }

        /** Null means the sweep has not measured enough of this channel to make a defensible recommendation. */
        internal fun score(spectrum: Spectrum, centreMhz: Double, widthMhz: Double): Double? {
            val lo = centreMhz - widthMhz / 2.0
            val hi = centreMhz + widthMhz / 2.0
            var corePower = 0.0
            var coreCount = 0
            var firstCoreIndex = -1
            var lastCoreIndex = -1
            var guardPower = 0.0
            var guardCount = 0
            for (i in spectrum.db.indices) {
                val frequency = spectrum.firstMhz + i * spectrum.binMhz
                val value = spectrum.db[i]
                if (!value.isFinite()) continue
                val power = 10.0.pow(value.toDouble() / 10.0)
                when {
                    frequency >= lo && frequency <= hi -> {
                        corePower += power
                        coreCount++
                        if (firstCoreIndex < 0) firstCoreIndex = i
                        lastCoreIndex = i
                    }
                    frequency >= lo - GUARD_BAND_MHZ && frequency < lo ||
                        frequency > hi && frequency <= hi + GUARD_BAND_MHZ -> {
                        guardPower += power
                        guardCount++
                    }
                }
            }
            // A count alone can accept a one-sided or internally gapped sweep. Require measured bins to
            // reach both occupied-band edges (within half a bin) and form one uninterrupted run.
            if (firstCoreIndex < 0 || coreCount != lastCoreIndex - firstCoreIndex + 1) return null
            val firstCoreMhz = spectrum.firstMhz + firstCoreIndex * spectrum.binMhz
            val lastCoreMhz = spectrum.firstMhz + lastCoreIndex * spectrum.binMhz
            val halfBin = spectrum.binMhz / 2.0
            if (firstCoreMhz > lo + halfBin + 1e-9 || lastCoreMhz < hi - halfBin - 1e-9) return null

            // Average in linear power. Adjacent energy is included at a lower weight to account for
            // receiver desensitisation without treating it as fully in-channel interference.
            val meanPower = corePower / coreCount
            // A sweep edge can leave part (or all) of the guard band unmeasured. Treat missing
            // guard bins as having the channel's own average power, rather than zero: otherwise
            // edge channels get an artificial scoring advantage simply because fewer bins exist.
            val expectedGuardCount = 2 * kotlin.math.ceil(GUARD_BAND_MHZ / spectrum.binMhz).toInt()
            val missingGuardCount = (expectedGuardCount - guardCount).coerceAtLeast(0)
            val adjacentPower = (guardPower + missingGuardCount * meanPower) /
                (guardCount + missingGuardCount).coerceAtLeast(1)
            val noiseScore = 10.0 * log10((meanPower + adjacentPower * 0.25).coerceAtLeast(1e-12))

            var penalty = 0.0
            for (signal in spectrum.signals) {
                val overlap = overlapFraction(lo - GUARD_BAND_MHZ, hi + GUARD_BAND_MHZ, signal.loMhz, signal.hiMhz)
                if (overlap <= 0.0) continue
                // Active video and active Wi-Fi occupy airtime continuously. Idle Wi-Fi is only beacon
                // activity, but receives a smaller non-zero penalty because it may become busy at any time.
                val weight = when {
                    signal.kind == SignalKind.WIFI && !signal.active -> 4.0
                    signal.kind == SignalKind.WIFI -> 20.0
                    signal.active -> 24.0
                    else -> 5.0
                }
                penalty += weight * overlap
            }

            // Add carriers not already represented by a recognised signal span. This covers unclassified
            // transmitters while avoiding double-counting the radio's carrier and signal descriptions.
            for (carrier in spectrum.carriers) {
                val half = (carrier.widthMhz.takeIf { it > 0.0 } ?: 10.0) / 2.0
                val carrierLo = carrier.mhz - half
                val carrierHi = carrier.mhz + half
                if (spectrum.signals.any { overlapFraction(carrierLo, carrierHi, it.loMhz, it.hiMhz) > 0.5 }) continue
                val overlap = overlapFraction(lo - GUARD_BAND_MHZ, hi + GUARD_BAND_MHZ, carrierLo, carrierHi)
                if (overlap > 0.0) {
                    val strength = (carrier.snrDb.toDouble() / 30.0).coerceIn(0.15, 1.0)
                    penalty += 14.0 * overlap * strength
                }
            }
            return noiseScore + penalty.coerceAtMost(MAX_INTERFERENCE_PENALTY_DB)
        }

        private fun bandPriority(band: Char): Int = when (band) {
            'R' -> 0
            'F' -> 1
            'A' -> 2
            'B' -> 3
            'E' -> 4
            'L' -> 5
            else -> 6
        }

        private fun overlapFraction(aLo: Double, aHi: Double, bLo: Double, bHi: Double): Double {
            val overlap = (minOf(aHi, bHi) - maxOf(aLo, bLo)).coerceAtLeast(0.0)
            return overlap / (aHi - aLo).coerceAtLeast(1e-9)
        }
    }
}
