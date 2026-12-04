package com.sunlocator.ar.domain.astronomy

import com.sunlocator.ar.domain.model.GroundHeightSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit tests verifying:
 * 1. 3D Compass device pitch -> orbital camera elevation mapping & singularity-free zenith basis
 * 2. Smooth heading extraction across upright-to-flat transitions
 * 3. AR ground height low-pass filter, plane-over-depth priority, and manual eye-height fallback
 * 4. Ground-plane grounding (Y = -deltaH) alongside zero-parallax infinite celestial directions
 */
class SpatialMathTest {

    @Test
    fun devicePitchMapsSmoothlyFromTopDownToHorizonAndClampsAboveHorizon() {
        // Phone flat, screen facing up (camera pointing straight down, pitch = -90 deg) -> top-down (85..90 deg)
        val topDown = CoordinateMath.devicePitchToCompassElevationDeg(-90f)
        assertTrue("Expected 85..90 deg for -90 pitch, got $topDown", topDown in 85f..90f)
        assertEquals(CoordinateMath.COMPASS_MAX_ELEVATION_DEG, topDown, 1e-4f)

        // Phone diagonal (-45 deg) -> exact midpoint (48 deg)
        val mid = CoordinateMath.devicePitchToCompassElevationDeg(-45f)
        assertEquals(48f, mid, 1e-4f)

        // Phone upright horizontal (0 deg) -> low horizon view (5..10 deg)
        val horizon = CoordinateMath.devicePitchToCompassElevationDeg(0f)
        assertTrue("Expected 5..10 deg for 0 pitch, got $horizon", horizon in 5f..10f)
        assertEquals(CoordinateMath.COMPASS_MIN_ELEVATION_DEG, horizon, 1e-4f)

        // Phone tilted upward toward sky (+20 deg, +75 deg) -> clamped at min elevation (never underground)
        assertEquals(horizon, CoordinateMath.devicePitchToCompassElevationDeg(20f), 1e-4f)
        assertEquals(horizon, CoordinateMath.devicePitchToCompassElevationDeg(75f), 1e-4f)
    }

    @Test
    fun orbitCameraEyeAndUpAreStrictlyOrthogonalEvenAtZenith() {
        for (elev in listOf(8f, 35f, 75f, 88f, 89.9f)) {
            for (az in listOf(0f, 90f, 180f, 270f, 137.5f)) {
                val res = CoordinateMath.computeOrbitCameraEyeAndUp(az, elev, 3.0f)
                val eyeX = res[0]; val eyeY = res[1]; val eyeZ = res[2]
                val upX = res[3]; val upY = res[4]; val upZ = res[5]

                // Forward vector from eye to origin = (-eyeX, -eyeY, -eyeZ) / dist
                val eyeLen = sqrt(eyeX * eyeX + eyeY * eyeY + eyeZ * eyeZ)
                assertEquals(3.0f, eyeLen, 1e-4f)
                val fx = -eyeX / eyeLen
                val fy = -eyeY / eyeLen
                val fz = -eyeZ / eyeLen

                // Up vector must be unit length and strictly perpendicular to forward (no gimbal lock!)
                val upLen = sqrt(upX * upX + upY * upY + upZ * upZ)
                assertEquals(1.0f, upLen, 1e-4f)
                val dot = fx * upX + fy * upY + fz * upZ
                assertEquals("Forward and Up must be orthogonal at elev=$elev az=$az", 0f, dot, 1e-4f)
            }
        }

        // At zenith facing North (az = 0), Up points along -Z (True North at top of screen)
        val zenithNorth = CoordinateMath.computeOrbitCameraEyeAndUp(0f, 89.9f, 3.0f)
        assertEquals(0f, zenithNorth[3], 1e-3f)
        assertTrue(zenithNorth[5] < -0.99f)
    }

    @Test
    fun azimuthExtractionRemainsContinuousFromUprightToFlat() {
        val targetAz = 62.5f
        for (tilt in listOf(0f, -30f, -65f, -75f, -82f, -88f, -89.5f)) {
            val mat = CoordinateMath.bearingTiltToCameraEusMatrix(targetAz, tilt)
            val (az, pitch) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(mat)
            val err = abs(CoordinateMath.shortestAngleDeltaDeg(targetAz, az))
            assertTrue("Azimuth discontinuity at tilt=$tilt: got $az (err=$err)", err < 0.2f)
            assertEquals(tilt, pitch, 0.2f)
        }
    }

    @Test
    fun manualCameraHeightQuantizesToFiveCentimeterStepsWithinBounds() {
        assertEquals(0.50f, CoordinateMath.quantizeCameraHeightMeters(0.10f), 1e-4f)
        assertEquals(2.50f, CoordinateMath.quantizeCameraHeightMeters(3.20f), 1e-4f)
        assertEquals(1.40f, CoordinateMath.quantizeCameraHeightMeters(1.42f), 1e-4f)
        assertEquals(1.45f, CoordinateMath.quantizeCameraHeightMeters(1.43f), 1e-4f)
        assertEquals(1.65f, CoordinateMath.quantizeCameraHeightMeters(1.66f), 1e-4f)
    }

    @Test
    fun groundHeightFilterAppliesLowPassPriorityAndFallbackCorrectly() {
        val filter = GroundHeightFilter(planeAlpha = 0.10f, depthAlpha = 0.05f)

        // Before any detection -> falls back to manual height (1.40m)
        val initial = filter.resolve(
            enableAutoGroundDetection = true,
            manualFallbackHeightMeters = 1.40f,
            isArCoreActive = true
        )
        assertEquals(1.40f, initial.heightMeters, 1e-4f)
        assertEquals(GroundHeightSource.MANUAL_FALLBACK, initial.source)

        // Depth sample accepted when no plane locked yet
        filter.updateFromDepth(1.50f)
        val fromDepth = filter.resolve(true, 1.40f, isArCoreActive = true)
        assertEquals(1.50f, fromDepth.heightMeters, 1e-4f)
        assertEquals(GroundHeightSource.ARCORE_DEPTH, fromDepth.source)

        // Horizontal plane overrides depth & applies low-pass filter smoothly
        filter.updateFromPlane(1.40f)
        val fromPlane1 = filter.resolve(true, 1.40f, isArCoreActive = true)
        assertEquals(GroundHeightSource.ARCORE_PLANE, fromPlane1.source)
        assertEquals(1.49f, fromPlane1.heightMeters, 1e-4f) // 1.50 + 0.10 * (1.40 - 1.50)

        // Subsequent depth samples do not disturb locked plane estimate
        filter.updateFromDepth(2.20f)
        assertEquals(1.49f, filter.resolve(true, 1.40f, isArCoreActive = true).heightMeters, 1e-4f)

        // Outliers (< 0.35m or > 3.0m) are rejected
        filter.updateFromPlane(0.15f)
        filter.updateFromPlane(4.50f)
        assertEquals(1.49f, filter.resolve(true, 1.40f, isArCoreActive = true).heightMeters, 1e-4f)

        // When ARCore is inactive (e.g. ultra-wide 0.5x / telephoto 3x) -> uses manual fallback height
        val multiLensFallback = filter.resolve(true, 1.65f, isArCoreActive = false)
        assertEquals(1.65f, multiLensFallback.heightMeters, 1e-4f)
        assertEquals(GroundHeightSource.MANUAL_FALLBACK, multiLensFallback.source)

        // When auto-detection is disabled in settings -> always uses manual height
        val manualForced = filter.resolve(false, 1.25f, isArCoreActive = true)
        assertEquals(1.25f, manualForced.heightMeters, 1e-4f)
        assertEquals(GroundHeightSource.MANUAL_FALLBACK, manualForced.source)
    }

    @Test
    fun groundedBaseLiesOnRealFloorWhileCelestialDirectionHasZeroParallaxError() {
        val groundOffset = 1.45f
        val sunAz = 117.8
        val sunAlt = 14.2

        for (radius in listOf(10f, 100f, 10_000f, 50_000f)) {
            // Grounded floor ring vertex sits strictly on Y = -groundOffset
            val groundPt = CoordinateMath.groundPlaneToEus(sunAz, radius, groundOffset)
            assertEquals(-groundOffset, groundPt[1], 1e-4f)
            assertEquals(radius, sqrt(groundPt[0] * groundPt[0] + groundPt[2] * groundPt[2]), radius * 1e-5f)

            // Celestial Sun position from camera origin has ZERO angular parallax regardless of radius R
            val sunPt = CoordinateMath.celestialToEus(sunAz, sunAlt, radius)
            val norm = sqrt(sunPt[0] * sunPt[0] + sunPt[1] * sunPt[1] + sunPt[2] * sunPt[2])
            val recoveredAlt = Math.toDegrees(kotlin.math.asin((sunPt[1] / norm).toDouble()))
            val recoveredAz = CoordinateMath.normalizeAzimuth(Math.toDegrees(atan2(sunPt[0].toDouble(), -sunPt[2].toDouble())))
            assertEquals(sunAlt, recoveredAlt, 1e-3)
            assertEquals(sunAz, recoveredAz, 1e-3)
        }
    }

    @Test
    fun headingFusionFilterTracksTrueNorthSlowlyAndRejectsMagneticInterference() {
        val fusion = HeadingFusionFilter(
            steadyTimeConstantSec = 6.0f,
            initialLockTimeConstantSec = 0.8f,
            initialLockDurationSec = 1.5f
        )

        // Initial bootstrap locks immediately to True-North offset (+120 deg)
        fusion.updateMagneticReference(
            gameAzimuthDeg = 10f,
            magTrueAzimuthDeg = 130f,
            isMagAccuracyAcceptable = true,
            magneticFieldMicroTesla = 46f,
            timestampSec = 100.0
        )
        assertTrue(fusion.isInitialized)
        assertEquals(120f, fusion.yawOffsetDeg, 0.1f)

        // Advance past initial lock window (steady state tau = 6.0s)
        fusion.updateMagneticReference(10f, 130f, true, 46f, 102.0)

        // Sudden steel/magnet interference spike (+40 deg jump, 120 uT, low accuracy) MUST be rejected!
        fusion.updateMagneticReference(10f, 170f, false, 120f, 102.5)
        assertEquals(120f, fusion.yawOffsetDeg, 0.1f)

        // Even if accuracy still reports HIGH, abnormal magnetic field (> 85 uT) MUST be rejected!
        fusion.updateMagneticReference(10f, 170f, true, 110f, 103.0)
        assertEquals(120f, fusion.yawOffsetDeg, 0.1f)

        // Legitimate slow drift (+10 deg with HIGH accuracy & normal 46 uT over 0.5s) pulls smoothly with small gain
        fusion.updateMagneticReference(10f, 140f, true, 46f, 103.5)
        assertTrue(
            "Expected gentle pull between 120.2 and 121.5 deg, got ${fusion.yawOffsetDeg}",
            fusion.yawOffsetDeg in 120.2f..121.5f
        )
    }

    @Test
    fun rotateEusMatrixClockwiseYawShiftsAzimuthAccurately() {
        val northMat = CoordinateMath.bearingTiltToCameraEusMatrix(bearingDeg = 15f, tiltDeg = -20f)
        val rotated = CoordinateMath.rotateEusMatrixClockwiseYaw(northMat, clockwiseYawDeg = 90f)
        val (az, pitch) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(rotated)
        assertEquals(105f, az, 0.1f)
        assertEquals(-20f, pitch, 0.1f)
    }

    @Test
    fun arSphereRadiusSupportsHalfMeterIndoorLowerBoundAndCleanSteps() {
        assertEquals(0.5f, CoordinateMath.quantizeArSphereRadiusMeters(0.1f), 1e-4f)
        assertEquals(0.5f, CoordinateMath.quantizeArSphereRadiusMeters(0.5f), 1e-4f)
        assertEquals(1.5f, CoordinateMath.quantizeArSphereRadiusMeters(1.42f), 1e-4f)
        assertEquals(2.0f, CoordinateMath.quantizeArSphereRadiusMeters(1.9f), 1e-4f)
        assertEquals(10f, CoordinateMath.quantizeArSphereRadiusMeters(10f), 1e-4f)
        assertEquals(20f, CoordinateMath.quantizeArSphereRadiusMeters(20f), 1e-4f)
        assertEquals(10_000f, CoordinateMath.quantizeArSphereRadiusMeters(10_000f), 1e-4f)
        assertEquals(50_000f, CoordinateMath.quantizeArSphereRadiusMeters(80_000f), 1e-4f)
    }
}
