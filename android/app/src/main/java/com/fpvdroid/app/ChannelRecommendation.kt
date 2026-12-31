package com.fpvdroid.app

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

/** Occupied-bandwidth limits applied to the complete RF channel, not its centre frequency. */
enum class RecommendationRegion(val label: Int, val minMhz: Double?, val maxMhz: Double?) {
    ALL(R.string.recommendation_region_off, null, null),
    EU(R.string.recommendation_region_eu, 5725.0, 5875.0),
    US(R.string.recommendation_region_us, 5650.0, 5925.0);

    companion object {
        fun deviceDefault(): RecommendationRegion = when (Locale.getDefault().country.uppercase(Locale.ROOT)) {
            "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE",
            "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE", "GB", "CH", "NO", "IS", "LI" -> EU
            "US" -> US
            else -> ALL
        }
    }
}

/**
 * Conservative channel ranking. Lower score is better. A completed sweep enables full-width noise scoring;
 * scan-found video pilots can still provide a clearance-only recommendation when no sweep is available.
 */
internal data class ChannelRecommendation(
    val channel: Channel,
    val band: Char,
    val scoreDb: Double?,
) {
    companion object {
        private const val ANALOG_WIDTH_MHZ = 14.0
        private const val HDZERO_WIDTH_MHZ = 27.0

        /** Whether the complete occupied channel width lies inside the selected regional allocation. */
        fun allowed(channel: Channel, hdzero: Boolean, region: RecommendationRegion): Boolean =
            allowedFrequency(channel.mhz.toDouble(), hdzero, region)

        /** Whether an arbitrary tuned frequency's occupied width lies inside the selected allocation. */
        fun allowedFrequency(centreMhz: Double, hdzero: Boolean, region: RecommendationRegion): Boolean {
            if (region.minMhz == null || region.maxMhz == null) return true
            val halfWidth = (if (hdzero) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ) / 2.0
            return centreMhz - halfWidth >= region.minMhz &&
                centreMhz + halfWidth <= region.maxMhz
        }
        private const val GUARD_MHZ = 5.0
        private const val SCORE_EQUIVALENCE_DB = 2.0
        private const val BAND_PREFERENCE_TOLERANCE_DB = 1.0
        private const val CLEARANCE_SWITCH_MHZ = 5.0
        private const val MAX_INTERFERENCE_DB = 36.0
        
        private data class Pilot(val centre: Double, val width: Double, val selectedTargetChannelMhz: Int? = null) {
            val lo get() = centre - width / 2.0
            val hi get() = centre + width / 2.0
        }

        fun best(
            spectrum: Spectrum?,
            hdzero: Boolean,
            scanPilots: List<Found> = emptyList(),
            previous: ChannelRecommendation? = null,
            region: RecommendationRegion = RecommendationRegion.deviceDefault(),
            beside: Boolean = true,
            selectedHdzTargetMhz: Int? = null,
            candidateChannels: List<Channel>? = null,
            knownSignals: List<Signal> = emptyList(),
        ): ChannelRecommendation? {
            // Decoded pilots alone cannot tell an empty channel from an unclassified carrier.
            // Require a completed raw measurement before producing any recommendation.
            // The Spectrum tab sweeps only its selected band. A global winner across every band therefore requires
            // the dedicated full-range Channel Scan, not a partial per-band sweep.
            val measured = spectrum?.takeIf { it.scanComplete && !it.empty } ?: return null
            if (!measured.firstMhz.isFinite() || !measured.binMhz.isFinite() || measured.binMhz <= 0.0) return null

            val measuredPower = LinearSpectrum(measured)
            val width = if (hdzero) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ
            val pilots = pilots(measured, scanPilots, selectedHdzTargetMhz)
            val channels = candidateChannels ?: if (hdzero) HdzBand.entries.flatMap { it.channels }
                else Channels.bands.flatMap { Channels.of(it.first) }
            // Exempt only the exact HDZero pilot currently being followed, never every transmitter
            // that happens to map to the same nominal channel.
            fun pilotsOtherThanTarget(channel: Channel) =
                pilots.filterNot { hdzero && it.selectedTargetChannelMhz == channel.mhz }

            val ranked = mutableListOf<ChannelRecommendation>()
            for (channel in channels) {
                val candidatePilots = pilotsOtherThanTarget(channel)
                val centre = channel.mhz.toDouble()
                val lo = centre - width / 2.0
                val hi = centre + width / 2.0
                if (region.minMhz != null && lo < region.minMhz) continue
                if (region.maxMhz != null && hi > region.maxMhz) continue
                // Older sweep marks remain visible for ten minutes. Even after recommendation
                // scoring expires, never recommend a channel that is still marked actively occupied.
                val interferenceHalfWidth = if (hdzero) HDZERO_WIDTH_MHZ / 2.0 else 9.0
                if (knownSignals.any {
                        it.active && rangesOverlap(centre - interferenceHalfWidth, centre + interferenceHalfWidth, it.loMhz, it.hiMhz)
                    }) continue
                when (InTheWay.on(channel.mhz, hdzero, beside, emptyList())) {
                    InTheWay.BlindSpot, is InTheWay.ClockLine -> continue
                    else -> Unit
                }
                if (candidatePilots.any { p -> rangesOverlap(lo, hi, p.lo, p.hi) }) continue
                if (completesImd(centre, width, candidatePilots)) continue

                // Every otherwise-eligible channel must have a complete occupied-width and guard-band
                // measurement. Omitting an unmeasured candidate could let it hide a cleaner channel.
                val score = score(measuredPower, centre, width, candidatePilots) ?: return null
                ranked += ChannelRecommendation(channel, channel.band, score)
            }
            if (ranked.isEmpty()) return null

            val cleanest = ranked.minWithOrNull(
                compareBy<ChannelRecommendation> { it.scoreDb!! }
                    .thenBy { bandPriority(it.band) }.thenBy { it.channel.mhz }
            ) ?: return null
            // Within 1 dB of the cleanest candidate, prefer conventional FPV bands over E/L.
            // A fraction-dB measurement fluctuation should not make a restricted band win.
            val preferred = ranked.asSequence()
                .filter { it.scoreDb!! <= cleanest.scoreDb!! + BAND_PREFERENCE_TOLERANCE_DB }
                .sortedWith(
                    compareBy<ChannelRecommendation> {
                        if (region == RecommendationRegion.ALL && it.channel.mhz !in 5658..5917) 1 else 0
                    }.thenBy { bandPriority(it.band) }
                        .thenByDescending { clearance(it.channel.mhz.toDouble(), width, pilotsOtherThanTarget(it.channel)) }
                        .thenBy { it.scoreDb!! }
                        .thenBy { it.channel.mhz }
                ).firstOrNull() ?: cleanest
            val old = previous?.let { prior ->
                ranked.firstOrNull { it.channel == prior.channel && it.band == prior.band }
            }
            val clearanceGain = old != null &&
                clearance(preferred.channel.mhz.toDouble(), width, pilotsOtherThanTarget(preferred.channel)) -
                clearance(old.channel.mhz.toDouble(), width, pilotsOtherThanTarget(old.channel)) >= CLEARANCE_SWITCH_MHZ
            return if (old != null && old.channel != preferred.channel && !clearanceGain &&
                preferred.scoreDb!! > old.scoreDb!! - SCORE_EQUIVALENCE_DB) old else preferred
        }

        /** Classify raw, unlabelled scan carriers as occupied (red) or adjacent (yellow). */
        fun rawRating(spectrum: Spectrum?, channel: Channel, hdzero: Boolean): Rating? {
            // An in-progress Channel Scan has no completed sweep count yet, but its carrier
            // detections are still useful for live tile occupancy. The global recommendation
            // continues to use only the separately retained completed scan.
            if (spectrum == null || (spectrum.sweeps <= 0 && !spectrum.scanComplete && spectrum.carriers.isEmpty())) return null
            val halfWidth = if (hdzero) HDZERO_WIDTH_MHZ / 2.0 else ANALOG_WIDTH_MHZ / 2.0
            val lo = channel.mhz - halfWidth
            val hi = channel.mhz + halfWidth
            var adjacent = false
            for (carrier in spectrum.carriers) {
                // Recognised signals have their own active/idle classification in InTheWay.
                if (carrier.kind != null || !carrier.mhz.isFinite()) continue
                val width = carrier.widthMhz.takeIf { it.isFinite() && it > 0.0 } ?: 10.0
                val carrierLo = carrier.mhz - width / 2.0
                val carrierHi = carrier.mhz + width / 2.0
                if (carrierLo < hi && carrierHi > lo) {
                    return if (carrier.snrDb >= 12f) Rating.BAD else Rating.TAKEN
                }
                val gap = maxOf(lo - carrierHi, carrierLo - hi, 0.0)
                if (gap <= GUARD_MHZ) adjacent = true
            }
            return Rating.TAKEN.takeIf { adjacent }
        }

        internal fun score(spectrum: Spectrum, centreMhz: Double, widthMhz: Double): Double? =
            score(spectrum, centreMhz, widthMhz, pilots(spectrum, emptyList()))

        private class LinearSpectrum(val source: Spectrum) {
            private val power = DoubleArray(source.db.size)
            private val prefixPower = DoubleArray(source.db.size + 1)
            private val prefixInvalid = IntArray(source.db.size + 1)

            init {
                for (i in source.db.indices) {
                    val db = source.db[i].toDouble()
                    val valid = db.isFinite()
                    power[i] = if (valid) 10.0.pow(db / 10.0) else 0.0
                    prefixPower[i + 1] = prefixPower[i] + power[i]
                    prefixInvalid[i + 1] = prefixInvalid[i] + if (valid) 0 else 1
                }
            }

            fun sum(from: Int, to: Int) = prefixPower[to] - prefixPower[from]
            fun count(from: Int, to: Int) = to - from - (prefixInvalid[to] - prefixInvalid[from])
            fun invalid(from: Int, to: Int) = prefixInvalid[to] - prefixInvalid[from]
            fun firstAtOrAbove(mhz: Double): Int =
                ceil((mhz - source.firstMhz) / source.binMhz).toInt().coerceIn(0, power.size)
            fun lastAtOrBelow(mhz: Double): Int =
                kotlin.math.floor((mhz - source.firstMhz) / source.binMhz).toInt().coerceIn(-1, power.size - 1)
        }

        private fun score(spectrum: Spectrum, centre: Double, width: Double, pilots: List<Pilot>): Double? =
            score(LinearSpectrum(spectrum), centre, width, pilots)

        private fun score(data: LinearSpectrum, centre: Double, width: Double, pilots: List<Pilot>): Double? {
            if (!centre.isFinite() || !width.isFinite() || width <= 0.0) return null
            val spectrum = data.source
            val lo = centre - width / 2.0
            val hi = centre + width / 2.0
            val first = data.firstAtOrAbove(lo)
            val last = data.lastAtOrBelow(hi)
            if (first > last) return null
            val coreEnd = last + 1
            val coreCount = data.count(first, coreEnd)
            if (coreCount != last - first + 1 || data.invalid(first, coreEnd) != 0) return null

            val halfBin = spectrum.binMhz / 2.0
            val firstFrequency = spectrum.firstMhz + first * spectrum.binMhz
            val lastFrequency = spectrum.firstMhz + last * spectrum.binMhz
            if (firstFrequency > lo + halfBin + 1e-9 || lastFrequency < hi - halfBin - 1e-9) return null

            // Guard bands are evidence too: do not infer missing bins from the candidate's own noise level.
            val guardLo = lo - GUARD_MHZ
            val guardHi = hi + GUARD_MHZ
            val guardFirst = data.firstAtOrAbove(guardLo)
            val guardLast = data.lastAtOrBelow(guardHi)
            if (guardFirst >= data.source.db.size || guardLast < 0 || guardFirst > guardLast) return null
            val guardFirstFrequency = spectrum.firstMhz + guardFirst * spectrum.binMhz
            val guardLastFrequency = spectrum.firstMhz + guardLast * spectrum.binMhz
            if (guardFirstFrequency > guardLo + halfBin + 1e-9 || guardLastFrequency < guardHi - halfBin - 1e-9) return null
            if (data.invalid(guardFirst, guardLast + 1) != 0) return null

            val corePower = data.sum(first, coreEnd)
            val meanPower = corePower / coreCount
            val leftStart = guardFirst
            val leftEnd = first
            val rightStart = last + 1
            val rightEnd = guardLast + 1
            val guardPower = data.sum(leftStart, leftEnd) + data.sum(rightStart, rightEnd)
            val guardCount = data.count(leftStart, leftEnd) + data.count(rightStart, rightEnd)
            if (guardCount <= 0) return null
            val adjacentPower = guardPower / guardCount
            val noiseDb = 10.0 * log10((meanPower + adjacentPower * 0.25).coerceAtLeast(1e-12))

            var penalty = 0.0
            for (signal in spectrum.signals) {
                val overlap = overlapFraction(lo - GUARD_MHZ, hi + GUARD_MHZ, signal.loMhz, signal.hiMhz)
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
                if (carrier.kind == SignalKind.WIFI || !carrier.mhz.isFinite()) continue
                val carrierWidth = carrier.widthMhz.takeIf { it.isFinite() && it > 0.0 } ?: 10.0
                val carrierLo = carrier.mhz - carrierWidth / 2.0
                val carrierHi = carrier.mhz + carrierWidth / 2.0
                val represented = spectrum.signals.any {
                    it.active && it.kind != SignalKind.WIFI &&
                        overlapFraction(carrierLo, carrierHi, it.loMhz, it.hiMhz) > 0.5
                }
                if (!represented) {
                    val overlap = overlapFraction(lo - GUARD_MHZ, hi + GUARD_MHZ, carrierLo, carrierHi)
                    penalty += 14.0 * overlap * (carrier.snrDb.toDouble() / 30.0).coerceIn(0.15, 1.0)
                }
            }
            return noiseDb + penalty.coerceAtMost(MAX_INTERFERENCE_DB)
        }

        private fun pilots(spectrum: Spectrum, found: List<Found>, selectedHdzTargetMhz: Int? = null): List<Pilot> {
            val detected = spectrum.signals.filter { it.active && it.kind != SignalKind.WIFI && it.hiMhz > it.loMhz }
                .map { signal ->
                    val centre = (signal.loMhz + signal.hiMhz) / 2.0
                    Pilot(centre, signal.hiMhz - signal.loMhz,
                        if (signal.kind.hdzero) selectedTargetChannel(centre, selectedHdzTargetMhz) else null)
                }
            val scan = found.map { f ->
                val w = if (f.hdz) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ
                Pilot(f.mhz, w, if (f.hdz) selectedTargetChannel(f.mhz, selectedHdzTargetMhz) else null)
            }
            val carrierPilots = spectrum.carriers.mapNotNull { c ->
                // Every raw carrier is occupancy evidence, including unclassified analog and Wi-Fi humps.
                if (c.kind == null || c.kind == SignalKind.WIFI || !c.mhz.isFinite()) return@mapNotNull null
                val w = c.widthMhz.takeIf { it.isFinite() && it > 0.0 } ?: 10.0
                val carrierLo = c.mhz - w / 2.0
                val carrierHi = c.mhz + w / 2.0
                val representedBySignal = spectrum.signals.any { signal ->
                    signal.active && signal.kind != SignalKind.WIFI &&
                        overlapFraction(carrierLo, carrierHi, signal.loMhz, signal.hiMhz) > 0.5
                }
                val representedByScanPilot = found.any { pilot ->
                    val pilotWidth = if (pilot.hdz) HDZERO_WIDTH_MHZ else ANALOG_WIDTH_MHZ
                    overlapFraction(carrierLo, carrierHi, pilot.mhz - pilotWidth / 2.0,
                        pilot.mhz + pilotWidth / 2.0) > 0.5
                }
                if (representedBySignal || representedByScanPilot) null else Pilot(c.mhz, w,
                    if (c.kind?.hdzero == true) selectedTargetChannel(c.mhz, selectedHdzTargetMhz) else null)
            }
            return (detected + carrierPilots + scan).distinctBy { Triple(it.centre, it.width, it.selectedTargetChannelMhz) }
        }

        /** Associate only a frequency-matched HDZero detection with the selected tuning target. */
        private fun selectedTargetChannel(centreMhz: Double, selectedTargetMhz: Int?): Int? {
            if (selectedTargetMhz == null || kotlin.math.abs(centreMhz - selectedTargetMhz) > 1.0) return null
            return HdzBand.channelAt(centreMhz, Channels.SAME_CHANNEL_MHZ)?.mhz
                ?.takeIf { it == selectedTargetMhz }
        }

        private fun completesImd(candidate: Double, width: Double, pilots: List<Pilot>): Boolean {
            if (pilots.size < 2) return false
            val lo = candidate - width / 2.0
            val hi = candidate + width / 2.0
            for (i in pilots.indices) for (j in i + 1 until pilots.size) {
                val a = pilots[i].centre
                val b = pilots[j].centre
                if (2.0 * a - b in lo..hi || 2.0 * b - a in lo..hi) return true
            }
            for (pilot in pilots) {
                val products = doubleArrayOf(2.0 * candidate - pilot.centre, 2.0 * pilot.centre - candidate)
                if (products.any { product -> pilots.any { product >= it.lo && product <= it.hi } }) return true
            }
            return false
        }

        private fun clearance(candidate: Double, width: Double, pilots: List<Pilot>): Double {
            val half = width / 2.0
            fun gap(lo: Double, hi: Double) = maxOf(lo - (candidate + half), (candidate - half) - hi, 0.0)
            var nearest = pilots.minOfOrNull { gap(it.lo, it.hi) } ?: Double.POSITIVE_INFINITY
            for (a in pilots) for (b in pilots) if (a !== b) {
                val spur = 2.0 * a.centre - b.centre
                nearest = minOf(nearest, gap(spur, spur))
            }
            return nearest
        }

        private fun rangesOverlap(aLo: Double, aHi: Double, bLo: Double, bHi: Double) =
            minOf(aHi, bHi) > maxOf(aLo, bLo)

        private fun overlapFraction(aLo: Double, aHi: Double, bLo: Double, bHi: Double): Double {
            val overlap = (minOf(aHi, bHi) - maxOf(aLo, bLo)).coerceAtLeast(0.0)
            return overlap / (aHi - aLo).coerceAtLeast(1e-9)
        }

        private fun bandPriority(band: Char): Int = when (band) {
            'R' -> 0; 'F' -> 1; 'A' -> 2; 'B' -> 3; 'E' -> 4; 'L' -> 5; else -> 6
        }
    }
}
