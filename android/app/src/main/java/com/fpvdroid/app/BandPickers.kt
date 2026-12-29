package com.fpvdroid.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * The band pickers at the right end of the row at the top of the Channel and the Spectrum tabs: an analog band's
 * letters (R F A B E L) and HDZero's two bands, as its goggles name them (the one [Settings.band] is in: [HdzBand]),
 * one shown at a time. Both tabs build theirs here, added to their row [head], so that they are as large and sit in
 * the same place on either. [pick]: the band to be in, when one is picked (the tab keeps it in [Settings]).
 */
internal class BandPickers(head: LinearLayout, private val s: Settings, pick: (Char) -> Unit) {
    private val analogFrame = FrameLayout(head.context)
    private val hdzFrame = FrameLayout(head.context)
    private val analog = Segmented(head.context, Channels.bands.map { it.first.toString() }, Channels.indexOf(s.band)) { i ->
        pick(Channels.bands[i].first)
        analogFrame.invalidate()
    }.apply { label = head.context.getString(R.string.picker_band) }
    private val hdz = Segmented(head.context, HdzBand.entries.map { it.title }, HdzBand.of(s.band).ordinal) { i ->
        pick(HdzBand.entries[i].pickedOn(s.band))
        hdzFrame.invalidate()
    }.apply { label = head.context.getString(R.string.picker_hdzero_band) }

    init {
        // Keep Segmented's existing interaction and thumb; add a non-interactive accent outline to its selected letter.
        analogFrame.addView(analog, FrameLayout.LayoutParams(-1, -1))
        analogFrame.addView(RecommendedSegmentEdge(head.context) { analog.selected to Channels.bands.size },
            FrameLayout.LayoutParams(-1, -1))
        hdzFrame.addView(hdz, FrameLayout.LayoutParams(-1, -1))
        hdzFrame.addView(RecommendedSegmentEdge(head.context) { hdz.selected to HdzBand.entries.size },
            FrameLayout.LayoutParams(-1, -1))
        head.addView(analogFrame, LinearLayout.LayoutParams(head.dpi(228f), head.dpi(ROW_DP)))
        head.addView(hdzFrame, LinearLayout.LayoutParams(head.dpi(196f), head.dpi(ROW_DP)))
    }

    /** They follow [Settings.band]; the one for [system] shows (neither for DJI: it has no bands). */
    fun sync(system: ChannelSystem) {
        analog.select(Channels.indexOf(s.band))
        hdz.select(HdzBand.of(s.band).ordinal)
        analogFrame.invalidate()
        hdzFrame.invalidate()
        analogFrame.visibility = if (system == ChannelSystem.ANALOG) View.VISIBLE else View.GONE
        hdzFrame.visibility = if (system == ChannelSystem.HDZERO) View.VISIBLE else View.GONE
    }

    /** A thin green edge around the currently selected band letter, without intercepting touches. */
    private class RecommendedSegmentEdge(ctx: android.content.Context, private val selection: () -> Pair<Int, Int>) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Skin.ACCENT
            strokeWidth = dp(1.8f)
        }
        private val box = RectF()

        override fun onDraw(canvas: Canvas) {
            val (selected, count) = selection()
            if (count <= 0) return
            val pad = dp(3f)
            val segmentWidth = (width - 2f * pad) / count
            val inset = dp(1.5f)
            box.set(pad + selected * segmentWidth + inset, pad + inset,
                pad + (selected + 1) * segmentWidth - inset, height - pad - inset)
            canvas.drawRoundRect(box, dp(8f), dp(8f), paint)
        }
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
