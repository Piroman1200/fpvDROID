package com.fpvdroid.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.SystemClock

/**
 * Lifecycle-bound phone location/orientation adapter for RadarGeometry.
 * Requires location permission; rejects stale, inaccurate, or unreliable inputs instead of drawing false guidance.
 */
class RadarSensorController(
    context: Context,
    private val displayRotation: () -> Int,
    private val onGuidance: (RadarGuidance?) -> Unit,
) : SensorEventListener, LocationListener {
    private val appContext = context.applicationContext
    private val locations = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sensors = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sensors.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    @Volatile private var phoneLocation: Location? = null
    @Volatile private var rotation: FloatArray? = null
    @Volatile private var rotationAtNs = 0L
    @Volatile private var rotationReliable = false
    @Volatile private var drone: RadarGeoPoint? = null
    @Volatile private var droneAtMs = 0L
    @Volatile private var active = false

    fun updateDrone(position: RadarGeoPoint?, receivedAtMs: Long) {
        drone = position
        droneAtMs = receivedAtMs
        publish()
    }

    fun start(): Boolean {
        if (active) return true
        val fine = appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = appContext.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            onGuidance(null)
            return false
        }
        active = true
        rotationSensor?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        try {
            val providers = buildList {
                if (fine && locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
                if (locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
            }
            providers.forEach { provider ->
                try { locations.requestLocationUpdates(provider, LOCATION_INTERVAL_MS, LOCATION_MIN_DISTANCE_M, this) }
                catch (_: SecurityException) { }
                try {
                    locations.getLastKnownLocation(provider)?.let { candidate ->
                        val current = phoneLocation
                        if (current == null || candidate.time > current.time) phoneLocation = candidate
                    }
                } catch (_: SecurityException) { }
            }
        } catch (_: RuntimeException) {
            // A provider can disappear while the app is starting; the remaining source may still work.
        }
        publish()
        return true
    }

    fun stop() {
        active = false
        sensors.unregisterListener(this)
        try { locations.removeUpdates(this) } catch (_: SecurityException) { }
        rotation = null
        rotationAtNs = 0L
        rotationReliable = false
        phoneLocation = null
        onGuidance(null)
    }

    override fun onLocationChanged(location: Location) {
        if (!active) return
        // A missing accuracy estimate is not evidence of a good fix. Keep the last
        // accepted location and let its normal age limit expire instead of replacing
        // it with an unqualified or inaccurate sample.
        if (acceptsLocationAccuracy(location.hasAccuracy(), location.accuracy)) {
            phoneLocation = location
        }
        publish()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) { publish() }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
                event.sensor.type != Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)) return
        val raw = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(raw, event.values)
        val remapped = FloatArray(9)
        val axes = when (displayRotation()) {
            android.view.Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            android.view.Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            android.view.Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(raw, axes.first, axes.second, remapped)
        rotation = remapped
        rotationAtNs = event.timestamp
        rotationReliable = event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
        publish()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_ROTATION_VECTOR ||
            sensor?.type == Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR) {
            rotationReliable = accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE
            publish()
        }
    }

    private fun publish() {
        if (!active) return
        val nowMs = SystemClock.elapsedRealtime()
        val loc = phoneLocation
        val matrix = rotation
        val target = drone
        val locAge = loc?.let { System.currentTimeMillis() - it.time } ?: Long.MAX_VALUE
        val orientationAge = (SystemClock.elapsedRealtimeNanos() - rotationAtNs) / 1_000_000L
        val targetAge = nowMs - droneAtMs
        if (loc == null || !loc.hasAccuracy() || loc.accuracy > MAX_LOCATION_ACCURACY_M ||
            locAge !in 0..MAX_LOCATION_AGE_MS || matrix == null || !rotationReliable ||
            orientationAge !in 0..MAX_ORIENTATION_AGE_MS || target == null ||
            targetAge !in 0..MAX_DRONE_AGE_MS
        ) {
            onGuidance(null)
            return
        }
        val phone = RadarGeoPoint(loc.latitude, loc.longitude, loc.altitude.takeIf { loc.hasAltitude() })
        onGuidance(RadarGeometry.calculate(phone, target, matrix))
    }

    companion object {
        internal fun acceptsLocationAccuracy(hasAccuracy: Boolean, accuracyMeters: Float): Boolean =
            hasAccuracy && accuracyMeters.isFinite() && accuracyMeters in 0f..MAX_LOCATION_ACCURACY_M

        private const val LOCATION_INTERVAL_MS = 1000L
        private const val LOCATION_MIN_DISTANCE_M = 2f
        private const val MAX_LOCATION_ACCURACY_M = 50f
        private const val MAX_LOCATION_AGE_MS = 5000L
        private const val MAX_ORIENTATION_AGE_MS = 1000L
        private const val MAX_DRONE_AGE_MS = 2500L
    }
}
