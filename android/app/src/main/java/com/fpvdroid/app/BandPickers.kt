package com.fpvdroid.app

import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * The band pickers at the right end of the row at the top of the Channel and the Spectrum tabs: an analog band's
 * letters (R F A B E L) and HDZero's two bands, as its goggles name them (the one [Settings.band] is in: [HdzBand]),
 * one shown at a time. Both tabs build theirs here, added to their row [head], so that they are as large and sit in
 * the same place on either. [pick]: the band to be in, when one is picked (the tab keeps it in [Settings]).
 */
internal class BandPickers(private val head: LinearLayout, private val s: Settings, pick: (Char) -> Unit) {
    private val analog = Segmented(head.context, Channels.bands.map { it.first.toString() }, Channels.indexOf(s.band)) { i ->
        pick(Channels.bands[i].first)
    }.apply { label = head.context.getString(R.string.picker_band) }
    private val hdz = Segmented(head.context, HdzBand.entries.map { it.title }, HdzBand.of(s.band).ordinal) { i ->
        pick(HdzBand.entries[i].pickedOn(s.band))
    }.apply { label = head.context.getString(R.string.picker_hdzero_band) }

    private val analogFrame = recommendationFrame(analog)
    private val hdzFrame = recommendationFrame(hdz)
    private val analogOutline = rounded(Color.TRANSPARENT, head.dp(10f), Skin.ACCENT, head.dpi(2f))
    private val hdzOutline = rounded(Color.TRANSPARENT, head.dp(10f), Skin.ACCENT, head.dpi(2f))

    init {
        head.addView(analogFrame, LinearLayout.LayoutParams(head.dpi(228f), head.dpi(ROW_DP)))
        head.addView(hdzFrame, LinearLayout.LayoutParams(head.dpi(196f), head.dpi(ROW_DP)))
    }

    /** Highlight only the picker containing the recommended band, not the entire selector unconditionally. */
    fun recommend(system: ChannelSystem, band: Char?) {
        val analogBest = system == ChannelSystem.ANALOG && band != null && band == s.band
        val hdzBest = system == ChannelSystem.HDZERO && band != null && HdzBand.of(band) == HdzBand.of(s.band)
        val analogBackground = if (analogBest) analogOutline else null
        val hdzBackground = if (hdzBest) hdzOutline else null
        if (analogFrame.background !== analogBackground) analogFrame.background = analogBackground
        if (hdzFrame.background !== hdzBackground) hdzFrame.background = hdzBackground
    }

    private fun recommendationFrame(child: View) = FrameLayout(head.context).apply {
        // Keep the child the same height as the other system picker; only inset horizontally for the outline.
        setPadding(head.dpi(2f), 0, head.dpi(2f), 0)
        addView(child, FrameLayout.LayoutParams(-1, -1))
    }

    /** They follow [Settings.band]; the one for [system] shows (neither for DJI: it has no bands). */
    fun sync(system: ChannelSystem) {
        analog.select(Channels.indexOf(s.band))
        hdz.select(HdzBand.of(s.band).ordinal)
        analogFrame.visibility = if (system == ChannelSystem.ANALOG) View.VISIBLE else View.GONE
        hdzFrame.visibility = if (system == ChannelSystem.HDZERO) View.VISIBLE else View.GONE
    }

    companion object {
        /** The row's height (dp): every picker in it is as high. */
        const val ROW_DP = 34f
        /** A segment of the system picker at the row's left end (dp): the Spectrum tab's three, the Channel tab's two. */
        private const val SYSTEM_SEGMENT_DP = 72f

        /** Where the tab's system picker goes, at the left end of [head]: [segments] of it, each as wide on either tab. */
        fun systemParams(head: View, segments: Int) =
            LinearLayout.LayoutParams(head.dpi(SYSTEM_SEGMENT_DP * segments), head.dpi(ROW_DP))
    }
}
