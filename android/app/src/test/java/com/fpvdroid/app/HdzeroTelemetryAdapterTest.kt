package com.fpvdroid.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HdzeroTelemetryAdapterTest {
    @Test
    fun exposesDocumentedRawVtxStatusFields() {
        val status = RadioStatus.parse(
            """{"kind":"hdzero","link":{"status_available":true,"fc":"BTFL","video_format":3,"temperature_level":5,"font_id":2,"camera_id":1,"fc_lock":1,"aspect_ratio_code":170,"firmware":"1.2.3"}}"""
        )
        val link = status.hdzLink!!
        assertTrue(link.statusAvailable)
        val fields = HdzeroTelemetryAdapter.fields(link)
        assertEquals(
            listOf(
                "hdzero.fc",
                "hdzero.video_format",
                "hdzero.temperature_level",
                "hdzero.font_id",
                "hdzero.camera_id",
                "hdzero.fc_lock",
                "hdzero.aspect_ratio_code",
                "hdzero.firmware",
            ),
            fields.map { it.id },
        )
        assertEquals("BTFL", fields.first { it.id == "hdzero.fc" }.value)
        assertEquals("5", fields.first { it.id == "hdzero.temperature_level" }.value)
        assertEquals("0xAA", fields.first { it.id == "hdzero.aspect_ratio_code" }.value)
        assertEquals("1.2.3", fields.first { it.id == "hdzero.firmware" }.value)
        assertFalse(fields.any { it.unit == "°C" })
    }

    @Test
    fun omitsFieldsWhenTheVtxHasNotSentAStatusPacket() {
        val status = RadioStatus.parse(
            """{"kind":"hdzero","link":{"status_available":false,"fc":"","packets":12,"bad":1}}"""
        )
        assertTrue(HdzeroTelemetryAdapter.fields(status.hdzLink!!).isEmpty())
    }

    @Test
    fun omitsUnknownFieldsRatherThanInventingDefaults() {
        val status = RadioStatus.parse(
            """{"kind":"hdzero","link":{"status_available":true,"fc":"","temperature_level":-1,"firmware":""}}"""
        )
        assertTrue(HdzeroTelemetryAdapter.fields(status.hdzLink!!).isEmpty())
    }
}
