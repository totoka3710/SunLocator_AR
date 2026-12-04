package com.sunlocator.ar.domain.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

enum class AppScreen {
    COMPASS_3D,
    AR_VIEW,
    MAP_PICKER,
    SETTINGS
}

enum class LocationSource {
    CURRENT_LOCATION,
    MAP_SELECTED
}

enum class TimezoneMode {
    DEVICE_SYSTEM,
    LOCATION_LOCAL
}

enum class ArTrackingSource {
    GEOSPATIAL_VPS,
    ARCORE_VIO,
    SENSOR_FUSION
}

enum class GroundHeightSource {
    ARCORE_PLANE,
    ARCORE_DEPTH,
    MANUAL_FALLBACK
}

data class GeoLocation(
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double = 0.0,
    val placeName: String = "位置取得中...",
    val localZoneId: ZoneId = ZoneId.systemDefault(),
    val source: LocationSource = LocationSource.CURRENT_LOCATION,
    val accuracyMeters: Float? = null
) {
    fun cacheKey(): String {
        // Rounded to 4 decimal places (~11m resolution) per spec section 3.3
        val latRounded = (latitude * 10000.0).roundToInt() / 10000.0
        val lonRounded = (longitude * 10000.0).roundToInt() / 10000.0
        return String.format(java.util.Locale.US, "%.4f_%.4f", latRounded, lonRounded)
    }
}

/**
 * Astronomical sun position at a specific instant and location.
 */
data class SunPosition(
    val instant: Instant,
    val azimuthDeg: Double,          // 0=N, 90=E, 180=S, 270=W (True North)
    val geometricAltitudeDeg: Double,// True geometric center altitude (without refraction)
    val apparentAltitudeDeg: Double, // Apparent center altitude (including atmospheric refraction)
    val declinationDeg: Double,
    val equationOfTimeMinutes: Double,
    val distanceAu: Double,
    val angularRadiusDeg: Double = 0.2666 // ~16 arcmin apparent semi-diameter
) {
    /**
     * Shadow length ratio (shadow length / object height) when sun is above horizon.
     */
    val shadowRatio: Double?
        get() = if (apparentAltitudeDeg > 0.1) {
            1.0 / kotlin.math.tan(Math.toRadians(apparentAltitudeDeg))
        } else {
            null
        }
}

data class SunEvent(
    val instant: Instant,
    val azimuthDeg: Double,
    val altitudeDeg: Double
)

enum class DayCondition {
    NORMAL,
    MIDNIGHT_SUN, // Sun never sets
    POLAR_NIGHT   // Sun never rises
}

data class DailySunData(
    val date: LocalDate,
    val zoneId: ZoneId,
    val currentSun: SunPosition,
    val sunrise: SunEvent?,
    val solarNoon: SunEvent,
    val sunset: SunEvent?,
    val dayCondition: DayCondition,
    val horizonDipDeg: Double,
    val pathPoints: List<SunPosition>,     // Dense curve across 00:00..24:00
    val hourlyMarkers: List<SunPosition>   // Exact integer hours 0..23
)

data class SolsticePaths(
    val year: Int,
    val summerSolsticePath: List<SunPosition>,
    val winterSolsticePath: List<SunPosition>
)

data class CardVisibility(
    val showSunrise: Boolean = true,
    val showCurrentSun: Boolean = true,
    val showSunset: Boolean = true
)

data class AppSettings(
    val timezoneMode: TimezoneMode = TimezoneMode.DEVICE_SYSTEM,
    val showBelowHorizonPath: Boolean = false,
    val showSolsticePaths: Boolean = false,
    val enableElevationDipCorrection: Boolean = true,
    val arSphereRadiusMeters: Float = 10_000f, // 10m .. 50,000m, default 10km
    val enableArOcclusion: Boolean = true,
    val enableAutoGroundDetection: Boolean = true,
    val manualCameraHeightMeters: Float = 1.40f // 0.50m .. 2.50m (0.05m steps), default 1.40m
)

/**
 * Device orientation in True North East-Up-South (EUS) frame.
 */
data class DeviceOrientation(
    val trueAzimuthDeg: Float = 0f,           // 0..360 True North
    val pitchDeg: Float = 0f,                 // -90..+90 elevation angle
    val rollDeg: Float = 0f,
    val magneticDeclinationDeg: Float = 0f,
    val compassAccuracy: Int = 0,             // SensorManager.SENSOR_STATUS_*
    val magneticFieldMicroTesla: Float = 45f,
    /**
     * 4x4 column-major rotation matrix mapping Camera-space (+X right, +Y up, -Z forward)
     * to True-North EUS World space (+X East, +Y Up, +Z South).
     */
    val cameraToWorldEusMatrix: FloatArray = FloatArray(16).apply {
        this[0] = 1f; this[5] = 1f; this[10] = 1f; this[15] = 1f
    }
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DeviceOrientation) return false
        return trueAzimuthDeg == other.trueAzimuthDeg &&
            pitchDeg == other.pitchDeg &&
            rollDeg == other.rollDeg &&
            magneticDeclinationDeg == other.magneticDeclinationDeg &&
            compassAccuracy == other.compassAccuracy &&
            magneticFieldMicroTesla == other.magneticFieldMicroTesla &&
            cameraToWorldEusMatrix.contentEquals(other.cameraToWorldEusMatrix)
    }

    override fun hashCode(): Int {
        var result = trueAzimuthDeg.hashCode()
        result = 31 * result + pitchDeg.hashCode()
        result = 31 * result + rollDeg.hashCode()
        result = 31 * result + magneticDeclinationDeg.hashCode()
        result = 31 * result + compassAccuracy
        result = 31 * result + magneticFieldMicroTesla.hashCode()
        result = 31 * result + cameraToWorldEusMatrix.contentHashCode()
        return result
    }
}

data class ArTelemetry(
    val trackingSource: ArTrackingSource = ArTrackingSource.SENSOR_FUSION,
    val yawAccuracyDeg: Double? = null,
    val horizontalAccuracyMeters: Double? = null,
    val isDepthActive: Boolean = false,
    val isStreetscapeActive: Boolean = false,
    val activeZoomRatio: Float = 1.0f,
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 5.0f,
    val fovHorizontalDeg: Float = 60f,
    val fovVerticalDeg: Float = 80f,
    val activeLensLabel: String = "1.0x 広角",
    val manualAzimuthOffsetDeg: Float = 0f,
    val groundHeightMeters: Float = 1.40f,
    val groundHeightSource: GroundHeightSource = GroundHeightSource.MANUAL_FALLBACK
)

enum class NetworkType {
    WIFI,
    CELLULAR,
    OTHER,
    NONE
}
