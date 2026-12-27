package com.fpvdroid.app

import android.app.AlertDialog
import android.graphics.Color
import android.view.View
import android.widget.EditText
import android.text.InputType
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** The Telemetry settings page and its live list of parameters observed by [TelemetryRegistry]. */
class TelemetryPage(
    private val page: LinearLayout,
    private val s: Settings,
    private val registry: TelemetryRegistry,
    private val changed: () -> Unit,
) {
    private val ctx = page.context
    private val sourceButton = PillButton(ctx, ctx.getString(s.telemetrySource.label)).apply {
        setOnClickListener { chooseSource() }
    }
    private val sourceRow: SettingRow
    private val portButton = PillButton(ctx, s.backpackUdpPort.toString()).apply { setOnClickListener { chooseBackpackPort() } }
    private val portRow = SettingRow(ctx, ctx.getString(R.string.telemetry_backpack_port),
        ctx.getString(R.string.telemetry_backpack_port_detail), portButton)
    private val portDivider = divider(ctx)
    private val discoveryRow: SettingRow
    private val radarRow: SettingRow
    private val discoveryToggle: Toggle
    private val radarToggle: Toggle
    private val listHeader: SettingRow
    private val listViews = ArrayList<View>()
    private val valueViews = LinkedHashMap<String, TextView>()
    private var renderedIds: List<Pair<String, String>>? = null

    init {
        if (s.telemetrySource == TelemetrySource.OFF) {
            s.discoverTelemetry = false
            s.radarMode = false
            registry.setDiscoveryEnabled(false)
        }
        registry.selectSource(s.telemetrySource)
        registry.setDiscoveryEnabled(s.discoverTelemetry)
        sourceRow = SettingRow(ctx, ctx.getString(R.string.telemetry_source), ctx.getString(R.string.telemetry_source_detail),
            sourceButton)
        discoveryToggle = Toggle(ctx, s.discoverTelemetry) { enabled ->
            s.discoverTelemetry = enabled
            registry.setDiscoveryEnabled(enabled)
            if (enabled && !(listHeader.control as SectionArrow).isOpen)
                listHeader.control.performClick()
            updateListVisibility()
            changed()
        }
        radarToggle = Toggle(ctx, s.radarMode) { enabled ->
            s.radarMode = enabled
            changed()
        }
        listHeader = SettingRow(ctx, ctx.getString(R.string.telemetry_discovered), "",
            SectionArrow(ctx) { expanded -> showRows(expanded && s.discoverTelemetry, listViews) })

        page.addView(sourceRow)
        page.addView(divider(ctx))
        discoveryRow = SettingRow(ctx, ctx.getString(R.string.telemetry_discover), ctx.getString(R.string.telemetry_discover_detail),
            discoveryToggle)
        radarRow = SettingRow(ctx, ctx.getString(R.string.telemetry_radar), ctx.getString(R.string.telemetry_radar_detail),
            radarToggle)
        page.addView(discoveryRow)
        page.addView(divider(ctx))
        page.addView(radarRow)
        page.addView(divider(ctx))
        page.addView(portRow)
        page.addView(portDivider)
        page.addView(listHeader)
        if (s.discoverTelemetry) (listHeader.control as SectionArrow).setOpen(true, notify = false)
        render(emptyList())
        updateListVisibility()
    }

    /** Called with the registry snapshot from the activity's regular UI refresh. */
    fun render(items: List<TelemetryDisplay>) {
        val ids = items.map { it.id to it.name }
        if (ids != renderedIds) {
            renderedIds = ids
            for (view in listViews) page.removeView(view)
            listViews.clear()
            valueViews.clear()
            if (items.isEmpty()) {
                val empty = label(ctx, ctx.getString(R.string.telemetry_waiting), 12.5f, Skin.TEXT_2)
                empty.setPadding(page.dpi(16f), page.dpi(8f), 0, page.dpi(8f))
                listViews += divider(ctx, page.dpi(16f))
                listViews += empty
                for (view in listViews) page.addView(view)
            } else {
                for (item in items) {
                    val line = divider(ctx, page.dpi(16f))
                    listViews += line
                    page.addView(line)
                    val value = label(ctx, "", 13.5f, Skin.TEXT, medium = true)
                    valueViews[item.id] = value
                    val row = SettingRow(ctx, item.name, item.id, value).apply {
                        setPadding(page.dpi(16f), paddingTop, paddingRight, paddingBottom)
                    }
                    listViews += row
                    page.addView(row)
                }
            }
        }
        for (item in items) {
            val value = valueViews[item.id] ?: continue
            value.text = item.value + if (item.unit.isBlank()) "" else " ${item.unit}"
            value.setTextColor(if (item.fresh) Skin.TEXT else Color.GRAY)
            value.contentDescription = if (item.fresh) value.text else ctx.getString(R.string.telemetry_stale, value.text)
        }
        updateAvailability()
        updateListVisibility()
    }

    private fun updateAvailability() {
        val available = s.telemetrySource != TelemetrySource.OFF
        discoveryRow.setAvailable(available)
        radarRow.setAvailable(available)
        val backpack = s.telemetrySource == TelemetrySource.ELRS_BACKPACK
        portRow.visibility = if (backpack) View.VISIBLE else View.GONE
        portDivider.visibility = if (backpack) View.VISIBLE else View.GONE
    }

    private fun updateListVisibility() {
        val enabled = s.discoverTelemetry && s.telemetrySource != TelemetrySource.OFF
        listHeader.visibility = if (enabled) View.VISIBLE else View.GONE
        showRows(enabled && (listHeader.control as SectionArrow).isOpen, listViews)
    }

    private fun chooseBackpackPort() {
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(s.backpackUdpPort.toString())
            setSelection(text.length)
            setPadding(page.dpi(20f), page.dpi(12f), page.dpi(20f), page.dpi(8f))
        }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.telemetry_backpack_port)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val port = input.text.toString().toIntOrNull()
                if (port == null || port !in 1..65535) {
                    Toast.makeText(ctx, R.string.telemetry_invalid_port, Toast.LENGTH_LONG).show()
                } else {
                    s.backpackUdpPort = port
                    portButton.text = port.toString()
                    changed()
                }
            }
            .show()
    }

    private fun chooseSource() {
        val labels = TelemetrySource.entries.map { ctx.getString(it.label) }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.telemetry_source)
            .setSingleChoiceItems(labels.toTypedArray(), s.telemetrySource.ordinal) { dialog, index ->
                dialog.dismiss()
                selectSource(TelemetrySource.entries[index])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun selectSource(next: TelemetrySource) {
        if (next == s.telemetrySource) return
        s.telemetrySource = next
        registry.selectSource(next)
        sourceButton.text = ctx.getString(next.label)
        if (next == TelemetrySource.OFF) {
            s.discoverTelemetry = false
            s.radarMode = false
            discoveryToggle.set(false, animate = false)
            radarToggle.set(false, animate = false)
            registry.setDiscoveryEnabled(false)
        }
        render(emptyList())
        updateAvailability()
        changed()
    }

    fun sync() {
        sourceButton.text = ctx.getString(s.telemetrySource.label)
        portButton.text = s.backpackUdpPort.toString()
        discoveryToggle.set(s.discoverTelemetry, animate = false)
        radarToggle.set(s.radarMode, animate = false)
        updateAvailability()
        updateListVisibility()
    }
}
