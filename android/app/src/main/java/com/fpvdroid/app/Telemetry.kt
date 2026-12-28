package com.fpvdroid.app

/** The selected telemetry input. Wi-Fi and Bluetooth are connection methods, not separate sources. */
enum class TelemetrySource(val label: Int) {
    OFF(R.string.choice_off),
    ELRS_BACKPACK(R.string.telemetry_source_backpack),
    HDZERO(R.string.system_hdzero),
}

data class TelemetryField(val id: String, val name: String, val value: String, val unit: String = "")

data class TelemetryReading(
    val id: String,
    val name: String,
    val value: String,
    val unit: String,
    val source: TelemetrySource,
    val receivedAtMs: Long,
)

data class TelemetryDisplay(
    val id: String,
    val name: String,
    val value: String,
    val unit: String,
    val fresh: Boolean,
    val receivedAtMs: Long,
)

/**
 * Bounded, source-scoped registry of parameters observed on the wire.
 * It has no catalogue of expected fields: a parameter appears only after an adapter reports it.
 */
class TelemetryRegistry(
    private val maxEntries: Int = MAX_ENTRIES,
    private val freshForMs: Long = FRESH_FOR_MS,
) {
    private val readings = LinkedHashMap<String, TelemetryReading>()

    var source: TelemetrySource = TelemetrySource.OFF
        private set
    var discoveryEnabled: Boolean = false
        private set

    @Synchronized
    fun selectSource(next: TelemetrySource) {
        if (source == next) return
        source = next
        readings.clear()
    }

    @Synchronized
    fun setDiscoveryEnabled(enabled: Boolean) {
        if (discoveryEnabled == enabled) return
        discoveryEnabled = enabled
        if (!enabled) readings.clear()
    }

    /** False when discovery is off, the source is not selected, or the identifier is invalid. */
    @Synchronized
    fun observe(
        from: TelemetrySource,
        id: String,
        name: String,
        value: String,
        unit: String = "",
        receivedAtMs: Long,
    ): Boolean {
        if (!discoveryEnabled || source == TelemetrySource.OFF || from != source || id.isBlank()) return false
        if (!readings.containsKey(id) && readings.size >= maxEntries) {
            val oldest = readings.keys.firstOrNull() ?: return false
            readings.remove(oldest)
        }
        readings[id] = TelemetryReading(
            id = id,
            name = name.ifBlank { id },
            value = value,
            unit = unit,
            source = from,
            receivedAtMs = receivedAtMs,
        )
        return true
    }

    @Synchronized
    fun snapshot(nowMs: Long): List<TelemetryDisplay> = readings.values.map { reading ->
        TelemetryDisplay(
            id = reading.id,
            name = reading.name,
            value = reading.value,
            unit = reading.unit,
            fresh = nowMs >= reading.receivedAtMs && nowMs - reading.receivedAtMs <= freshForMs,
            receivedAtMs = reading.receivedAtMs,
        )
    }

    companion object {
        const val MAX_ENTRIES = 128
        const val FRESH_FOR_MS = 2500L
    }
}
