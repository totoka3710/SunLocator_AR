package com.sunlocator.ar.data.sensor

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.astronomy.HeadingFusionFilter
import com.sunlocator.ar.domain.model.DeviceOrientation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * High-stability gyro-first 3D orientation tracker:
 * - Primary real-time attitude: TYPE_GAME_ROTATION_VECTOR (gyro + accelerometer, immune to magnetic spikes)
 * - True-North yaw reference: TYPE_ROTATION_VECTOR + Android [GeomagneticField] declination,
 *   slowly fused via [HeadingFusionFilter] (multi-second time constant) ONLY while magnetometer
 *   accuracy is HIGH or MEDIUM and field strength is plausible.
 * - Azimuth extraction uses pure 3D rotation-matrix forward-vector projection onto the horizontal XZ plane
 *   (atan2) — never SensorManager.getOrientation() Euler angles — ensuring zero jump between flat
 *   top-down 3D Compass posture and upright AR posture.
 */
class DeviceOrientationTracker(private val context: Context) : SensorEventListener {

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gameRotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val magneticSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val _orientation = MutableStateFlow(DeviceOrientation())
    val orientation: StateFlow<DeviceOrientation> = _orientation.asStateFlow()

    @Volatile
    private var magneticDeclinationDeg: Float = 0f

    @Volatile
    private var magFieldAccuracy: Int = SensorManager.SENSOR_STATUS_UNRELIABLE

    @Volatile
    private var rotVecAccuracy: Int = SensorManager.SENSOR_STATUS_UNRELIABLE

    @Volatile
    private var magneticFieldStrengthUt: Float = 45f

    private var isStarted = false
    private val headingFusion = HeadingFusionFilter()

    // Working buffers (sensor listener thread)
    private val rawRotMat = FloatArray(16)
    private val remappedRotMat = FloatArray(16)
    private var latestGameAzimuthDeg: Float? = null
    private var latestGameCamToEus: FloatArray? = null
    private var smoothedQuat: FloatArray? = null

    fun updateGeomagneticLocation(
        latitude: Double,
        longitude: Double,
        elevationMeters: Double,
        timeMillis: Long = System.currentTimeMillis()
    ) {
        val field = GeomagneticField(
            latitude.toFloat(),
            longitude.toFloat(),
            elevationMeters.toFloat(),
            timeMillis
        )
        magneticDeclinationDeg = field.declination
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        smoothedQuat = null
        latestGameAzimuthDeg = null
        latestGameCamToEus = null
        headingFusion.reset()

        gameRotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        rotationSensor?.let {
            // If TYPE_GAME_ROTATION_VECTOR is present, sample geomagnetic RV at UI rate for slow yaw sync;
            // otherwise fall back to GAME rate as primary sensor.
            val rate = if (gameRotationSensor != null) {
                SensorManager.SENSOR_DELAY_UI
            } else {
                SensorManager.SENSOR_DELAY_GAME
            }
            sensorManager.registerListener(this, it, rate)
        }
        magneticSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        sensorManager.unregisterListener(this)
    }

    /**
     * Resets sensor fusion offset and re-registers listeners (triggered by Header Refresh button).
     */
    fun reset() {
        val wasStarted = isStarted
        stop()
        smoothedQuat = null
        latestGameAzimuthDeg = null
        latestGameCamToEus = null
        headingFusion.reset()
        if (wasStarted) {
            start()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        when (sensor?.type) {
            Sensor.TYPE_MAGNETIC_FIELD -> {
                magFieldAccuracy = accuracy
                _orientation.value = _orientation.value.copy(compassAccuracy = effectiveCompassAccuracy())
            }
            Sensor.TYPE_ROTATION_VECTOR -> {
                rotVecAccuracy = accuracy
                _orientation.value = _orientation.value.copy(compassAccuracy = effectiveCompassAccuracy())
            }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_MAGNETIC_FIELD -> {
                val mx = event.values[0]
                val my = event.values[1]
                val mz = event.values[2]
                magneticFieldStrengthUt = sqrt(mx * mx + my * my + mz * mz)
                magFieldAccuracy = event.accuracy
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val gameCamToEus = rotationVectorToRemappedEus(event.values, declinationDeg = 0f)
                val (gameAz, _) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(gameCamToEus)
                latestGameAzimuthDeg = gameAz
                latestGameCamToEus = gameCamToEus

                // Align gyro-driven EUS matrix to True North using slowly fused magnetic yaw offset
                val alignedEus = CoordinateMath.rotateEusMatrixClockwiseYaw(
                    gameCamToEus,
                    headingFusion.yawOffsetDeg
                )
                publishSmoothedOrientation(alignedEus, slerpAlpha = 0.35f)
            }

            Sensor.TYPE_ROTATION_VECTOR -> {
                if (event.accuracy >= SensorManager.SENSOR_STATUS_UNRELIABLE) {
                    rotVecAccuracy = event.accuracy
                }
                val magTrueEus = rotationVectorToRemappedEus(
                    event.values,
                    declinationDeg = magneticDeclinationDeg
                )

                if (gameRotationSensor != null) {
                    // Extract True-North azimuth via identical XZ horizontal-plane vector projection
                    val (magTrueAz, _) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(magTrueEus)
                    val gameAz = latestGameAzimuthDeg
                    if (gameAz != null) {
                        val acc = effectiveCompassAccuracy()
                        val isAcceptable = acc >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
                        val tsSec = event.timestamp / 1_000_000_000.0
                        headingFusion.updateMagneticReference(
                            gameAzimuthDeg = gameAz,
                            magTrueAzimuthDeg = magTrueAz,
                            isMagAccuracyAcceptable = isAcceptable,
                            magneticFieldMicroTesla = magneticFieldStrengthUt,
                            timestampSec = tsSec
                        )
                    } else if (!headingFusion.isInitialized) {
                        // Before first GAME_ROTATION_VECTOR arrives, publish initial orientation immediately
                        publishSmoothedOrientation(magTrueEus, slerpAlpha = 0.25f)
                    }
                } else {
                    // Fallback on rare devices lacking TYPE_GAME_ROTATION_VECTOR
                    publishSmoothedOrientation(magTrueEus, slerpAlpha = 0.22f)
                }
            }
        }
    }

    private fun effectiveCompassAccuracy(): Int {
        return when {
            magFieldAccuracy > SensorManager.SENSOR_STATUS_UNRELIABLE -> magFieldAccuracy
            else -> rotVecAccuracy
        }
    }

    /**
     * Converts Android rotation vector values into a display-remapped 4x4 column-major
     * camera-to-EUS matrix (+X East, +Y Up, +Z South) with optional magnetic declination rotation.
     */
    private fun rotationVectorToRemappedEus(values: FloatArray, declinationDeg: Float): FloatArray {
        SensorManager.getRotationMatrixFromVector(rawRotMat, values)

        when (getDisplayRotation()) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                rawRotMat,
                SensorManager.AXIS_Y,
                SensorManager.AXIS_MINUS_X,
                remappedRotMat
            )
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                rawRotMat,
                SensorManager.AXIS_MINUS_X,
                SensorManager.AXIS_MINUS_Y,
                remappedRotMat
            )
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                rawRotMat,
                SensorManager.AXIS_MINUS_Y,
                SensorManager.AXIS_X,
                remappedRotMat
            )
            else -> System.arraycopy(rawRotMat, 0, remappedRotMat, 0, 16)
        }

        val decRad = Math.toRadians(declinationDeg.toDouble())
        val cosD = cos(decRad).toFloat()
        val sinD = sin(decRad).toFloat()

        // Column-major 4x4 camToEus (col c maps device axis c to True EUS)
        val camToEus = FloatArray(16)
        for (col in 0..2) {
            val magE = remappedRotMat[0 * 4 + col]
            val magN = remappedRotMat[1 * 4 + col]
            val up = remappedRotMat[2 * 4 + col]

            val trueE = magE * cosD + magN * sinD
            val trueN = -magE * sinD + magN * cosD

            camToEus[col * 4 + 0] = trueE
            camToEus[col * 4 + 1] = up
            camToEus[col * 4 + 2] = -trueN
            camToEus[col * 4 + 3] = 0f
        }
        camToEus[15] = 1f
        return camToEus
    }

    private fun publishSmoothedOrientation(camToEus: FloatArray, slerpAlpha: Float) {
        val targetQ = matrixToQuaternion(camToEus)
        val prevQ = smoothedQuat
        val finalQ = if (prevQ == null) targetQ else slerp(prevQ, targetQ, slerpAlpha)
        smoothedQuat = finalQ

        val smoothMat = CoordinateMath.quaternionToMatrix4x4(
            finalQ[0], finalQ[1], finalQ[2], finalQ[3]
        )
        // Unified XZ horizontal-plane vector projection (no Euler getOrientation())
        val (trueAz, pitch) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(smoothMat)
        val roll = Math.toDegrees(
            asin(smoothMat[1].toDouble().coerceIn(-1.0, 1.0))
        ).toFloat()

        _orientation.value = DeviceOrientation(
            trueAzimuthDeg = trueAz,
            pitchDeg = pitch,
            rollDeg = roll,
            magneticDeclinationDeg = magneticDeclinationDeg,
            compassAccuracy = effectiveCompassAccuracy(),
            magneticFieldMicroTesla = magneticFieldStrengthUt,
            cameraToWorldEusMatrix = smoothMat
        )
    }

    @Suppress("DEPRECATION")
    private fun getDisplayRotation(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.rotation ?: Surface.ROTATION_0
            } else {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                wm.defaultDisplay.rotation
            }
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
    }

    private fun matrixToQuaternion(m: FloatArray): FloatArray {
        val m00 = m[0]; val m01 = m[4]; val m02 = m[8]
        val m10 = m[1]; val m11 = m[5]; val m12 = m[9]
        val m20 = m[2]; val m21 = m[6]; val m22 = m[10]

        val trace = m00 + m11 + m22
        val qx: Float
        val qy: Float
        val qz: Float
        val qw: Float

        if (trace > 0f) {
            val s = 0.5f / sqrt(trace + 1f)
            qw = 0.25f / s
            qx = (m21 - m12) * s
            qy = (m02 - m20) * s
            qz = (m10 - m01) * s
        } else if (m00 > m11 && m00 > m22) {
            val s = 2f * sqrt(1f + m00 - m11 - m22)
            qw = (m21 - m12) / s
            qx = 0.25f * s
            qy = (m01 + m10) / s
            qz = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = 2f * sqrt(1f + m11 - m00 - m22)
            qw = (m02 - m20) / s
            qx = (m01 + m10) / s
            qy = 0.25f * s
            qz = (m12 + m21) / s
        } else {
            val s = 2f * sqrt(1f + m22 - m00 - m11)
            qw = (m10 - m01) / s
            qx = (m02 + m20) / s
            qy = (m12 + m21) / s
            qz = 0.25f * s
        }
        val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw).coerceAtLeast(1e-6f)
        return floatArrayOf(qx / len, qy / len, qz / len, qw / len)
    }

    private fun slerp(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        var dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
        var bx = b[0]; var by = b[1]; var bz = b[2]; var bw = b[3]
        if (dot < 0f) {
            dot = -dot
            bx = -bx; by = -by; bz = -bz; bw = -bw
        }
        if (dot > 0.9995f) {
            val rx = a[0] + t * (bx - a[0])
            val ry = a[1] + t * (by - a[1])
            val rz = a[2] + t * (bz - a[2])
            val rw = a[3] + t * (bw - a[3])
            val len = sqrt(rx * rx + ry * ry + rz * rz + rw * rw).coerceAtLeast(1e-6f)
            return floatArrayOf(rx / len, ry / len, rz / len, rw / len)
        }
        val theta0 = kotlin.math.acos(dot.coerceIn(-1f, 1f))
        val sinTheta0 = sin(theta0)
        val theta = theta0 * t
        val s0 = cos(theta) - dot * sin(theta) / sinTheta0
        val s1 = sin(theta) / sinTheta0
        return floatArrayOf(
            s0 * a[0] + s1 * bx,
            s0 * a[1] + s1 * by,
            s0 * a[2] + s1 * bz,
            s0 * a[3] + s1 * bw
        )
    }
}
