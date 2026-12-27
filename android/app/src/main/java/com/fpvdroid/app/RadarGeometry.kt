package com.fpvdroid.app

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.acos
import kotlin.math.asin

/** A geographic position. Altitude is optional because phone and flight-controller altitude may use different datums. */
data class RadarGeoPoint(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
)

/**
 * Direction guidance in radar-local coordinates.
 *
 * x/y are normalized to the radar radius (positive x is screen-right, positive y is screen-down).
 * dotScale and alpha are animated together with the near-range transition.
 */
data class RadarGuidance(
    val distanceMeters: Double,
    val x: Float,
    val y: Float,
    val dotScale: Float,
    val alpha: Float,
    val nearBlend: Float,
)

/**
 * Pure geometry for the drone-direction radar.
 *
 * [deviceToEnu] is Android's 3x3 rotation matrix in row-major order, remapped for the current display rotation.
 * It maps a vector in device coordinates into East/North/Up world coordinates. The display's outward normal is
 * device +Z. This class deliberately owns no sensors, location listeners, UI objects, or lifecycle.
 */
object RadarGeometry {
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MAX_DISTANCE_GAIN = 2.5
    private const val DISTANCE_GAIN_METERS = 50.0
    private const val DEFAULT_NEAR_RANGE_METERS = 20.0
    private const val DEFAULT_MAX_DOT_SCALE = 4f

    /**
     * Returns null for invalid coordinates or an invalid orientation matrix. Accuracy/staleness checks belong to
     * the Android sensor/location adapter, which has access to timestamps and platform accuracy metadata.
     */
    fun calculate(
        phone: RadarGeoPoint,
        drone: RadarGeoPoint,
        deviceToEnu: FloatArray,
        nearRangeMeters: Double = DEFAULT_NEAR_RANGE_METERS,
        maxDotScale: Float = DEFAULT_MAX_DOT_SCALE,
    ): RadarGuidance? {
        if (!valid(phone) || !valid(drone) || deviceToEnu.size != 9 ||
            deviceToEnu.any { !it.isFinite() } || nearRangeMeters <= 0.0 ||
            !nearRangeMeters.isFinite() || maxDotScale < 1f || !maxDotScale.isFinite()
        ) return null

        val lat1 = Math.toRadians(phone.latitude)
        val lat2 = Math.toRadians(drone.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(drone.longitude - phone.longitude)
        val a = (sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)).coerceIn(0.0, 1.0)
        val horizontalDistance = 2.0 * EARTH_RADIUS_METERS * asin(sqrt(a))
        val altitudeDelta = if (phone.altitudeMeters != null && drone.altitudeMeters != null)
            drone.altitudeMeters - phone.altitudeMeters else 0.0
        val distance = sqrt(horizontalDistance * horizontalDistance + altitudeDelta * altitudeDelta)

        if (distance < 0.01) {
            return RadarGuidance(0.0, 0f, 0f, maxDotScale, 0f, 1f)
        }

        // Initial geodesic bearing, clockwise from true north, converted to an ENU unit vector.
        val bearing = atan2(
            sin(dLon) * cos(lat2),
            cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon),
        )
        val horizontalUnit = if (horizontalDistance > 0.01) horizontalDistance / distance else 0.0
        val east = sin(bearing) * horizontalUnit
        val north = cos(bearing) * horizontalUnit
        val up = altitudeDelta / distance

        // R maps device vectors to world ENU; R-transpose maps the target direction back into device axes.
        val localX = deviceToEnu[0] * east + deviceToEnu[3] * north + deviceToEnu[6] * up
        val localY = deviceToEnu[1] * east + deviceToEnu[4] * north + deviceToEnu[7] * up
        val localZ = (deviceToEnu[2] * east + deviceToEnu[5] * north + deviceToEnu[8] * up).coerceIn(-1.0, 1.0)

        // The dot follows the projection of the drone direction onto the display plane. Its radius is angular
        // error (0..pi), with a bounded distance gain so distant guidance is more sensitive but never unbounded.
        val planeLength = sqrt(localX * localX + localY * localY)
        val angle = acos(localZ)
        val gain = (1.0 + horizontalDistance / (horizontalDistance + DISTANCE_GAIN_METERS) *
            (MAX_DISTANCE_GAIN - 1.0)).coerceIn(1.0, MAX_DISTANCE_GAIN)
        val radial = (angle / PI * gain).coerceIn(0.0, 1.0)
        val directionX = if (planeLength > 1e-8) localX / planeLength else 0.0
        val directionY = if (planeLength > 1e-8) -localY / planeLength else 0.0

        val nearBlend = (1.0 - distance / nearRangeMeters).coerceIn(0.0, 1.0)
        val positionScale = 1.0 - nearBlend
        return RadarGuidance(
            distanceMeters = distance,
            x = (directionX * radial * positionScale).toFloat(),
            y = (directionY * radial * positionScale).toFloat(),
            dotScale = (1.0 + (maxDotScale - 1.0) * nearBlend).toFloat(),
            alpha = (1.0 - nearBlend).toFloat(),
            nearBlend = nearBlend.toFloat(),
        )
    }

    private fun valid(point: RadarGeoPoint): Boolean =
        point.latitude.isFinite() && point.latitude in -90.0..90.0 &&
            point.longitude.isFinite() && point.longitude in -180.0..180.0 &&
            (point.altitudeMeters == null || point.altitudeMeters.isFinite())
}
