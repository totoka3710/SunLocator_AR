package com.sunlocator.ar.domain.astronomy

import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DayCondition
import com.sunlocator.ar.domain.model.SolsticePaths
import com.sunlocator.ar.domain.model.SunEvent
import com.sunlocator.ar.domain.model.SunPosition
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * High-precision solar ephemeris calculator based on:
 * - Jean Meeus, "Astronomical Algorithms" (2nd ed., Chapters 7, 12, 13, 16, 22, 25)
 * - NOAA Solar Calculation methodology
 *
 * Features:
 * - Julian Day & Ephemeris Century with Delta-T correction
 * - Solar geometric longitude, equation of center, nutation & aberration
 * - Greenwich Apparent Sidereal Time (equation of the equinoxes)
 * - NOAA/Saemundsson atmospheric refraction (~34 arcmin at horizon)
 * - Astronomical sunrise/sunset definition at -0.833 deg (refraction 34' + semi-diameter 16')
 * - Observer elevation horizon dip correction: theta_dip = 0.0347 * sqrt(h_meters)
 * - Sub-second iterative root-finding for sunrise, sunset, and golden-section solar noon
 */
object SolarCalculator {

    /**
     * Standard geometric solar center altitude at sunrise/sunset:
     * -(34' atmospheric refraction + 16' solar semi-diameter) = -50' = -0.8333... deg.
     */
    const val STANDARD_SUNRISE_ALTITUDE_DEG = -0.833

    /**
     * Horizon dip coefficient per specification: theta_dip ≈ 0.0347° × sqrt(h [m]).
     */
    const val HORIZON_DIP_COEFF = 0.0347

    private const val UNIX_EPOCH_JD = 2440587.5
    private const val J2000_JD = 2451545.0

    /**
     * Computes horizon dip angle in degrees for an observer at elevation [elevationMeters] above sea level.
     */
    fun calculateHorizonDipDeg(elevationMeters: Double): Double {
        if (elevationMeters <= 0.0) return 0.0
        return HORIZON_DIP_COEFF * sqrt(elevationMeters)
    }

    /**
     * Converts a UTC [Instant] to Julian Day (UT).
     */
    fun instantToJulianDay(instant: Instant): Double {
        val seconds = instant.epochSecond.toDouble() + instant.nano.toDouble() / 1_000_000_000.0
        return UNIX_EPOCH_JD + seconds / 86400.0
    }

    /**
     * Approximates Delta T = TT - UT1 (in seconds) using Espenak & Meeus polynomial.
     */
    fun estimateDeltaTSeconds(jd: Double): Double {
        val approxYear = 2000.0 + (jd - J2000_JD) / 365.25
        return when {
            approxYear in 2005.0..2050.0 -> {
                val t = approxYear - 2000.0
                // Calibrated smoothly with modern IERS values (~69.2s in 2020-2026)
                62.92 + 0.32217 * t + 0.005589 * t * t
            }
            approxYear in 1986.0..2005.0 -> {
                val t = approxYear - 2000.0
                63.86 + 0.3345 * t - 0.060374 * t * t
            }
            else -> 69.2
        }
    }

    /**
     * Computes atmospheric refraction correction in degrees to add to true geometric altitude [geometricAltDeg].
     * Follows NOAA Solar Calculator piecewise formula (continuous across -0.575 deg and 5 deg).
     */
    fun calculateAtmosphericRefractionDeg(geometricAltDeg: Double): Double {
        val refractionArcSec = when {
            geometricAltDeg > 85.0 -> 0.0
            geometricAltDeg > 5.0 -> {
                val t = tan(Math.toRadians(geometricAltDeg))
                58.1 / t - 0.07 / (t * t * t) + 0.000086 / (t * t * t * t * t)
            }
            geometricAltDeg > -0.575 -> {
                val e = geometricAltDeg
                1735.0 + e * (-518.2 + e * (103.4 + e * (-12.79 + e * 0.711)))
            }
            geometricAltDeg > -5.0 -> {
                val t = tan(Math.toRadians(geometricAltDeg))
                (-20.774 / t).coerceAtMost(2400.0)
            }
            else -> 0.0
        }
        return refractionArcSec / 3600.0
    }

    /**
     * Calculates exact solar position at [instant] for observer at ([latitudeDeg], [longitudeDeg]).
     */
    fun calculateSunPosition(
        instant: Instant,
        latitudeDeg: Double,
        longitudeDeg: Double
    ): SunPosition {
        val jdUt = instantToJulianDay(instant)
        val deltaT = estimateDeltaTSeconds(jdUt)
        val jde = jdUt + deltaT / 86400.0

        // Julian centuries from J2000.0 (TT for ephemeris, UT for sidereal time)
        val t = (jde - J2000_JD) / 36525.0
        val tUt = (jdUt - J2000_JD) / 36525.0

        // 1. Geometric mean longitude of the Sun (degrees)
        val l0 = CoordinateMath.normalizeAzimuth(
            280.46646 + t * (36000.76983 + t * 0.0003032)
        )

        // 2. Mean anomaly of the Sun (degrees)
        val mDeg = CoordinateMath.normalizeAzimuth(
            357.52911 + t * (35999.05029 - 0.0001537 * t)
        )
        val mRad = Math.toRadians(mDeg)

        // 3. Eccentricity of Earth's orbit
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)

        // 4. Sun's equation of the center (degrees)
        val cDeg = sin(mRad) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
            sin(2.0 * mRad) * (0.019993 - 0.000101 * t) +
            sin(3.0 * mRad) * 0.000289

        // 5. True longitude and true anomaly
        val trueLonDeg = l0 + cDeg
        val trueAnomalyRad = Math.toRadians(mDeg + cDeg)

        // 6. Sun-Earth radius vector (AU) & apparent angular semi-diameter
        val distanceAu = (1.000001018 * (1.0 - e * e)) / (1.0 + e * cos(trueAnomalyRad))
        // Solar semi-diameter at 1 AU = 959.63 arcsec = 0.266564 deg
        val angularRadiusDeg = 0.266564 / distanceAu

        // 7. Apparent longitude (corrected for nutation & aberration)
        val omegaDeg = 125.04 - 1934.136 * t
        val omegaRad = Math.toRadians(omegaDeg)
        val lambdaDeg = trueLonDeg - 0.00569 - 0.00478 * sin(omegaRad)
        val lambdaRad = Math.toRadians(lambdaDeg)

        // 8. Mean and true obliquity of the ecliptic (Meeus eq. 22.2)
        val eps0Seconds = 21.448 - t * (46.8150 + t * (0.00059 - t * 0.001813))
        val eps0Deg = 23.0 + (26.0 + eps0Seconds / 60.0) / 60.0
        val epsDeg = eps0Deg + 0.00256 * cos(omegaRad)
        val epsRad = Math.toRadians(epsDeg)

        // 9. Apparent Right Ascension (RA) and Declination (Dec)
        val sinLambda = sin(lambdaRad)
        val cosLambda = cos(lambdaRad)
        val raRad = atan2(cos(epsRad) * sinLambda, cosLambda)
        val raDeg = CoordinateMath.normalizeAzimuth(Math.toDegrees(raRad))
        val declRad = asin((sin(epsRad) * sinLambda).coerceIn(-1.0, 1.0))
        val declDeg = Math.toDegrees(declRad)

        // 10. Equation of Time (minutes) - Meeus Ch. 28 / NOAA
        val y = tan(epsRad / 2.0).let { it * it }
        val l0Rad = Math.toRadians(l0)
        val eqTimeRad = y * sin(2.0 * l0Rad) -
            2.0 * e * sin(mRad) +
            4.0 * e * y * sin(mRad) * cos(2.0 * l0Rad) -
            0.5 * y * y * sin(4.0 * l0Rad) -
            1.25 * e * e * sin(2.0 * mRad)
        val eqTimeMinutes = 4.0 * Math.toDegrees(eqTimeRad)

        // 11. Greenwich Mean & Apparent Sidereal Time (Meeus Ch. 12)
        val gmstDeg = CoordinateMath.normalizeAzimuth(
            280.46061837 +
                360.98564736629 * (jdUt - J2000_JD) +
                0.000387933 * tUt * tUt -
                (tUt * tUt * tUt) / 38710000.0
        )
        // Nutation in longitude (arcsec) for Equation of the Equinoxes
        val deltaPsiArcSec = -17.20 * sin(omegaRad) - 1.32 * sin(2.0 * l0Rad)
        val eqEquinoxesDeg = (deltaPsiArcSec / 3600.0) * cos(epsRad)
        val gastDeg = CoordinateMath.normalizeAzimuth(gmstDeg + eqEquinoxesDeg)

        // 12. Local Hour Angle H (degrees, +West / -East)
        val hourAngleDeg = CoordinateMath.normalizeSigned180(gastDeg + longitudeDeg - raDeg)
        val haRad = Math.toRadians(hourAngleDeg)

        // 13. Horizontal coordinates (Meeus Ch. 13)
        val latRad = Math.toRadians(latitudeDeg.coerceIn(-89.999, 89.999))
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)
        val sinDecl = sin(declRad)
        val cosDecl = cos(declRad)
        val cosHa = cos(haRad)
        val sinHa = sin(haRad)

        val sinAlt = (sinLat * sinDecl + cosLat * cosDecl * cosHa).coerceIn(-1.0, 1.0)
        val geometricAltDeg = Math.toDegrees(asin(sinAlt))

        // Azimuth measured clockwise from South, then +180 for clockwise from True North
        val azSouthRad = atan2(sinHa * cosDecl, cosHa * sinLat * cosDecl - sinDecl * cosLat)
        val azimuthDeg = CoordinateMath.normalizeAzimuth(Math.toDegrees(azSouthRad) + 180.0)

        // 14. Atmospheric refraction correction
        val apparentAltDeg = geometricAltDeg + calculateAtmosphericRefractionDeg(geometricAltDeg)

        return SunPosition(
            instant = instant,
            azimuthDeg = azimuthDeg,
            geometricAltitudeDeg = geometricAltDeg,
            apparentAltitudeDeg = apparentAltDeg,
            declinationDeg = declDeg,
            equationOfTimeMinutes = eqTimeMinutes,
            distanceAu = distanceAu,
            angularRadiusDeg = angularRadiusDeg
        )
    }

    /**
     * Computes complete daily solar data including sunrise, solar noon, sunset,
     * dense daily path (every 10 minutes), and exact hourly markers (0..23).
     */
    fun calculateDailySunData(
        date: LocalDate,
        selectedTime: LocalTime,
        zoneId: ZoneId,
        latitudeDeg: Double,
        longitudeDeg: Double,
        elevationMeters: Double,
        enableElevationDipCorrection: Boolean
    ): DailySunData {
        val dipDeg = if (enableElevationDipCorrection) {
            calculateHorizonDipDeg(elevationMeters)
        } else {
            0.0
        }
        val targetGeometricAltDeg = STANDARD_SUNRISE_ALTITUDE_DEG - dipDeg

        val dayStart = ZonedDateTime.of(date, LocalTime.MIDNIGHT, zoneId).toInstant()
        val dayEnd = ZonedDateTime.of(date.plusDays(1), LocalTime.MIDNIGHT, zoneId).toInstant()
        val selectedInstant = ZonedDateTime.of(date, selectedTime, zoneId).toInstant()

        val currentSun = calculateSunPosition(selectedInstant, latitudeDeg, longitudeDeg)

        // Sample every 10 minutes across [00:00, 24:00] (145 points) to build trajectory
        // and locate exact root-crossing brackets for sunrise/sunset & peak bracket for noon.
        val sampleStepSec = 600L
        val totalSeconds = dayEnd.epochSecond - dayStart.epochSecond
        val sampleCount = (totalSeconds / sampleStepSec).toInt()
        val pathPoints = ArrayList<SunPosition>(sampleCount + 1)

        var sunriseBracket: Pair<Long, Long>? = null
        var sunsetBracket: Pair<Long, Long>? = null
        var maxAlt = Double.NEGATIVE_INFINITY
        var maxAltEpochSec = dayStart.epochSecond + totalSeconds / 2

        var prevSec = dayStart.epochSecond
        var prevAlt = Double.NaN
        var anyAbove = false
        var anyBelow = false

        for (i in 0..sampleCount) {
            val sec = (dayStart.epochSecond + i * sampleStepSec).coerceAtMost(dayEnd.epochSecond)
            val pos = calculateSunPosition(Instant.ofEpochSecond(sec), latitudeDeg, longitudeDeg)
            pathPoints.add(pos)

            val alt = pos.geometricAltitudeDeg
            if (alt >= targetGeometricAltDeg) anyAbove = true else anyBelow = true

            if (alt > maxAlt) {
                maxAlt = alt
                maxAltEpochSec = sec
            }

            if (i > 0) {
                val prevDiff = prevAlt - targetGeometricAltDeg
                val currDiff = alt - targetGeometricAltDeg
                // Rising crossing: below -> above
                if (prevDiff < 0.0 && currDiff >= 0.0 && sunriseBracket == null) {
                    sunriseBracket = prevSec to sec
                }
                // Setting crossing: above -> below
                if (prevDiff >= 0.0 && currDiff < 0.0) {
                    sunsetBracket = prevSec to sec
                }
            }
            prevSec = sec
            prevAlt = alt
        }

        // Exact hourly markers 0..23
        val hourlyMarkers = (0..23).map { hour ->
            val inst = ZonedDateTime.of(date, LocalTime.of(hour, 0), zoneId).toInstant()
            calculateSunPosition(inst, latitudeDeg, longitudeDeg)
        }

        // Refine sunrise via bisection to < 0.1s precision
        val sunriseEvent = sunriseBracket?.let { (t0, t1) ->
            val exactInstant = bisectAltitudeCrossing(
                startSec = t0.toDouble(),
                endSec = t1.toDouble(),
                targetGeometricAltDeg = targetGeometricAltDeg,
                rising = true,
                lat = latitudeDeg,
                lon = longitudeDeg
            )
            val pos = calculateSunPosition(exactInstant, latitudeDeg, longitudeDeg)
            SunEvent(exactInstant, pos.azimuthDeg, pos.apparentAltitudeDeg)
        }

        // Refine sunset via bisection to < 0.1s precision
        val sunsetEvent = sunsetBracket?.let { (t0, t1) ->
            val exactInstant = bisectAltitudeCrossing(
                startSec = t0.toDouble(),
                endSec = t1.toDouble(),
                targetGeometricAltDeg = targetGeometricAltDeg,
                rising = false,
                lat = latitudeDeg,
                lon = longitudeDeg
            )
            val pos = calculateSunPosition(exactInstant, latitudeDeg, longitudeDeg)
            SunEvent(exactInstant, pos.azimuthDeg, pos.apparentAltitudeDeg)
        }

        // Refine Solar Noon via golden-section search in [maxAltEpochSec - 900, maxAltEpochSec + 900]
        val noonLow = (maxAltEpochSec - 900L).coerceAtLeast(dayStart.epochSecond).toDouble()
        val noonHigh = (maxAltEpochSec + 900L).coerceAtMost(dayEnd.epochSecond).toDouble()
        val noonInstant = goldenSectionMaxAltitude(noonLow, noonHigh, latitudeDeg, longitudeDeg)
        val noonPos = calculateSunPosition(noonInstant, latitudeDeg, longitudeDeg)
        val solarNoonEvent = SunEvent(noonInstant, noonPos.azimuthDeg, noonPos.apparentAltitudeDeg)

        val dayCondition = when {
            sunriseEvent == null && sunsetEvent == null && anyAbove && !anyBelow -> DayCondition.MIDNIGHT_SUN
            sunriseEvent == null && sunsetEvent == null && !anyAbove && anyBelow -> DayCondition.POLAR_NIGHT
            else -> DayCondition.NORMAL
        }

        return DailySunData(
            date = date,
            zoneId = zoneId,
            currentSun = currentSun,
            sunrise = sunriseEvent,
            solarNoon = solarNoonEvent,
            sunset = sunsetEvent,
            dayCondition = dayCondition,
            horizonDipDeg = dipDeg,
            pathPoints = pathPoints,
            hourlyMarkers = hourlyMarkers
        )
    }

    /**
     * Calculates summer solstice (highest trajectory) and winter solstice (lowest trajectory)
     * reference paths for the given [year] and observer coordinates.
     */
    fun calculateSolsticePaths(
        year: Int,
        zoneId: ZoneId,
        latitudeDeg: Double,
        longitudeDeg: Double
    ): SolsticePaths {
        // June 21 and December 21 accurately capture max/min solar declination within < 0.01 deg
        val summerDate = LocalDate.of(year, 6, 21)
        val winterDate = LocalDate.of(year, 12, 21)

        val summerPath = sampleDayPath(summerDate, zoneId, latitudeDeg, longitudeDeg, stepMinutes = 15)
        val winterPath = sampleDayPath(winterDate, zoneId, latitudeDeg, longitudeDeg, stepMinutes = 15)

        return SolsticePaths(
            year = year,
            summerSolsticePath = summerPath,
            winterSolsticePath = winterPath
        )
    }

    private fun sampleDayPath(
        date: LocalDate,
        zoneId: ZoneId,
        lat: Double,
        lon: Double,
        stepMinutes: Int
    ): List<SunPosition> {
        val start = ZonedDateTime.of(date, LocalTime.MIDNIGHT, zoneId).toInstant()
        val steps = (24 * 60) / stepMinutes
        return (0..steps).map { i ->
            val inst = start.plusSeconds(i.toLong() * stepMinutes * 60L)
            calculateSunPosition(inst, lat, lon)
        }
    }

    private fun bisectAltitudeCrossing(
        startSec: Double,
        endSec: Double,
        targetGeometricAltDeg: Double,
        rising: Boolean,
        lat: Double,
        lon: Double
    ): Instant {
        var lo = startSec
        var hi = endSec
        // 24 iterations on a 600s interval yields 600 / 2^24 ≈ 0.000035s precision
        repeat(24) {
            val mid = 0.5 * (lo + hi)
            val inst = epochDoubleToInstant(mid)
            val alt = calculateSunPosition(inst, lat, lon).geometricAltitudeDeg
            val diff = alt - targetGeometricAltDeg
            if (rising) {
                if (diff < 0.0) lo = mid else hi = mid
            } else {
                if (diff > 0.0) lo = mid else hi = mid
            }
        }
        return epochDoubleToInstant(0.5 * (lo + hi))
    }

    private fun goldenSectionMaxAltitude(
        lowSec: Double,
        highSec: Double,
        lat: Double,
        lon: Double
    ): Instant {
        val invPhi = (sqrt(5.0) - 1.0) / 2.0
        var a = lowSec
        var b = highSec
        var c = b - (b - a) * invPhi
        var d = a + (b - a) * invPhi
        var fc = calculateSunPosition(epochDoubleToInstant(c), lat, lon).geometricAltitudeDeg
        var fd = calculateSunPosition(epochDoubleToInstant(d), lat, lon).geometricAltitudeDeg

        repeat(26) {
            if (fc < fd) {
                a = c
                c = d
                fc = fd
                d = a + (b - a) * invPhi
                fd = calculateSunPosition(epochDoubleToInstant(d), lat, lon).geometricAltitudeDeg
            } else {
                b = d
                d = c
                fd = fc
                c = b - (b - a) * invPhi
                fc = calculateSunPosition(epochDoubleToInstant(c), lat, lon).geometricAltitudeDeg
            }
        }
        return epochDoubleToInstant(0.5 * (a + b))
    }

    private fun epochDoubleToInstant(epochSeconds: Double): Instant {
        val wholeSec = kotlin.math.floor(epochSeconds).toLong()
        val nanos = ((epochSeconds - wholeSec) * 1_000_000_000.0).toLong().coerceIn(0L, 999_999_999L)
        return Instant.ofEpochSecond(wholeSec, nanos)
    }
}
