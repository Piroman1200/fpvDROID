package com.fpvdroid.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

/**
 * A recommendation derived from a recent spectrum sweep. Lower scores are cleaner; the score combines
 * measured noise, occupied-channel interference and conservative IMD collision estimates.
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
        // IMD is a planning hazard, not measured broadband noise. Keep it below direct co-channel occupancy,
        // but high enough that a modest noise-floor difference cannot attract the recommendation into a collision.
        private const val IMD_PENALTY_DB = 18.0
        private const val OCCUPIED_PENALTY_DB = 30.0

        private data class VideoPilot(val centreMhz: Double, val widthMhz: Double) {
            val loMhz get() = centreMhz - widthMhz / 2.0
            val hiMhz get() = centreMhz + widthMhz / 2.0
        }

        fun best(
            spectrum: Spectrum?,
            hdzero: Boolean,
            previous: ChannelRecommendation? = null,
            region: RecommendationRegion = RecommendationRegion.ALL,
        ): ChannelRecommendation? {
            if (spectrum == null || spectrum.empty || spectrum.sweeps <= 0 || spectrum.binMhz <= 0.0) return null
            val width = if (hdzero) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ
            val pilots = videoPilots(spectrum) // Build once per sweep, not once for every channel.
            val candidates = if (hdzero) {
                HdzBand.entries.flatMap { band -> band.channels.map { it.band to it } }
            } else {
                Channels.bands.flatMap { (band, _) -> Channels.of(band).map { band to it } }
            }
            val ranked = candidates.mapNotNull { (band, channel) ->
                val centre = channel.mhz.toDouble()
                if (region.minMhz != null && centre < region.minMhz) return@mapNotNull null
                if (region.maxMhz != null && centre > region.maxMhz) return@mapNotNull null
                // A hard exclusion is essential: a capped additive penalty must never let a co-channel or
                // IMD-unsafe candidate tie with an otherwise usable channel.
                if (!collisionFree(centre, width, pilots)) return@mapNotNull null
                val value = score(spectrum, centre, width, pilots) ?: return@mapNotNull null
                ChannelRecommendation(channel, band, value)
            }.sortedWith(compareBy<ChannelRecommendation> { it.scoreDb }
                .thenBy { bandPriority(it.band) }
                .thenBy { it.channel.mhz })
            val cleanest = ranked.firstOrNull() ?: return null

            // Treat scores within 2 dB as equivalent, then maximize minimum edge-to-edge clearance.
            // If clearance ties, prefer the quieter candidate (ascending score), not the noisier one.
            val preferred = if (pilots.isEmpty()) cleanest else {
                ranked.asSequence()
                    .filter { it.scoreDb <= cleanest.scoreDb + HYSTERESIS_DB }
                    .sortedWith(
                        compareByDescending<ChannelRecommendation> {
                            clearance(it.channel.mhz.toDouble(), width, pilots)
                        }.thenBy { it.scoreDb }
                            .thenBy { bandPriority(it.band) }
                            .thenBy { it.channel.mhz }
                    )
                    .firstOrNull() ?: cleanest
            }

            val old = previous?.let { prior ->
                ranked.firstOrNull { it.channel == prior.channel && it.band == prior.band }
            }
            // Keep the previous choice unless the new preferred choice improves its score by a full hysteresis window.
            return if (old != null && old !== preferred &&
                preferred.scoreDb > old.scoreDb - HYSTERESIS_DB) old else preferred
        }

        /** Null means the sweep did not measure the complete occupied channel width. */
        internal fun score(spectrum: Spectrum, centreMhz: Double, widthMhz: Double): Double? =
            score(spectrum, centreMhz, widthMhz, videoPilots(spectrum))

        private fun score(
            spectrum: Spectrum, centreMhz: Double, widthMhz: Double, pilots: List<VideoPilot>,
        ): Double? {
            if (!centreMhz.isFinite() || !widthMhz.isFinite() || widthMhz <= 0.0 ||
                !spectrum.binMhz.isFinite() || spectrum.binMhz <= 0.0) return null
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
                    (frequency >= lo - GUARD_BAND_MHZ && frequency < lo) ||
                        (frequency > hi && frequency <= hi + GUARD_BAND_MHZ) -> {
                        guardPower += power
                        guardCount++
                    }
                }
            }
            if (firstCoreIndex < 0 || coreCount != lastCoreIndex - firstCoreIndex + 1) return null
            val firstCoreMhz = spectrum.firstMhz + firstCoreIndex * spectrum.binMhz
            val lastCoreMhz = spectrum.firstMhz + lastCoreIndex * spectrum.binMhz
            val halfBin = spectrum.binMhz / 2.0
            if (firstCoreMhz > lo + halfBin + 1e-9 || lastCoreMhz < hi - halfBin - 1e-9) return null

            val meanPower = corePower / coreCount
            val expectedGuardCount = 2 * ceil(GUARD_BAND_MHZ / spectrum.binMhz).toInt()
            val missingGuardCount = (expectedGuardCount - guardCount).coerceAtLeast(0)
            val adjacentPower = (guardPower + missingGuardCount * meanPower) /
                (guardCount + missingGuardCount).coerceAtLeast(1)
            val noiseScore = 10.0 * log10((meanPower + adjacentPower * 0.25).coerceAtLeast(1e-12))

            var penalty = 0.0
            for (signal in spectrum.signals) {
                val overlap = overlapFraction(lo - GUARD_BAND_MHZ, hi + GUARD_BAND_MHZ, signal.loMhz, signal.hiMhz)
                if (overlap <= 0.0) continue
                val weight = when {
                    signal.kind == SignalKind.WIFI && !signal.active -> 4.0
                    signal.kind == SignalKind.WIFI -> 20.0
                    signal.active -> 24.0
                    else -> 5.0
                }
                penalty += weight * overlap
            }

            for (carrier in spectrum.carriers) {
                if (carrier.kind == SignalKind.WIFI) continue
                val half = (carrier.widthMhz.takeIf { it > 0.0 } ?: 10.0) / 2.0
                val carrierLo = carrier.mhz - half
                val carrierHi = carrier.mhz + half
                // Only an active recognized signal represents this carrier. An inactive/stale signal must
                // not suppress a carrier that is currently visible in the sweep.
                if (spectrum.signals.any {
                    it.active && it.kind != SignalKind.WIFI &&
                        overlapFraction(carrierLo, carrierHi, it.loMhz, it.hiMhz) > 0.5
                }) continue
                val overlap = overlapFraction(lo - GUARD_BAND_MHZ, hi + GUARD_BAND_MHZ, carrierLo, carrierHi)
                if (overlap > 0.0) {
                    val strength = (carrier.snrDb.toDouble() / 30.0).coerceIn(0.15, 1.0)
                    penalty += 14.0 * overlap * strength
                }
            }

            if (pilots.any { rangesOverlap(lo, hi, it.loMhz, it.hiMhz) }) {
                penalty += OCCUPIED_PENALTY_DB
            }
            if (completesImd(centreMhz, widthMhz, pilots)) {
                penalty += IMD_PENALTY_DB
            }
            return noiseScore + penalty.coerceAtMost(MAX_INTERFERENCE_PENALTY_DB)
        }

        /** Active non-Wi-Fi signal spans plus non-Wi-Fi carriers not represented by those spans. */
        private fun videoPilots(spectrum: Spectrum): List<VideoPilot> {
            val activeSignals = spectrum.signals.filter {
                it.active && it.kind != SignalKind.WIFI && it.hiMhz > it.loMhz
            }.map { VideoPilot((it.loMhz + it.hiMhz) / 2.0, it.hiMhz - it.loMhz) }
            val carriers = spectrum.carriers.filter { carrier ->
                carrier.kind != SignalKind.WIFI && carrier.widthMhz > 0.0 &&
                    spectrum.signals.none { signal ->
                        signal.active && signal.kind != SignalKind.WIFI &&
                            overlapFraction(
                                carrier.mhz - carrier.widthMhz / 2.0,
                                carrier.mhz + carrier.widthMhz / 2.0,
                                signal.loMhz, signal.hiMhz,
                            ) > 0.5
                    }
            }.map { VideoPilot(it.mhz, it.widthMhz) }
            return activeSignals + carriers
        }

        /**
         * Detect third-order products involving the candidate. Existing pilot pairs can place a product
         * inside the candidate; mixing the candidate with a pilot can also place a product inside another
         * active pilot. Victim occupied bandwidths, rather than a single centre-frequency tolerance,
         * determine whether the product collides.
         */
        private fun completesImd(candidateMhz: Double, candidateWidthMhz: Double, pilots: List<VideoPilot>): Boolean {
            if (pilots.size < 2) return false
            val candidateLo = candidateMhz - candidateWidthMhz / 2.0
            val candidateHi = candidateMhz + candidateWidthMhz / 2.0

            // A third-order product has its own occupied bandwidth. For 2*f1-f2, the
            // resulting interval is [2*f1.low-f2.high, 2*f1.high-f2.low].
            for (i in pilots.indices) {
                for (j in pilots.indices) {
                    if (i == j) continue
                    val first = pilots[i]
                    val second = pilots[j]
                    val productLo = 2.0 * first.loMhz - second.hiMhz
                    val productHi = 2.0 * first.hiMhz - second.loMhz
                    if (rangesOverlap(productLo, productHi, candidateLo, candidateHi)) return true
                }
            }

            // Products made by the proposed transmitter and an existing pilot must not overlap
            // any active victim pilot, including the source pilot's neighbouring channels.
            for (pilot in pilots) {
                val candidateTwiceLo = 2.0 * candidateLo - pilot.hiMhz
                val candidateTwiceHi = 2.0 * candidateHi - pilot.loMhz
                if (pilots.any { victim ->
                    rangesOverlap(candidateTwiceLo, candidateTwiceHi, victim.loMhz, victim.hiMhz)
                }) return true

                val pilotTwiceLo = 2.0 * pilot.loMhz - candidateHi
                val pilotTwiceHi = 2.0 * pilot.hiMhz - candidateLo
                if (pilots.any { victim ->
                    rangesOverlap(pilotTwiceLo, pilotTwiceHi, victim.loMhz, victim.hiMhz)
                }) return true
            }
            return false
        }

        private fun clearance(candidateMhz: Double, candidateWidthMhz: Double, pilots: List<VideoPilot>): Double {
            val half = candidateWidthMhz / 2.0
            return pilots.minOfOrNull { pilot ->
                when {
                    candidateMhz + half < pilot.loMhz -> pilot.loMhz - (candidateMhz + half)
                    candidateMhz - half > pilot.hiMhz -> (candidateMhz - half) - pilot.hiMhz
                    else -> 0.0
                }
            } ?: Double.POSITIVE_INFINITY
        }

        private fun rangesOverlap(aLo: Double, aHi: Double, bLo: Double, bHi: Double) =
            minOf(aHi, bHi) > maxOf(aLo, bLo)

        private fun overlapFraction(aLo: Double, aHi: Double, bLo: Double, bHi: Double): Double {
            val overlap = (minOf(aHi, bHi) - maxOf(aLo, bLo)).coerceAtLeast(0.0)
            return overlap / (aHi - aLo).coerceAtLeast(1e-9)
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
    }
}