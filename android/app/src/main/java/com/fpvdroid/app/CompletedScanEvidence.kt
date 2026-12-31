package com.fpvdroid.app

/**
 * Immutable evidence from the most recently completed full-range Channel Scan.
 *
 * A new or interrupted pass must not replace this value. Only a completed pass is accepted, and the
 * last successful result remains usable for ten minutes after capture (matching the sweep-mark lifetime).
 */
internal class CompletedScanEvidence(
    private val keepMs: Long = KEEP_MS,
) {
    internal data class Snapshot(
        val spectrum: Spectrum,
        val pilots: List<Found>,
        val capturedAtMs: Long,
    )

    private var saved: Snapshot? = null

    fun replace(spectrum: Spectrum, pilots: List<Found>, nowMs: Long): Boolean {
        if (!spectrum.scanComplete) return false
        val copiedSpectrum = Spectrum(
            firstMhz = spectrum.firstMhz,
            binMhz = spectrum.binMhz,
            db = spectrum.db.copyOf(),
            carriers = spectrum.carriers.toList(),
            atMhz = spectrum.atMhz,
            atWidthMhz = spectrum.atWidthMhz,
            sweeps = spectrum.sweeps,
            signals = spectrum.signals.toList(),
            scanComplete = true,
            scanGeneration = spectrum.scanGeneration,
        )
        val copiedPilots = pilots.map { pilot -> pilot.copy().also { it.snapshot = pilot.snapshot } }
        saved = Snapshot(copiedSpectrum, copiedPilots, nowMs)
        return true
    }

    fun current(nowMs: Long): Snapshot? {
        val value = saved ?: return null
        if (nowMs < value.capturedAtMs || nowMs - value.capturedAtMs > keepMs) {
            saved = null
            return null
        }
        return value
    }

    fun clear() {
        saved = null
    }

    companion object {
        const val KEEP_MS = 10 * 60 * 1000L
    }
}

/** Pilots on the air now, plus those of the saved scan that have not been seen again since. */
internal fun combinedPilots(live: List<Found>, saved: List<Found>): List<Found> =
    live + saved.filter { old ->
        live.none { it.hdz == old.hdz && kotlin.math.abs(it.mhz - old.mhz) < Channels.SAME_CHANNEL_MHZ }
    }
