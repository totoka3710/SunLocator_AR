package com.sunlocator.ar.domain.astronomy

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/**
 * Coordinate system math utilities for True-North East-Up-South (EUS) right-handed 3D space:
 *   +X = True East
 *   +Y = Zenith (Up)
 *   +Z = True South (-Z = True North)
 *
 * This matches ARCore GeospatialPose.getEastUpSouthQuaternion() and OpenGL ES right-handed conventions.
 */
object CoordinateMath {

    const val COMPASS_MIN_ELEVATION_DEG = 8f
    const val COMPASS_MAX_ELEVATION_DEG = 88f
    const val MIN_CAMERA_HEIGHT_METERS = 0.50f
    const val MAX_CAMERA_HEIGHT_METERS = 2.50f
    const val DEFAULT_CAMERA_HEIGHT_METERS = 1.40f
    const val CAMERA_HEIGHT_STEP_METERS = 0.05f
    const val MIN_AR_SPHERE_RADIUS_METERS = 0.5f
    const val MAX_AR_SPHERE_RADIUS_METERS = 50_000f

    /**
     * Quantizes AR celestial sphere radius R within [0.5m, 50,000m] with fine 0.5m increments
     * for narrow indoor rooms (0.5m..10m) and clean logarithmic steps for outdoor vistas.
     */
    fun quantizeArSphereRadiusMeters(meters: Float): Float {
        val c = meters.coerceIn(MIN_AR_SPHERE_RADIUS_METERS, MAX_AR_SPHERE_RADIUS_METERS)
        return when {
            c <= 10f -> (kotlin.math.round(c * 2f) / 2f).coerceIn(0.5f, 10f)
            c <= 100f -> (kotlin.math.round(c / 5f) * 5f).coerceIn(10f, 100f)
            c <= 1_000f -> (kotlin.math.round(c / 50f) * 50f).coerceIn(100f, 1_000f)
            c <= 10_000f -> (kotlin.math.round(c / 500f) * 500f).coerceIn(1_000f, 10_000f)
            else -> (kotlin.math.round(c / 1_000f) * 1_000f).coerceIn(10_000f, 50_000f)
        }
    }

    /**
     * Maps device pitch angle (back-camera elevation in [-90, +90] deg) to 3D Compass
     * orbital camera elevation angle in [COMPASS_MIN_ELEVATION_DEG, COMPASS_MAX_ELEVATION_DEG]:
     * - Phone flat facing sky (camera points straight down, pitch = -90 deg) -> 88 deg (top-down view)
     * - Phone upright horizontal (camera points horizontally, pitch = 0 deg) -> 8 deg (ground-skimming view)
     * - Phone tilted upward (pitch > 0 deg) -> clamped at 8 deg (never dives below ground plane)
     */
    fun devicePitchToCompassElevationDeg(devicePitchDeg: Float): Float {
        val t = (-devicePitchDeg / 90f).coerceIn(0f, 1f)
        return COMPASS_MIN_ELEVATION_DEG + t * (COMPASS_MAX_ELEVATION_DEG - COMPASS_MIN_ELEVATION_DEG)
    }

    /**
     * Quantizes manual camera eye-height to 0.05m (5cm) increments within [0.50m, 2.50m].
     */
    fun quantizeCameraHeightMeters(meters: Float): Float {
        val clamped = meters.coerceIn(MIN_CAMERA_HEIGHT_METERS, MAX_CAMERA_HEIGHT_METERS)
        val steps = kotlin.math.round((clamped - MIN_CAMERA_HEIGHT_METERS) / CAMERA_HEIGHT_STEP_METERS)
        return (MIN_CAMERA_HEIGHT_METERS + steps * CAMERA_HEIGHT_STEP_METERS)
            .coerceIn(MIN_CAMERA_HEIGHT_METERS, MAX_CAMERA_HEIGHT_METERS)
    }

    /**
     * Shortest signed angular difference (target - current) in [-180, +180) degrees.
     */
    fun shortestAngleDeltaDeg(currentDeg: Float, targetDeg: Float): Float {
        return normalizeSigned180((targetDeg - currentDeg).toDouble()).toFloat()
    }

    /**
     * Computes singularity-free camera eye & up vectors for an orbital 3D compass camera
     * at [viewAzimuthDeg] and [elevationDeg] (safe up to 90 deg zenith without gimbal lock).
     * Returns floatArrayOf(eyeX, eyeY, eyeZ, upX, upY, upZ).
     */
    fun computeOrbitCameraEyeAndUp(
        viewAzimuthDeg: Float,
        elevationDeg: Float,
        distance: Float
    ): FloatArray {
        val azRad = Math.toRadians(viewAzimuthDeg.toDouble())
        val elevRad = Math.toRadians(elevationDeg.coerceIn(2f, 89.9f).toDouble())
        val cosE = cos(elevRad)
        val sinE = sin(elevRad)
        val sinA = sin(azRad)
        val cosA = cos(azRad)

        val eyeX = (-distance * cosE * sinA).toFloat()
        val eyeY = (distance * sinE).toFloat()
        val eyeZ = (distance * cosE * cosA).toFloat()

        // Analytical orthogonal camera-up vector:
        // At elev=0 deg -> (0, 1, 0); at elev=90 deg -> (sinA, 0, -cosA) (top of screen = heading).
        val upX = (sinE * sinA).toFloat()
        val upY = cosE.toFloat()
        val upZ = (-sinE * cosA).toFloat()

        return floatArrayOf(eyeX, eyeY, eyeZ, upX, upY, upZ)
    }

    /**
     * Converts a ground-plane polar point (azimuthDeg, horizontalRadiusMeters) on the real
     * physical ground plane located [groundHeightOffsetMeters] below the camera (Y = -deltaH).
     */
    fun groundPlaneToEus(
        azimuthDeg: Double,
        horizontalRadiusMeters: Float,
        groundHeightOffsetMeters: Float
    ): FloatArray {
        val azRad = Math.toRadians(azimuthDeg)
        val x = (horizontalRadiusMeters * sin(azRad)).toFloat()
        val y = -groundHeightOffsetMeters
        val z = (-horizontalRadiusMeters * cos(azRad)).toFloat()
        return floatArrayOf(x, y, z)
    }

    /**
     * Converts celestial (azimuthDeg clockwise from True North, altitudeDeg above horizon)
     * into a 3D point on a celestial sphere of given [radius] in EUS coordinates.
     */
    fun celestialToEus(
        azimuthDeg: Double,
        altitudeDeg: Double,
        radius: Float = 1.0f
    ): FloatArray {
        val azRad = Math.toRadians(azimuthDeg)
        val altRad = Math.toRadians(altitudeDeg)
        val cosAlt = cos(altRad)
        val x = (radius * cosAlt * sin(azRad)).toFloat()   // +X = East
        val y = (radius * sin(altRad)).toFloat()           // +Y = Up
        val z = (-radius * cosAlt * cos(azRad)).toFloat()  // -Z = North, +Z = South
        return floatArrayOf(x, y, z)
    }

    /**
     * Computes physical linear size for an object at distance [sphereRadiusMeters]
     * that subtends [angularDiameterDeg] degrees, guaranteeing identical visual size
     * across any AR celestial sphere radius R (10m .. 50km).
     */
    fun physicalRadiusForAngularDiameter(
        sphereRadiusMeters: Float,
        angularDiameterDeg: Double
    ): Float {
        return (sphereRadiusMeters * tan(Math.toRadians(angularDiameterDeg * 0.5))).toFloat()
    }

    /**
     * Normalizes an angle in degrees to [0, 360).
     */
    fun normalizeAzimuth(deg: Double): Double {
        var r = deg % 360.0
        if (r < 0.0) r += 360.0
        return r
    }

    fun normalizeAzimuth(deg: Float): Float {
        var r = deg % 360f
        if (r < 0f) r += 360f
        return r
    }

    /**
     * Normalizes an angle in degrees to [-180, +180).
     */
    fun normalizeSigned180(deg: Double): Double {
        var r = (deg + 180.0) % 360.0
        if (r < 0.0) r += 360.0
        return r - 180.0
    }

    /**
     * Converts an East-Up-South quaternion (x, y, z, w) representing camera-to-EUS rotation
     * into a 4x4 column-major rotation matrix.
     */
    fun quaternionToMatrix4x4(qx: Float, qy: Float, qz: Float, qw: Float): FloatArray {
        val norm = kotlin.math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        val x = if (norm > 1e-6f) qx / norm else 0f
        val y = if (norm > 1e-6f) qy / norm else 0f
        val z = if (norm > 1e-6f) qz / norm else 0f
        val w = if (norm > 1e-6f) qw / norm else 1f

        val xx = x * x
        val yy = y * y
        val zz = z * z
        val xy = x * y
        val xz = x * z
        val yz = y * z
        val wx = w * x
        val wy = w * y
        val wz = w * z

        // OpenGL column-major 4x4
        return floatArrayOf(
            1f - 2f * (yy + zz), 2f * (xy + wz),      2f * (xz - wy),      0f,
            2f * (xy - wz),      1f - 2f * (xx + zz), 2f * (yz + wx),      0f,
            2f * (xz + wy),      2f * (yz - wx),      1f - 2f * (xx + yy), 0f,
            0f,                  0f,                  0f,                  1f
        )
    }

    /**
     * Builds a 4x4 column-major camera-to-EUS rotation matrix from bearing (azimuth clockwise
     * from True North in degrees) and tilt (pitch/elevation above horizon in degrees).
     * Used for Street View AR synchronization and manual drag fallback mode.
     */
    fun bearingTiltToCameraEusMatrix(bearingDeg: Float, tiltDeg: Float): FloatArray {
        // Looking along forward = (cos(tilt)*sin(bearing), sin(tilt), -cos(tilt)*cos(bearing))
        val az = Math.toRadians(bearingDeg.toDouble())
        val alt = Math.toRadians(tiltDeg.coerceIn(-89.5f, 89.5f).toDouble())

        val fx = (cos(alt) * sin(az)).toFloat()
        val fy = sin(alt).toFloat()
        val fz = (-cos(alt) * cos(az)).toFloat()

        // Right = normalize(forward x worldUp(0,1,0)) = (-fz, 0, fx) / hypot
        val rLen = hypot(fx.toDouble(), fz.toDouble()).toFloat().coerceAtLeast(1e-6f)
        val rx = -fz / rLen
        val ry = 0f
        val rz = fx / rLen

        // Camera Up = right x forward
        val ux = ry * fz - rz * fy
        val uy = rz * fx - rx * fz
        val uz = rx * fy - ry * fx

        // Camera -Z is forward => column 2 (+Z) is -forward
        return floatArrayOf(
            rx, ry, rz, 0f,
            ux, uy, uz, 0f,
            -fx, -fy, -fz, 0f,
            0f, 0f, 0f, 1f
        )
    }

    /**
     * Extracts True-North azimuth (0..360) and pitch (-90..+90) from a 4x4 column-major
     * camera-to-EUS rotation matrix.
     */
    fun extractAzimuthAndPitchFromCameraEus(camToEus: FloatArray): Pair<Float, Float> {
        // Camera forward (-Z) in EUS = -column 2 = (-m[8], -m[9], -m[10])
        val fx = -camToEus[8]
        val fy = -camToEus[9]
        val fz = -camToEus[10]

        val pitch = Math.toDegrees(kotlin.math.asin(fy.toDouble().coerceIn(-1.0, 1.0))).toFloat()

        // Smoothly blend between back-camera forward (-Z) when upright and top-of-screen (+Y)
        // when phone is held flat horizontally, eliminating any heading snap near -70..-90 deg pitch.
        val horizCamLen = hypot(fx.toDouble(), fz.toDouble())
        val topXRaw = camToEus[4].toDouble()
        val topZRaw = camToEus[6].toDouble()
        val topSign = if (fy > 0f) -1.0 else 1.0
        val topX = topXRaw * topSign
        val topZ = topZRaw * topSign
        val horizTopLen = hypot(topX, topZ)

        val camWeight = ((horizCamLen - 0.15) / 0.30).coerceIn(0.0, 1.0)
        val cNormX = if (horizCamLen > 1e-4) fx / horizCamLen else 0.0
        val cNormZ = if (horizCamLen > 1e-4) fz / horizCamLen else 0.0
        val tNormX = if (horizTopLen > 1e-4) topX / horizTopLen else cNormX
        val tNormZ = if (horizTopLen > 1e-4) topZ / horizTopLen else cNormZ

        val headingX = camWeight * cNormX + (1.0 - camWeight) * tNormX
        val headingZ = camWeight * cNormZ + (1.0 - camWeight) * tNormZ

        val azDeg = normalizeAzimuth(Math.toDegrees(atan2(headingX, -headingZ))).toFloat()
        return azDeg to pitch
    }

    /**
     * Rotates a 4x4 column-major camera-to-EUS rotation matrix clockwise around True Up (+Y)
     * by [clockwiseYawDeg] degrees, shifting extracted azimuth from A to (A + clockwiseYawDeg).
     */
    fun rotateEusMatrixClockwiseYaw(camToEus: FloatArray, clockwiseYawDeg: Float): FloatArray {
        val rad = Math.toRadians(clockwiseYawDeg.toDouble())
        val cosY = cos(rad).toFloat()
        val sinY = sin(rad).toFloat()
        val out = FloatArray(16)
        // Rotating a vector (x, y, z) in EUS clockwise around +Y by angle delta:
        //   x' =  x * cos(delta) - z * sin(delta)
        //   y' =  y
        //   z' =  x * sin(delta) + z * cos(delta)
        // Verify: North (0, 0, -1) with delta=+90 deg -> (+1, 0, 0) = East (90 deg).
        for (col in 0..2) {
            val x = camToEus[col * 4 + 0]
            val y = camToEus[col * 4 + 1]
            val z = camToEus[col * 4 + 2]
            out[col * 4 + 0] = x * cosY - z * sinY
            out[col * 4 + 1] = y
            out[col * 4 + 2] = x * sinY + z * cosY
            out[col * 4 + 3] = 0f
        }
        out[15] = 1f
        return out
    }

    /**
     * Formats an azimuth degree into a 16-wind Japanese/English cardinal abbreviation.
     */
    fun azimuthToCardinalJp(azimuthDeg: Double): String {
        val dirs = arrayOf(
            "北", "北北東", "北東", "東北東",
            "東", "東南東", "南東", "南南東",
            "南", "南南西", "南西", "西南西",
            "西", "西北西", "北西", "北北西"
        )
        val idx = (((normalizeAzimuth(azimuthDeg) + 11.25) / 22.5).toInt()) % 16
        return dirs[idx]
    }
}
