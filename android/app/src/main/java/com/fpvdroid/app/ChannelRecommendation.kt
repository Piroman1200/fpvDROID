package com.fpvdroid.app

import kotlin.math.abs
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
        private const val MIN_COVERAGE = 0.65
        private const val MAX_INTERFERENCE_PENALTY_DB = 36.0

        fun best(spectrum: Spectrum?, hdzero: Boolean): ChannelRecommendation? {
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
            return candidates.mapNotNull { (candidateBand, channel) ->
                // Use the wider HDZero occupied bandwidth as the conservative case: a channel that is
                // clean for 27 MHz is also safe for the narrower 540p mode.
                val width = if (hdzero) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ
                val score = score(spectrum, channel.mhz.toDouble(), width) ?: return@mapNotNull null
                ChannelRecommendation(channel, candidateBand, score)
            }.minWithOrNull(compareBy<ChannelRecommendation> { it.scoreDb }
                .thenBy { it.channel.mhz })
        }

        /** Null means the sweep has not measured enough of this channel to make a defensible recommendation. */
        internal fun score(spectrum: Spectrum, centreMhz: Double, widthMhz: Double): Double? {
            val lo = centreMhz - widthMhz / 2.0
            val hi = centreMhz + widthMhz / 2.0
            var powerSum = 0.0
            var sampleCount = 0
            for (i in spectrum.db.indices) {
                val frequency = spectrum.firstMhz + i * spectrum.binMhz
                val value = spectrum.db[i]
                if (frequency >= lo && frequency <= hi && value.isFinite()) {
                    powerSum += 10.0.pow(value.toDouble() / 10.0)
                    sampleCount++
                }
            }
            val expected = (widthMhz / spectrum.binMhz).toInt().coerceAtLeast(1)
            if (sampleCount < (expected * MIN_COVERAGE).toInt().coerceAtLeast(1)) return null

            // The spectrum bins are dB above the measured floor. Average in linear power so a single
            // narrow spike cannot be hidden by averaging its dB value with quiet bins.
            val meanPower = powerSum / sampleCount
            val noiseScore = 10.0 * log10(meanPower.coerceAtLeast(1e-12))

            var penalty = 0.0
            for (signal in spectrum.signals) {
                val overlap = overlapFraction(lo, hi, signal.loMhz, signal.hiMhz)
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
                val overlap = overlapFraction(lo, hi, carrierLo, carrierHi)
                if (overlap > 0.0) {
                    val strength = (carrier.snrDb.toDouble() / 30.0).coerceIn(0.15, 1.0)
                    penalty += 14.0 * overlap * strength
                }
            }
            return noiseScore + penalty.coerceAtMost(MAX_INTERFERENCE_PENALTY_DB)
        }

        private fun overlapFraction(aLo: Double, aHi: Double, bLo: Double, bHi: Double): Double {
            val overlap = (minOf(aHi, bHi) - maxOf(aLo, bLo)).coerceAtLeast(0.0)
            return overlap / (aHi - aLo).coerceAtLeast(1e-9)
        }
    }
}
