package com.fpvdroid.app

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.acos
import kotlin.math.asin

/** A geographic position. Altitude is optional because phone and flight-controller altitude may use different datums. */
data class RadarGeoPoint(val latitude: Double, val longitude: Double, val altitudeMeters: Double? = null)

/** Direction guidance in radar-local coordinates. */
data class RadarGuidance(
    val distanceMeters: Double, val x: Float, val y: Float, val dotScale: Float, val alpha: Float, val nearBlend: Float,
)

/**
 * Pure radar geometry. [deviceToEnu] is Android's display-remapped rotation matrix. Android's rotation-vector
 * world frame is referenced to magnetic north; [northDeclinationDegrees] converts true-north GPS bearings into
 * that magnetic world frame. East-positive declination means magnetic north lies east of true north, so it is
 * subtracted from the true bearing.
 */
object RadarGeometry {
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MAX_DISTANCE_GAIN = 2.5
    private const val DISTANCE_GAIN_METERS = 50.0
    private const val DEFAULT_NEAR_RANGE_METERS = 20.0
    private const val DEFAULT_MAX_DOT_SCALE = 4f

    fun calculate(
        phone: RadarGeoPoint,
        drone: RadarGeoPoint,
        deviceToEnu: FloatArray,
        nearRangeMeters: Double = DEFAULT_NEAR_RANGE_METERS,
        maxDotScale: Float = DEFAULT_MAX_DOT_SCALE,
        northDeclinationDegrees: Double = 0.0,
    ): RadarGuidance? {
        if (!valid(phone) || !valid(drone) || deviceToEnu.size != 9 ||
            deviceToEnu.any { !it.isFinite() } || nearRangeMeters <= 0.0 ||
            !nearRangeMeters.isFinite() || maxDotScale < 1f || !maxDotScale.isFinite() ||
            !northDeclinationDegrees.isFinite()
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

        if (distance < 0.01) return RadarGuidance(0.0, 0f, 0f, maxDotScale, 0f, 1f)

        // Geodesic GPS bearing is true-north referenced; subtract east-positive declination for Android's magnetic frame.
        val trueBearing = atan2(
            sin(dLon) * cos(lat2),
            cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon),
        )
        val magneticBearing = trueBearing - Math.toRadians(northDeclinationDegrees)
        val horizontalUnit = if (horizontalDistance > 0.01) horizontalDistance / distance else 0.0
        val east = sin(magneticBearing) * horizontalUnit
        val north = cos(magneticBearing) * horizontalUnit
        val up = altitudeDelta / distance

        val localX = deviceToEnu[0] * east + deviceToEnu[3] * north + deviceToEnu[6] * up
        val localY = deviceToEnu[1] * east + deviceToEnu[4] * north + deviceToEnu[7] * up
        val localZ = (deviceToEnu[2] * east + deviceToEnu[5] * north + deviceToEnu[8] * up).coerceIn(-1.0, 1.0)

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
