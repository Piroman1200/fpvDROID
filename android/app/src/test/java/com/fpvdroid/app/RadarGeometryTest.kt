package com.fpvdroid.app

import org.junit.Assert.*
import org.junit.Test

class RadarGeometryTest {
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    @Test
    fun targetAlongScreenNormalIsCentered() {
        val result = RadarGeometry.calculate(
            RadarGeoPoint(0.0, 0.0, 0.0), RadarGeoPoint(0.0, 0.0, 100.0), identity,
        )!!
        assertEquals(0f, result.x, 0.0001f)
        assertEquals(0f, result.y, 0.0001f)
        assertEquals(100.0, result.distanceMeters, 0.01)
    }

    @Test
    fun targetToScreenRightProducesPositiveHorizontalCorrection() {
        val result = RadarGeometry.calculate(
            RadarGeoPoint(0.0, 0.0), RadarGeoPoint(0.0, 0.001), identity,
        )!!
        assertTrue(result.x > 0f)
        assertEquals(0f, result.y, 0.0001f)
        assertTrue(result.distanceMeters in 110.0..112.0)
    }

    @Test
    fun eastPositiveDeclinationRotatesTrueNorthIntoMagneticEast() {
        val result = RadarGeometry.calculate(
            RadarGeoPoint(0.0, 0.0), RadarGeoPoint(0.001, 0.0), identity,
            northDeclinationDegrees = 90.0,
        )!!
        assertTrue("East-positive declination must rotate true north toward screen-right.", result.x > 0f)
        assertEquals(0f, result.y, 0.0001f)
    }

    @Test
    fun rejectsNonFiniteMagneticDeclination() {
        assertNull(RadarGeometry.calculate(
            RadarGeoPoint(0.0, 0.0), RadarGeoPoint(0.0, 0.001), identity,
            northDeclinationDegrees = Double.NaN,
        ))
    }

    @Test
    fun nearRangePropertiesShareOneTransitionProgress() {
        val phone = RadarGeoPoint(0.0, 0.0)
        val atTwenty = RadarGeometry.calculate(phone, RadarGeoPoint(0.0, 20.0 / 111_195.0), identity)!!
        val atTen = RadarGeometry.calculate(phone, RadarGeoPoint(0.0, 10.0 / 111_195.0), identity)!!
        val atZero = RadarGeometry.calculate(phone, phone, identity)!!
        assertEquals(0f, atTwenty.nearBlend, 0.01f)
        assertEquals(0.5f, atTen.nearBlend, 0.02f)
        assertEquals(1f, atZero.nearBlend, 0.0001f)
        assertEquals(4f, atZero.dotScale, 0.0001f)
        assertEquals(0f, atZero.alpha, 0.0001f)
        assertEquals(0f, atZero.x, 0.0001f)
        assertEquals(0f, atZero.y, 0.0001f)
    }

    @Test
    fun rejectsInvalidCoordinatesAndOrientation() {
        assertNull(RadarGeometry.calculate(RadarGeoPoint(91.0, 0.0), RadarGeoPoint(0.0, 0.0), identity))
        assertNull(RadarGeometry.calculate(RadarGeoPoint(0.0, 0.0), RadarGeoPoint(0.0, 0.0), floatArrayOf(1f, 2f)))
        assertNull(RadarGeometry.calculate(
            RadarGeoPoint(0.0, 0.0), RadarGeoPoint(0.0, 0.0), identity.copyOf().apply { this[0] = Float.NaN },
        ))
    }

    @Test
    fun locationFixMustHaveFiniteAccuracyWithinLimit() {
        assertTrue(RadarSensorController.acceptsLocationAccuracy(true, 10f))
        assertTrue(RadarSensorController.acceptsLocationAccuracy(true, 50f))
        assertFalse(RadarSensorController.acceptsLocationAccuracy(false, 1f))
        assertFalse(RadarSensorController.acceptsLocationAccuracy(true, 50.1f))
        assertFalse(RadarSensorController.acceptsLocationAccuracy(true, Float.NaN))
        assertFalse(RadarSensorController.acceptsLocationAccuracy(true, Float.POSITIVE_INFINITY))
        assertFalse(RadarSensorController.acceptsLocationAccuracy(true, -1f))
    }
}
