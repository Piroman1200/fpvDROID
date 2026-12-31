package com.fpvdroid.app

import android.os.SystemClock
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The menu's Channel tab, in [page]: what the channel is watched as (analog video, HDZero) and the band, a tile for each of
 * the band's channels, marked by how good it is to use ([InTheWay]), what the marks say, and at the foot Scan with what it
 * found. Like the rest of the menu it changes [Settings] itself and tells the [MenuView.Listener] what it did; it knows
 * nothing of the radio. [syncChannel]: the menu's own, for a change the Spectrum tab shows too (the band, the channel).
 */
internal class ChannelPage(
    private val page: LinearLayout,
    private val s: Settings,
    private val on: MenuView.Listener,
    private val syncChannel: () -> Unit,
    private val developerOptionsEnabled: () -> Boolean = { false },
) {
    private val ctx = page.context
    private val system: Segmented
    private val bands: BandPickers
    // an analog band's long name, right beside its letters (HDZero's picker spells its bands out itself). It fills the
    // room between the pickers, blank with HDZero: that is what keeps the band picker at the row's right end.
    private val bandName = label(ctx, "", 12.5f, Skin.TEXT_2).apply {
        gravity = Gravity.END
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    // rows of TILES_PER_ROW: an analog band's 8 channels take two, HDZero's Raceband's 12 three
    private val tiles = List(12) { ChannelTile(ctx) }
    private val tileRows = ArrayList<LinearLayout>()
    // under them, what the marks on them say, and of the channel chosen what is in its way
    private val lastSweep = LastSweep()
    private val bestLabel = MarkLabel(ctx, Rating.RECOMMENDED, "")
    private val wayText = label(ctx, "", 12.5f, Skin.TEXT_3).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val scanButton = PillButton(ctx, str(R.string.scan)).apply {
        setOnClickListener { if (state.scanning && state.scanCanStop) on.onStopScan() else on.onScan() }
    }
    private val scanText = label(ctx, "", 12.5f, Skin.TEXT_2)
    private val foundRow = FoundChipFlow(ctx)
    private val diagnosticText = label(ctx, "", 11.5f, Skin.TEXT_3).apply {
        setLineSpacing(dpi(2f).toFloat(), 1f)
        maxLines = 48
        visibility = View.GONE
    }
    private var foundShown: List<Found>? = null
    private var seenScanGeneration = 0L
    private var state = MenuState()
    private var previousRecommendation: ChannelRecommendation? = null
    private var previousRecommendationHdzero: Boolean? = null
    private var recommendedBand: Char? = null
    private data class RecommendationCacheKey(
        val spectrum: Spectrum?, val hdzero: Boolean, val pilots: List<Found>,
        val previous: ChannelRecommendation?, val region: RecommendationRegion, val beside: Boolean,
        val selectedHdzTargetMhz: Int?, val knownSignals: List<Signal>,
        val radioReady: Boolean, val candidates: List<Channel>,
    )
    private var recommendationCacheKey: RecommendationCacheKey? = null
    private var recommendationCacheValue: ChannelRecommendation? = null

    init {
        // the system on the left, the band on the right, as on the Spectrum tab (BandPickers)
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // what the channel is watched as: analog video, or HDZero (its VTX on some of the same channels: with it, the
        // band picker offers HDZero's two bands, HdzBand, and the tiles their channels)
        val systems = listOf(str(R.string.system_analog), str(R.string.system_hdzero))
        system = Segmented(ctx, systems, if (s.hdzero) 1 else 0) { i ->
            s.hdzero = i == 1
            syncChannel()
            if (s.channelMhz > 0) on.onTune()
        }.apply { label = str(R.string.picker_system) }
        head.addView(system, BandPickers.systemParams(head, systems.size))
        head.addView(bandName, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dpi(12f) })
        bands = BandPickers(head, s, pick = { band ->
            s.band = band
            syncChannel()
        })
        page.addView(head)
        for (r in 0 until tiles.size / TILES_PER_ROW) {
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            tileRows += line
            for (c in 0 until TILES_PER_ROW) {
                val tile = tiles[r * TILES_PER_ROW + c]
                tile.setOnClickListener {
                    val ch = tile.channel ?: return@setOnClickListener
                    s.channelMhz = ch.mhz
                    s.band = ch.band
                    syncChannel()
                    on.onTune()
                }
                line.addView(tile, LinearLayout.LayoutParams(0, -1, 1f).apply { if (c > 0) marginStart = dpi(8f) })
            }
            page.addView(line, LinearLayout.LayoutParams(-1, dpi(60f)).apply { topMargin = dpi(if (r == 0) TILES_TOP_DP else TILE_GAP_DP) })
        }
        val marks = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        marks.addView(bestLabel, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(16f) })
        marks.addView(wayText, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(marks, LinearLayout.LayoutParams(-1, dpi(MARKS_ROW_DP)).apply { topMargin = dpi(MARKS_TOP_DP) })
        val scan = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        scan.addView(scanButton, LinearLayout.LayoutParams(-2, dpi(SCAN_ROW_DP)))
        scan.addView(scanText, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(14f) })
        scan.addView(foundRow, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dpi(12f) })
        page.addView(scan, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(SCAN_TOP_DP) })
        page.addView(diagnosticText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10f) })
    }

    private fun dpi(v: Float) = page.dpi(v)
    private fun str(id: Int): String = ctx.getString(id)
    private fun str(id: Int, vararg args: Any): String = ctx.getString(id, *args)

    /**
     * The tiles share the height of a card [cardHeight] px high, up to [tileMax] px each: in two rows, or three for
     * HDZero's Raceband (lower, down to [TILE_MIN_DP], so that the scan row still fits). Set in the layout parameters as
     * they stand: the menu calls this as it is measured (MenuView.onMeasure).
     */
    fun fit(cardHeight: Int, tileMax: Int) {
        val rows = tileRows.count { it.visibility == View.VISIBLE }
        val height = ((cardHeight - dpi(REST_DP) - (rows - 1) * dpi(TILE_GAP_DP)) / rows)
            .coerceIn(dpi(if (rows > 2) TILE_MIN_DP else 56f), tileMax)
        for (r in tileRows) r.layoutParams.height = height
    }

    /** The channels the tiles are for: with HDZero its band's, else the analog band's. */
    private fun channels() = if (s.hdzero) HdzBand.of(s.band).channels else Channels.of(s.band)

    /** The tab follows [Settings]: the system, the band and its channels, the channel being watched. */
    fun sync() {
        system.select(if (s.hdzero) 1 else 0)
        bands.sync(if (s.hdzero) ChannelSystem.HDZERO else ChannelSystem.ANALOG)
        bands.recommend(recommendedBand, s.hdzero)
        bandName.text = if (s.hdzero) "" else Channels.bands[Channels.indexOf(s.band)].second
        val list = channels()
        for ((i, tile) in tiles.withIndex()) {
            val ch = list.getOrNull(i)
            tile.channel = ch
            tile.selectable = ch != null
            tile.chosen = tile.selectable && ch?.mhz == s.channelMhz
            tile.bars = ch?.let { barsOn(it) } ?: 0
            tile.snapshot = ch?.let { snapshotOn(it) }
        }
        // a row with no channel goes, and the rows left share the height (fit)
        for ((r, row) in tileRows.withIndex()) row.visibility = if (r * TILES_PER_ROW < list.size) View.VISIBLE else View.GONE
        showMarks()
    }

    /** The tiles' marks, and the words under them: by the adapter's own habits and what the last sweep found ([InTheWay]). */
    private fun showMarks() {
        val now = SystemClock.elapsedRealtime()
        // The completed scan and the live sweep are separate evidence: what either saw is in the way.
        val scan = state.completedScan
        // Prefer the receiver's current spectrum while a scan is collecting; LastSweep is only the
        // retained fallback after live polling stops.
        val live = state.spectrum?.takeUnless { it.empty }
        val sweep = live ?: lastSweep.snapshot(now)
        val currentChannels = channels()
        // Live spectrum may still be the previous band's partial sweep while the Channel band picker
        // changes. Only treat it as sweep evidence when its measured span covers every channel shown.
        val liveCoversChannels = live?.takeIf { measured ->
            currentChannels.all { channel ->
                channel.mhz > measured.firstMhz &&
                    channel.mhz < measured.firstMhz + measured.binMhz * measured.db.size
            }
        }
        val sweepHeard = lastSweep.over(currentChannels, now)
            ?: liveCoversChannels?.signals?.takeIf { it.isNotEmpty() }
        val heard = (sweepHeard.orEmpty() + sweep?.signals.orEmpty() + scan?.signals.orEmpty()).distinct()
        val spectrum = sweep ?: scan
        val pilots = combinedPilots(state.found, state.recommendationPilots)
        val candidates = (if (s.hdzero) HdzBand.entries.flatMap { it.channels }
            else Channels.bands.flatMap { Channels.of(it.first) })
            .filter { ChannelRecommendation.rawRating(sweep, it, s.hdzero) == null }
        // Scan pilots alone do not classify Wi-Fi/digital occupancy; keep the sweep reminder until
        // a fresh sweep actually covers this band's channels (an empty result is still valid evidence).
        var words = if (scan == null && (sweep == null || sweepHeard == null)) str(R.string.channel_sweep_hint) else ""
        val selectedHdzTargetMhz = state.scanAnchorMhz.takeIf { s.hdzero && it > 0 }

        if (previousRecommendationHdzero != s.hdzero) {
            previousRecommendation = null
            previousRecommendationHdzero = s.hdzero
        }
        // Never publish a winner while the scan is still collecting pilots.
        bands.sync(if (s.hdzero) ChannelSystem.HDZERO else ChannelSystem.ANALOG)
        val cacheKey = RecommendationCacheKey(
            spectrum, s.hdzero, pilots, previousRecommendation, s.recommendationRegion,
            state.tunesBeside, selectedHdzTargetMhz, heard, state.radioReady, candidates,
        )
        val recommendation = if (cacheKey == recommendationCacheKey) recommendationCacheValue else {
            val next = if (!state.radioReady) null else ChannelRecommendation.best(
                spectrum = scan,
                hdzero = s.hdzero,
                scanPilots = pilots,
                previous = previousRecommendation,
                region = s.recommendationRegion,
                beside = state.tunesBeside,
                selectedHdzTargetMhz = selectedHdzTargetMhz,
                candidateChannels = candidates,
                knownSignals = heard,
            )
            recommendationCacheKey = cacheKey
            recommendationCacheValue = next
            next
        }
        if (recommendation != null) previousRecommendation = recommendation
        recommendedBand = recommendation?.band
        bands.recommend(recommendedBand, s.hdzero)
        for (tile in tiles) {
            val ch = tile.channel ?: continue
            val way = InTheWay.on(ch.mhz, s.hdzero, state.tunesBeside, heard)
            val pilot = InTheWay.hasPilot(ch, s.hdzero, pilots, selectedHdzTargetMhz)
            val knownRating = InTheWay.rating(way)
            val raw = listOfNotNull(
                ChannelRecommendation.rawRating(scan, ch, s.hdzero),
                ChannelRecommendation.rawRating(sweep, ch, s.hdzero),
            )
            tile.rating = when {
                pilot || knownRating == Rating.BAD || Rating.BAD in raw -> Rating.BAD
                knownRating == Rating.TAKEN || Rating.TAKEN in raw -> Rating.TAKEN
                else -> knownRating
            }
            tile.recommended = recommendation?.channel == ch
            tile.selectable = true
            if ((tile.chosen || state.scanAnchorMhz == ch.mhz) && way != null) words = wordsOf(way, ch)
        }
        bestLabel.visibility = if (recommendation == null) View.GONE else View.VISIBLE
        bestLabel.say(recommendation?.let { str(R.string.channel_best_recommendation, it.channel.name) } ?: str(R.string.channel_best))
        wayText.say(words)
        showDiagnostics(spectrum, pilots, heard, recommendation)
    }

    /** Developer-only decision trace. Marker reasons are scoped to this band; the winner trace is global. */
    private fun showDiagnostics(
        spectrum: Spectrum?, pilots: List<Found>, heard: List<Signal>, recommendation: ChannelRecommendation?,
    ) {
        if (!developerOptionsEnabled()) {
            diagnosticText.visibility = View.GONE
            return
        }
        diagnosticText.visibility = View.VISIBLE
        val candidates = if (s.hdzero) HdzBand.entries.flatMap { it.channels }
            else Channels.bands.flatMap { Channels.of(it.first) }
        val width = if (s.hdzero) 27.0 else 14.0
        val selectedTarget = state.scanAnchorMhz.takeIf { s.hdzero && it > 0 }
        val validBins = spectrum?.db?.count { it.isFinite() } ?: 0
        val span = spectrum?.let { "%.1f–%.1f MHz".format(it.firstMhz, it.firstMhz + it.binMhz * it.db.size) } ?: "unavailable"
        val out = StringBuilder()
        out.append("Channel markers — ${s.band} band only\n")
        val scanProgress = if (state.scanSteps > 0) "${state.scanStep.coerceAtMost(state.scanSteps)}/${state.scanSteps}" else "not reported"
        val scanState = when {
            spectrum == null -> "no spectrum response"
            spectrum.empty -> "no measured bins yet"
            spectrum.scanComplete -> "complete"
            state.scanning -> "collecting"
            else -> "incomplete"
        }
        out.append("Raw scan: $scanState; progress $scanProgress; ")
        out.append("$validBins valid bins; $span; ${spectrum?.carriers?.size ?: 0} raw carriers.\n")
        for (ch in channels()) {
            val way = InTheWay.on(ch.mhz, s.hdzero, state.tunesBeside, heard)
            val pilotHit = InTheWay.hasPilot(ch, s.hdzero, pilots, selectedTarget)
            val raw = ChannelRecommendation.rawRating(spectrum, ch, s.hdzero)
            val wayRating = InTheWay.rating(way)
            val rating = when {
                pilotHit || wayRating == Rating.BAD || raw == Rating.BAD -> Rating.BAD
                wayRating == Rating.TAKEN || raw == Rating.TAKEN -> Rating.TAKEN
                else -> wayRating
            }
            val reason = when {
                pilotHit -> pilots.firstOrNull { p ->
                    val selectedTargetPilot = s.hdzero && p.hdz && selectedTarget != null &&
                        abs(p.mhz - selectedTarget) <= 1.0 &&
                        HdzBand.channelAt(p.mhz, Channels.SAME_CHANNEL_MHZ)?.mhz == ch.mhz
                    val half = if (p.hdz) 13.5 else 9.0
                    val channelHalf = if (s.hdzero) 13.5 else 9.0
                    !selectedTargetPilot && p.mhz + half > ch.mhz - channelHalf &&
                        p.mhz - half < ch.mhz + channelHalf
                }?.let { "scan pilot at %.1f MHz (%.1f dB SNR) overlaps".format(it.mhz, it.snrDb) }
                    ?: "scan pilot overlaps occupied width"
                way is InTheWay.OnAir && way.signal.active -> "${way.signal.label} active overlaps"
                raw == Rating.BAD -> spectrum?.carriers?.firstOrNull { c ->
                    c.kind == null && c.mhz.isFinite() &&
                        c.mhz - (c.widthMhz.takeIf { it > 0.0 } ?: 10.0) / 2 < ch.mhz + width / 2 &&
                        c.mhz + (c.widthMhz.takeIf { it > 0.0 } ?: 10.0) / 2 > ch.mhz - width / 2
                }?.let { "unclassified carrier at %.1f MHz (%.1f dB SNR) overlaps".format(it.mhz, it.snrDb) }
                    ?: "unclassified carrier overlaps occupied width"
                way is InTheWay.ClockLine -> "adapter clock line at ${way.mhz} MHz"
                way == InTheWay.BlindSpot -> "adapter tuning blind spot"
                raw == Rating.TAKEN -> "unclassified carrier within the 5 MHz guard"
                way is InTheWay.OnAir -> "${way.signal.label} idle overlaps"
                spectrum == null -> "no raw spectrum snapshot"
                else -> "no known interference in measured evidence"
            }
            val mark = when (rating) {
                Rating.BAD -> "cross"
                Rating.TAKEN -> "dot"
                Rating.BEST -> "star"
                Rating.FAIR -> "fair"
                Rating.RECOMMENDED -> "recommended"
            }
            out.append("${ch.name}: $mark — $reason\n")
        }
        out.append("Global recommendation — ")
        if (recommendation == null) {
            val reason = when {
                state.completedScan == null && (spectrum == null || spectrum.empty) ->
                    "no raw spectrum snapshot is available."
                state.completedScan == null -> "waiting for a completed full-range Channel Scan."
                else -> "no global winner is publishable: the remaining candidate set is excluded or not fully scoreable."
            }
            out.append(reason + "\n")
        } else {
            out.append("${recommendation.channel.name} (${recommendation.channel.mhz} MHz), score ")
            out.append(recommendation.scoreDb?.let { "%.2f dB".format(it) } ?: "n/a")
            out.append("; ranked across ${candidates.size} ${if (s.hdzero) "HDZero" else "analog"} channels in all bands.\n")
        }
        out.append("Ranking inputs: mean linear power over ${width.toInt()} MHz plus adjacent 5 MHz guard noise, converted to dB; ")
        out.append("penalties for recognized Wi-Fi/video overlap and unclassified carrier overlap.\n")
        out.append("Candidate exclusions: regional occupied-width limits, active known-signal overlap, adapter blind spot/clock line, ")
        out.append("scan-pilot overlap and third-order IMD. Missing raw bins in any remaining candidate's occupied/guard span block the global result.\n")
        out.append("Tie/hysteresis: within 1 dB prefer conventional band priority and clearance; retain the prior winner unless ")
        out.append("the new score improves by more than 2 dB or clearance improves by at least 5 MHz. ")
        out.append("Region=${s.recommendationRegion}; tune-beside=${state.tunesBeside}; pilots=${pilots.size}; known signals=${heard.size}.")
        diagnosticText.text = out.toString()
    }

    private fun wordsOf(way: InTheWay, ch: Channel): String = when (way) {
        is InTheWay.OnAir -> str(if (way.signal.active) R.string.channel_on_air else R.string.channel_on_air_idle, ch.name, way.signal.label)
        is InTheWay.ClockLine -> str(if (s.hdzero) R.string.channel_clock_line_hdzero else R.string.channel_clock_line, ch.name, way.mhz)
        InTheWay.BlindSpot -> str(if (s.hdzero) R.string.channel_blind_spot_hdzero else R.string.channel_blind_spot, ch.name)
    }

    /** A tile only shows the scan result for its selected video system; shared RF frequencies are not interchangeable. */
    private fun foundOn(ch: Channel): Found? =
        state.found.asSequence()
            .filter { it.hdz == s.hdzero && abs(it.mhz - ch.mhz) < Channels.SAME_CHANNEL_MHZ }
            .maxByOrNull { it.snrDb }

    // A stronger detection without a decoded frame must not hide a usable snapshot from another pilot
    // on the same channel and system.
    private fun snapshotOn(ch: Channel): Bitmap? =
        state.found.asSequence()
            .filter { it.hdz == s.hdzero && it.snapshot != null && abs(it.mhz - ch.mhz) < Channels.SAME_CHANNEL_MHZ }
            .maxByOrNull { it.snrDb }?.snapshot
            ?: state.scanSnapshots.entries.asSequence()
                .filter { it.key.first == s.hdzero && abs(it.key.second - ch.mhz) < Channels.SAME_CHANNEL_MHZ }
                .minByOrNull { abs(it.key.second - ch.mhz) }?.value

    private fun barsOn(ch: Channel): Int = foundOn(ch)?.let { barsFor(it.snrDb).coerceAtLeast(1) } ?: 0

    fun render(st: MenuState) {
        val scanGeneration = st.spectrum?.scanGeneration ?: 0L
        if (!st.radioReady || scanGeneration != seenScanGeneration) {
            lastSweep.invalidate()
            seenScanGeneration = if (st.radioReady) scanGeneration else 0L
        }
        state = st
        // A saved completed Channel Scan remains recommendation-grade during the next pass.
        if (!st.scanning) st.spectrum?.let { lastSweep.note(it, SystemClock.elapsedRealtime()) }
        scanButton.isEnabled = st.radioReady && (!st.scanning || st.scanCanStop)
        scanButton.say(str(if (st.scanning) {
            if (st.scanCanStop) R.string.scan_stop else R.string.scan_running
        } else R.string.scan))
        scanText.sayOrGo(when {
            st.scanning -> str(R.string.scan_progress, st.scanStep, st.scanSteps)
            !st.radioReady -> ""
            st.scanFoundNothing -> str(R.string.scan_found_nothing)
            st.found.isEmpty() -> str(R.string.scan_hint)
            else -> ""
        })
        if (st.found != foundShown) {
            foundShown = st.found
            showFound(st.found)
        }
        // Snapshots arrive asynchronously and are intentionally excluded from Found equality.
        for (tile in tiles) {
            tile.bars = tile.channel?.let { barsOn(it) } ?: 0
            tile.snapshot = tile.channel?.let { snapshotOn(it) }
        }
        showMarks()
    }

    /** A chip for each of [found], the strongest first. */
    private fun showFound(found: List<Found>) {
        foundRow.removeAllViews()
        for (f in found.sortedByDescending { it.snrDb }) {
            // a signal further than that from any channel is shown, saved and tuned by its own frequency; HDZero
            // found is on one of HDZero's own channels (R7, not F8)
            val ch = if (f.hdz) HdzBand.channelAt(f.mhz, Channels.SAME_CHANNEL_MHZ)
                else Channels.nearest(f.mhz, s.band, Channels.SAME_CHANNEL_MHZ)
            val name = ch?.name ?: "${f.mhz.roundToInt()}"
            val chip = FoundChip(ctx, if (f.hdz) "HDZ $name" else name, barsFor(f.snrDb).coerceAtLeast(1))
            chip.isEnabled = true
            chip.setOnClickListener {
                s.choose(ch, f.mhz, f.hdz)
                syncChannel()
                on.onTune()
            }
            foundRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(8f) })
        }
    }

    companion object {
        /** The channel tiles: so many to a row, so far apart (dp), and no lower than this (dp) in a third row. */
        private const val TILES_PER_ROW = 4
        private const val TILE_GAP_DP = 8f
        const val TILE_MIN_DP = 42f
        /** From the top down (dp): the gap above the tiles; the gap above what their marks say, and its height; the gap
         * above the scan row, and its height. */
        private const val TILES_TOP_DP = 12f
        private const val MARKS_TOP_DP = 10f
        private const val MARKS_ROW_DP = 18f
        private const val SCAN_TOP_DP = 14f
        private const val SCAN_ROW_DP = 40f
        /** The height (dp) of everything on the page but its rows of tiles and the gaps between them. */
        private const val REST_DP = 2 * MenuView.PAGE_PAD_DP + BandPickers.ROW_DP + TILES_TOP_DP + MARKS_TOP_DP + MARKS_ROW_DP +
            SCAN_TOP_DP + SCAN_ROW_DP
    }
}
