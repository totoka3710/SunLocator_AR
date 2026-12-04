package com.sunlocator.ar.domain.astronomy

import com.sunlocator.ar.domain.model.DayCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * Authoritative verification tests against NAOJ (National Astronomical Observatory of Japan)
 * and NOAA Solar Calculator reference data.
 */
class SolarCalculatorTest {

    @Test
    fun tokyoNewYearsDaySunriseAndSunsetMatchNAOJ() {
        // Tokyo (35.6762 N, 139.6503 E), 2026-01-01 JST (UTC+9), sea level (0m)
        // Reference NAOJ Tokyo 2026-01-01:
        // Sunrise ~ 06:51 JST (Azimuth ~ 117.8 deg)
        // Solar Noon ~ 11:45 JST (Max Alt ~ 31.3 deg, Azimuth ~ 180.0 deg)
        // Sunset ~ 16:38 JST (Azimuth ~ 242.2 deg)
        val zone = ZoneId.of("Asia/Tokyo")
        val daily = SolarCalculator.calculateDailySunData(
            date = LocalDate.of(2026, 1, 1),
            selectedTime = LocalTime.of(12, 0),
            zoneId = zone,
            latitudeDeg = 35.6762,
            longitudeDeg = 139.6503,
            elevationMeters = 0.0,
            enableElevationDipCorrection = true
        )

        assertEquals(DayCondition.NORMAL, daily.dayCondition)
        assertNotNull(daily.sunrise)
        assertNotNull(daily.sunset)

        val sunriseZdt = daily.sunrise!!.instant.atZone(zone)
        val sunriseMinutes = sunriseZdt.hour * 60 + sunriseZdt.minute + sunriseZdt.second / 60.0
        // Expected 06:51 (±1.5 min)
        assertTrue(
            "Tokyo Jan 1 sunrise should be ~06:51, got $sunriseZdt",
            abs(sunriseMinutes - (6 * 60 + 51.0)) < 1.5
        )
        assertEquals(117.8, daily.sunrise!!.azimuthDeg, 1.0)

        val noonZdt = daily.solarNoon.instant.atZone(zone)
        val noonMinutes = noonZdt.hour * 60 + noonZdt.minute + noonZdt.second / 60.0
        assertTrue(
            "Tokyo Jan 1 solar noon should be ~11:45, got $noonZdt",
            abs(noonMinutes - (11 * 60 + 45.0)) < 1.5
        )
        assertEquals(180.0, daily.solarNoon.azimuthDeg, 0.5)
        assertEquals(31.3, daily.solarNoon.altitudeDeg, 0.5)

        val sunsetZdt = daily.sunset!!.instant.atZone(zone)
        val sunsetMinutes = sunsetZdt.hour * 60 + sunsetZdt.minute + sunsetZdt.second / 60.0
        assertTrue(
            "Tokyo Jan 1 sunset should be ~16:38, got $sunsetZdt",
            abs(sunsetMinutes - (16 * 60 + 38.5)) < 1.5
        )
        assertEquals(242.2, daily.sunset!!.azimuthDeg, 1.0)
    }

    @Test
    fun mtFujiSummitElevationDipMakesSunriseSignificantlyEarlier() {
        // Mt. Fuji Summit: 35.3606 N, 138.7274 E, elevation = 3776 m
        // theta_dip = 0.0347 * sqrt(3776) ≈ 2.132 deg -> Sunrise ~10-12 minutes earlier than sea level!
        val zone = ZoneId.of("Asia/Tokyo")
        val date = LocalDate.of(2026, 1, 1)

        val seaLevel = SolarCalculator.calculateDailySunData(
            date = date,
            selectedTime = LocalTime.of(6, 40),
            zoneId = zone,
            latitudeDeg = 35.3606,
            longitudeDeg = 138.7274,
            elevationMeters = 3776.0,
            enableElevationDipCorrection = false
        )
        val summitWithDip = SolarCalculator.calculateDailySunData(
            date = date,
            selectedTime = LocalTime.of(6, 40),
            zoneId = zone,
            latitudeDeg = 35.3606,
            longitudeDeg = 138.7274,
            elevationMeters = 3776.0,
            enableElevationDipCorrection = true
        )

        assertEquals(2.132, summitWithDip.horizonDipDeg, 0.02)
        val diffSeconds = seaLevel.sunrise!!.instant.epochSecond - summitWithDip.sunrise!!.instant.epochSecond
        // At 35°N on Jan 1, 2.13° dip corresponds to roughly 10-13 minutes earlier sunrise (600..820 s)
        assertTrue(
            "Mt Fuji summit sunrise should be 600-820s earlier than sea level, got ${diffSeconds}s",
            diffSeconds in 600..820
        )
    }

    @Test
    fun arcticMidnightSunAndPolarNightHandledGracefully() {
        // Tromso, Norway (69.6492 N, 18.9553 E)
        val zone = ZoneId.of("Europe/Oslo")

        val summer = SolarCalculator.calculateDailySunData(
            date = LocalDate.of(2026, 6, 21),
            selectedTime = LocalTime.of(12, 0),
            zoneId = zone,
            latitudeDeg = 69.6492,
            longitudeDeg = 18.9553,
            elevationMeters = 0.0,
            enableElevationDipCorrection = false
        )
        assertEquals(DayCondition.MIDNIGHT_SUN, summer.dayCondition)
        assertNull(summer.sunrise)
        assertNull(summer.sunset)

        val winter = SolarCalculator.calculateDailySunData(
            date = LocalDate.of(2026, 12, 21),
            selectedTime = LocalTime.of(12, 0),
            zoneId = zone,
            latitudeDeg = 69.6492,
            longitudeDeg = 18.9553,
            elevationMeters = 0.0,
            enableElevationDipCorrection = false
        )
        assertEquals(DayCondition.POLAR_NIGHT, winter.dayCondition)
        assertNull(winter.sunrise)
        assertNull(winter.sunset)
    }

    @Test
    fun celestialToEusCoordinateMappingMatchesCardinals() {
        // North (Az=0, Alt=0) -> (0, 0, -1)
        val north = CoordinateMath.celestialToEus(0.0, 0.0, 1.0f)
        assertEquals(0f, north[0], 1e-5f)
        assertEquals(0f, north[1], 1e-5f)
        assertEquals(-1f, north[2], 1e-5f)

        // East (Az=90, Alt=0) -> (+1, 0, 0)
        val east = CoordinateMath.celestialToEus(90.0, 0.0, 1.0f)
        assertEquals(1f, east[0], 1e-5f)
        assertEquals(0f, east[1], 1e-5f)
        assertEquals(0f, east[2], 1e-5f)

        // South (Az=180, Alt=0) -> (0, 0, +1)
        val south = CoordinateMath.celestialToEus(180.0, 0.0, 1.0f)
        assertEquals(0f, south[0], 1e-5f)
        assertEquals(0f, south[1], 1e-5f)
        assertEquals(1f, south[2], 1e-5f)

        // Zenith (Alt=90) -> (0, +1, 0)
        val zenith = CoordinateMath.celestialToEus(45.0, 90.0, 1.0f)
        assertEquals(0f, zenith[0], 1e-5f)
        assertEquals(1f, zenith[1], 1e-5f)
        assertEquals(0f, zenith[2], 1e-5f)
    }

    @Test
    fun atmosphericRefractionAtHorizonIsNear34Arcmin() {
        val refrAtMinus0567 = SolarCalculator.calculateAtmosphericRefractionDeg(-0.567)
        // ~34.4 arcmin = ~0.573 deg
        assertEquals(0.573, refrAtMinus0567, 0.03)
    }

    @Test
    fun arSphereAngularSizeScalingIsInvariantAcross10mTo50km() {
        val sunAngularDiameter = 0.533 // ~32 arcmin
        val r10m = CoordinateMath.physicalRadiusForAngularDiameter(10f, sunAngularDiameter)
        val r10km = CoordinateMath.physicalRadiusForAngularDiameter(10_000f, sunAngularDiameter)
        val r50km = CoordinateMath.physicalRadiusForAngularDiameter(50_000f, sunAngularDiameter)

        // Ratio radius / distance must remain strictly constant (tan(theta/2))
        assertEquals(r10m / 10f, r10km / 10_000f, 1e-6f)
        assertEquals(r10km / 10_000f, r50km / 50_000f, 1e-6f)
    }

    @Test
    fun bearingTiltMatrixRoundTripsAzimuthAndPitch() {
        val mat = CoordinateMath.bearingTiltToCameraEusMatrix(bearingDeg = 127.5f, tiltDeg = 22.3f)
        val (az, pitch) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(mat)
        assertEquals(127.5f, az, 0.05f)
        assertEquals(22.3f, pitch, 0.05f)
    }
}
