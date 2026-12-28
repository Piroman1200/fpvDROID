package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Telemetry menu defaults and the expanded-by-default discovery list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = AppHarness.PHONE, shadows = [RecordingUsbManager::class])
class TelemetryPageScenariosTest : MenuScenarioSteps() {
    @Test
    fun sourceOffIsTheDefaultAndDisablesTelemetryDependentSettings() {
        running()
        showTab(R.string.tab_telemetry)

        assertEquals(TelemetrySource.OFF, savedSettings().telemetrySource)
        assertFalse(savedSettings().discoverTelemetry)
        assertFalse(savedSettings().radarMode)
        assertFalse(control(R.string.telemetry_discover).isEnabled)
        assertFalse(control(R.string.telemetry_radar).isEnabled)
    }

    @Test
    fun persistedDiscoveryStartsExpandedWhenTheTelemetryPageIsOpened() {
        Settings(app).apply {
            telemetrySource = TelemetrySource.ELRS_BACKPACK
            discoverTelemetry = true
        }
        running()
        showTab(R.string.tab_telemetry)

        val arrow = control(R.string.telemetry_discovered) as SectionArrow
        assertTrue(arrow.isOpen)
        assertTrue(arrow.isShown)
        assertTrue(views(menu).any { it is android.widget.TextView && it.text == str(R.string.telemetry_waiting) })
    }

    @Test
    fun selectingOffStopsDiscoveryAndTurnsOffRadar() {
        Settings(app).apply {
            telemetrySource = TelemetrySource.ELRS_BACKPACK
            discoverTelemetry = true
            radarMode = true
        }
        running()
        showTab(R.string.tab_telemetry)
        click(control(R.string.telemetry_source))
        val chooser = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        chooser.listView.performItemClick(null, 0, 0)
        settle()

        assertEquals(TelemetrySource.OFF, savedSettings().telemetrySource)
        assertFalse(savedSettings().discoverTelemetry)
        assertFalse(savedSettings().radarMode)
        assertFalse(control(R.string.telemetry_discover).isEnabled)
        assertFalse(control(R.string.telemetry_radar).isEnabled)
    }
    @Test
    fun backpackUdpListenPortCanBeConfiguredAndPersisted() {
        Settings(app).apply { telemetrySource = TelemetrySource.ELRS_BACKPACK }
        running()
        showTab(R.string.tab_telemetry)

        click(control(R.string.telemetry_backpack_port))
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val input = viewsIn(requireNotNull(dialog.window).decorView).filterIsInstance<android.widget.EditText>().single()
        input.setText("14600")
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        settle()

        assertEquals(14600, savedSettings().backpackUdpPort)
    }

}
