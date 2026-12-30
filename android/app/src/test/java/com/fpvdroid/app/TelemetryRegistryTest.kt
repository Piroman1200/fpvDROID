package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class TelemetryRegistryTest {
    @Test
    fun doesNotAcceptDataWhenOffOrDiscoveryDisabled() {
        val registry = TelemetryRegistry()
        assertFalse(registry.observe(TelemetrySource.ELRS_BACKPACK, "gps.lat", "Latitude", "51.0", receivedAtMs = 10))
        registry.selectSource(TelemetrySource.ELRS_BACKPACK)
        assertFalse(registry.observe(TelemetrySource.ELRS_BACKPACK, "gps.lat", "Latitude", "51.0", receivedAtMs = 10))
        assertTrue(registry.snapshot(10).isEmpty())
    }

    @Test
    fun acceptsOnlyTheSelectedSourceAndPreservesObservedValues() {
        val registry = TelemetryRegistry()
        registry.selectSource(TelemetrySource.ELRS_BACKPACK)
        registry.setDiscoveryEnabled(true)
        assertFalse(registry.observe(TelemetrySource.HDZERO, "gps.lat", "Latitude", "51.0", receivedAtMs = 10))
        assertTrue(registry.observe(TelemetrySource.ELRS_BACKPACK, "gps.lat", "Latitude", "51.0", "deg", 10))
        assertTrue(registry.observe(TelemetrySource.ELRS_BACKPACK, "gps.lon", "Longitude", "19.0", "deg", 20))
        val values = registry.snapshot(20)
        assertEquals(listOf("gps.lat", "gps.lon"), values.map { it.id })
        assertEquals("51.0", values[0].value)
        assertEquals("deg", values[0].unit)
        assertTrue(values.all { it.fresh })
    }

    @Test
    fun updatesInPlaceAndMarksOldValuesStale() {
        val registry = TelemetryRegistry()
        registry.selectSource(TelemetrySource.HDZERO)
        registry.setDiscoveryEnabled(true)
        registry.observe(TelemetrySource.HDZERO, "voltage", "Voltage", "16.2", "V", 100)
        registry.observe(TelemetrySource.HDZERO, "gps", "GPS fix", "3D", receivedAtMs = 110)
        registry.observe(TelemetrySource.HDZERO, "voltage", "Voltage", "16.1", "V", 200)
        val values = registry.snapshot(200 + TelemetryRegistry.FRESH_FOR_MS + 1)
        assertEquals(listOf("voltage", "gps"), values.map { it.id })
        assertEquals("16.1", values[0].value)
        assertFalse(values[0].fresh)
        assertFalse(values[1].fresh)
    }

    @Test
    fun switchingSourceAndDisablingDiscoveryClearOldValues() {
        val registry = TelemetryRegistry()
        registry.selectSource(TelemetrySource.ELRS_BACKPACK)
        registry.setDiscoveryEnabled(true)
        registry.observe(TelemetrySource.ELRS_BACKPACK, "rssi", "RSSI", "-70", receivedAtMs = 100)
        registry.selectSource(TelemetrySource.HDZERO)
        assertTrue(registry.snapshot(100).isEmpty())
        registry.observe(TelemetrySource.HDZERO, "voltage", "Voltage", "16.0", "V", 200)
        registry.setDiscoveryEnabled(false)
        assertTrue(registry.snapshot(200).isEmpty())
        assertFalse(registry.observe(TelemetrySource.HDZERO, "voltage", "Voltage", "15.9", "V", 300))
    }

    @Test
    fun registryIsBoundedAndEvictsOldestIdentifier() {
        val registry = TelemetryRegistry(maxEntries = 2)
        registry.selectSource(TelemetrySource.ELRS_BACKPACK)
        registry.setDiscoveryEnabled(true)
        registry.observe(TelemetrySource.ELRS_BACKPACK, "one", "One", "1", receivedAtMs = 1)
        registry.observe(TelemetrySource.ELRS_BACKPACK, "two", "Two", "2", receivedAtMs = 2)
        registry.observe(TelemetrySource.ELRS_BACKPACK, "three", "Three", "3", receivedAtMs = 3)
        assertEquals(listOf("two", "three"), registry.snapshot(3).map { it.id })
    }
}
