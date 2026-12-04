package com.sunlocator.ar.domain.astronomy

import kotlin.math.exp

/**
 * Gyro-first sensor fusion filter combining:
 * - High-rate, magnetically-immune attitude from TYPE_GAME_ROTATION_VECTOR
 * - True-North reference heading from TYPE_ROTATION_VECTOR + GeomagneticField
 *
 * Maintains a slowly drifting yaw offset (gameAzimuth + yawOffsetDeg ≈ trueNorthAzimuth).
 * Only updates the offset when magnetometer accuracy is MEDIUM or HIGH and magnetic field
 * intensity is within plausible geomagnetic bounds, rejecting metallic interference spikes.
 */
class HeadingFusionFilter(
    private val steadyTimeConstantSec: Float = 6.0f,
    private val initialLockTimeConstantSec: Float = 0.8f,
    private val initialLockDurationSec: Float = 1.5f
) {
    var yawOffsetDeg: Float = 0f
        private set

    var isInitialized: Boolean = false
        private set

    private var firstUpdateTimeSec: Double = 0.0
    private var lastUpdateTimeSec: Double = 0.0

    /**
     * Updates the True-North yaw offset using a new geomagnetic True-North reference reading.
     *
     * @param gameAzimuthDeg Current horizontal azimuth extracted from TYPE_GAME_ROTATION_VECTOR (0..360)
     * @param magTrueAzimuthDeg Current True-North horizontal azimuth from TYPE_ROTATION_VECTOR + declination (0..360)
     * @param isMagAccuracyAcceptable True when accuracy is SENSOR_STATUS_ACCURACY_HIGH or MEDIUM
     * @param magneticFieldMicroTesla Measured magnetic field magnitude in uT (normal Earth field ~25..65 uT)
     * @param timestampSec Monotonic timestamp in seconds
     */
    fun updateMagneticReference(
        gameAzimuthDeg: Float,
        magTrueAzimuthDeg: Float,
        isMagAccuracyAcceptable: Boolean,
        magneticFieldMicroTesla: Float,
        timestampSec: Double
    ) {
        val measuredOffset = CoordinateMath.shortestAngleDeltaDeg(gameAzimuthDeg, magTrueAzimuthDeg)

        // Allow immediate initial bootstrap even if first frame accuracy hasn't reported HIGH yet,
        // so the compass starts roughly aligned instead of arbitrary 0 deg.
        if (!isInitialized) {
            yawOffsetDeg = measuredOffset
            isInitialized = true
            firstUpdateTimeSec = timestampSec
            lastUpdateTimeSec = timestampSec
            return
        }

        // Reject updates during low accuracy or strong local magnetic distortion (steel/magnets)
        val isFieldPlausible = magneticFieldMicroTesla in MIN_PLAUSIBLE_FIELD_UT..MAX_PLAUSIBLE_FIELD_UT
        if (!isMagAccuracyAcceptable || !isFieldPlausible) {
            lastUpdateTimeSec = timestampSec
            return
        }

        val dt = (timestampSec - lastUpdateTimeSec).toFloat().coerceIn(0.005f, 1.0f)
        lastUpdateTimeSec = timestampSec

        val elapsedSinceStart = (timestampSec - firstUpdateTimeSec).toFloat()
        val tau = if (elapsedSinceStart < initialLockDurationSec) {
            initialLockTimeConstantSec
        } else {
            steadyTimeConstantSec
        }

        val alpha = 1f - exp(-dt / tau)
        val errorDeg = CoordinateMath.shortestAngleDeltaDeg(yawOffsetDeg, measuredOffset)
        yawOffsetDeg = CoordinateMath.normalizeSigned180((yawOffsetDeg + errorDeg * alpha).toDouble()).toFloat()
    }

    fun reset() {
        yawOffsetDeg = 0f
        isInitialized = false
        firstUpdateTimeSec = 0.0
        lastUpdateTimeSec = 0.0
    }

    companion object {
        const val MIN_PLAUSIBLE_FIELD_UT = 18f
        const val MAX_PLAUSIBLE_FIELD_UT = 85f
    }
}
