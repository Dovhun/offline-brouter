package com.offlinebrouter.nav

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.offlinebrouter.R
import com.offlinebrouter.fit.GeoJsonRouteParser
import com.offlinebrouter.server.BRouterEngine
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Foreground-only GPS (1 Hz FusedLocationProvider) + Compass (5-8 Hz TYPE_ROTATION_VECTOR)
 * provider wired as a DefaultLifecycleObserver. Pauses immediately in onStop().
 */
class LocationCompassProvider(
    private val activity: ComponentActivity,
    private val bRouterEngine: BRouterEngine,
    private val webViewProvider: () -> WebView,
) : DefaultLifecycleObserver, SensorEventListener {

    private val fusedClient = LocationServices.getFusedLocationProviderClient(activity)
    private val sensorManager = activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    private var hudEnabled = false
    private var sensorsActive = false
    private var lastLocation: Location? = null
    private var smoothedAzimuthDeg: Double? = null
    private var lastJsPushMs: Long = 0L

    private var cachedGeoJson: String? = null
    private var cachedParsedRoute: GeoJsonRouteParser.ParsedRoute? = null
    private var lastMatchedSegment: Int? = null

    private val permLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            hudEnabled = true
            startSensorsIfForeground()
            evalJs("window.NavHud && window.NavHud.onPermissionGranted()")
        } else {
            hudEnabled = false
            Toast.makeText(activity, R.string.nav_location_perm_required, Toast.LENGTH_LONG).show()
            evalJs("window.NavHud && window.NavHud.onPermissionDenied()")
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            lastLocation = loc
            pushUpdate(force = true)
        }
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            hudEnabled = false
            stopSensors()
            lastMatchedSegment = null
            return
        }
        if (!hasLocationPermission()) {
            permLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
            return
        }
        hudEnabled = true
        startSensorsIfForeground()
    }

    override fun onStart(owner: LifecycleOwner) {
        if (hudEnabled && hasLocationPermission()) startSensorsIfForeground()
    }

    override fun onStop(owner: LifecycleOwner) {
        stopSensors()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        stopSensors()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!sensorsActive || event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
        val (axisX, axisY) = when (currentDisplayRotation()) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(rotMatrix, axisX, axisY, remappedMatrix)
        SensorManager.getOrientation(remappedMatrix, orientation)

        val rawDeg = (Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0
        val prev = smoothedAzimuthDeg
        smoothedAzimuthDeg = if (prev == null) {
            rawDeg
        } else {
            val delta = ((rawDeg - prev + 540.0) % 360.0) - 180.0
            (prev + COMPASS_LOW_PASS_ALPHA * delta + 360.0) % 360.0
        }
        pushUpdate(force = false)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    @SuppressLint("MissingPermission")
    private fun startSensorsIfForeground() {
        if (sensorsActive || !hasLocationPermission()) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        sensorsActive = true

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, GPS_INTERVAL_MS)
            .setMinUpdateIntervalMillis(GPS_MIN_INTERVAL_MS)
            .build()
        runCatching {
            fusedClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
            fusedClient.lastLocation.addOnSuccessListener { loc ->
                if (sensorsActive && loc != null && lastLocation == null) {
                    lastLocation = loc
                    pushUpdate(force = true)
                }
            }
        }
        rotationSensor?.let { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    private fun stopSensors() {
        if (!sensorsActive) return
        sensorsActive = false
        runCatching { fusedClient.removeLocationUpdates(locationCallback) }
        runCatching { sensorManager.unregisterListener(this) }
    }

    private fun pushUpdate(force: Boolean) {
        if (!sensorsActive) return
        val now = SystemClock.elapsedRealtime()
        if (!force && (now - lastJsPushMs) < COMPASS_PUSH_INTERVAL_MS) return
        val loc = lastLocation ?: return
        lastJsPushMs = now

        val heading = smoothedAzimuthDeg ?: if (loc.hasBearing()) loc.bearing.toDouble() else Double.NaN
        val route = resolveActiveRoute()
        val progress = RouteProgressMath.compute(route, loc.latitude, loc.longitude, lastMatchedSegment)
        lastMatchedSegment = progress?.matchedSegmentIndex

        val payload = JSONObject().apply {
            put("lat", loc.latitude)
            put("lon", loc.longitude)
            put("acc", loc.accuracy.toDouble().roundToInt())
            if (heading.isFinite()) put("heading", (heading * 10.0).roundToInt() / 10.0)
            put("hasRoute", progress != null)
            if (progress != null) {
                put("remDist", progress.remainingDistanceMeters.roundToInt())
                put("remAsc", progress.remainingAscentMeters.roundToInt())
                put("distTrack", progress.distanceFromTrackMeters.roundToInt())
                put("offTrack", progress.offTrack)
            }
        }.toString()
        evalJs("window.NavHud && window.NavHud.update($payload)")
    }

    private fun resolveActiveRoute(): GeoJsonRouteParser.ParsedRoute? {
        val geo = bRouterEngine.lastGeoJsonRoute?.geoJson
        if (geo == null) {
            cachedGeoJson = null
            cachedParsedRoute = null
            lastMatchedSegment = null
            return null
        }
        if (geo !== cachedGeoJson) {
            cachedGeoJson = geo
            cachedParsedRoute = runCatching { GeoJsonRouteParser.parse(geo) }.getOrNull()
            lastMatchedSegment = null
        }
        return cachedParsedRoute
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun currentDisplayRotation(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        activity.display?.rotation ?: Surface.ROTATION_0
    } else {
        legacyDisplayRotation()
    }

    @Suppress("DEPRECATION")
    private fun legacyDisplayRotation(): Int = activity.windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0

    private fun evalJs(script: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        runCatching { webViewProvider().evaluateJavascript(script, null) }
    }

    companion object {
        private const val GPS_INTERVAL_MS = 1_000L
        private const val GPS_MIN_INTERVAL_MS = 700L
        private const val COMPASS_PUSH_INTERVAL_MS = 140L // ~7 Hz (within 5-8 Hz spec)
        private const val COMPASS_LOW_PASS_ALPHA = 0.25
    }
}
