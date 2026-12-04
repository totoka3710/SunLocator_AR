package com.sunlocator.ar.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.SolsticePaths
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

data class ScreenLabel(
    val text: String,
    val x: Float,
    val y: Float,
    val colorArgb: Long,
    val isBold: Boolean = false,
    val fontSizeSp: Float = 11f
)

data class CompassOverlayLabels(
    val cardinalLabels: List<ScreenLabel> = emptyList(),
    val hourLabels: List<ScreenLabel> = emptyList(),
    val eventLabels: List<ScreenLabel> = emptyList()
)

data class CompassRenderState(
    val dailySun: DailySunData? = null,
    val solsticePaths: SolsticePaths? = null,
    val visibility: CardVisibility = CardVisibility(),
    val showBelowHorizon: Boolean = false,
    val showSolstices: Boolean = false,
    val deviceTrueAzimuthDeg: Float = 0f,
    val devicePitchDeg: Float = -45f,
    val isCompassLocked: Boolean = true,
    val manualYawDeg: Float = 180f,
    val manualPitchDeg: Float = 48f,
    val zoomScale: Float = 1.0f
)

/**
 * OpenGL ES 3.0 3D Celestial Hemisphere Dome Renderer for the 3D Compass View.
 *
 * World coordinate system: True-North EUS (+X East, +Y Up, +Z South, -Z North).
 * Observer stands at origin (0,0,0) inside a unit celestial sphere (R = 1.0).
 * The far edge of the dome (top of screen) aligns with the viewing direction (red triangle marker).
 */
class Compass3DRenderer(
    private val onLabelsProjected: (CompassOverlayLabels) -> Unit
) : GLSurfaceView.Renderer {

    @Volatile
    private var state: CompassRenderState = CompassRenderState()

    private var program = 0
    private var uMvpLocation = 0
    private var uColorLocation = 0
    private var uPointSizeLocation = 0

    private var viewportWidth = 1
    private var viewportHeight = 1

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)

    // Precomputed static geometry buffers
    private lateinit var groundDiskBuffer: FloatBuffer
    private var groundDiskVertexCount = 0

    private lateinit var domeWireframeBuffer: FloatBuffer
    private var domeWireframeVertexCount = 0

    private lateinit var compassTicksMajorBuffer: FloatBuffer
    private var compassTicksMajorCount = 0

    private lateinit var compassTicksMinorBuffer: FloatBuffer
    private var compassTicksMinorCount = 0

    private lateinit var observerCrossBuffer: FloatBuffer
    private var observerCrossCount = 0

    private lateinit var sunSphereBuffer: FloatBuffer
    private var sunSphereVertexCount = 0

    private var lastLabelPostTimeMs = 0L

    // Smooth camera state (shared for seamless compass ON <-> OFF handoff)
    @Volatile
    private var renderedYawDeg: Float = 0f

    @Volatile
    private var renderedElevDeg: Float = 48f

    private var cameraInitialized = false
    private var lastFrameNanos = 0L

    fun updateState(newState: CompassRenderState) {
        state = newState
    }

    fun getCurrentCameraAngles(): Pair<Float, Float> = renderedYawDeg to renderedElevDeg

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.035f, 0.051f, 0.086f, 1.0f) // Deep astronomy dark #090D16
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        program = GlUtils.linkProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        uMvpLocation = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        uColorLocation = GLES30.glGetUniformLocation(program, "uColor")
        uPointSizeLocation = GLES30.glGetUniformLocation(program, "uPointSize")

        buildStaticGeometry()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        val aspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        Matrix.perspectiveM(projMatrix, 0, 44f, aspect, 0.05f, 50f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val s = state

        // Determine active camera orientation:
        // - Compass ON: smoothly tracks device True-North azimuth AND pitch-mapped elevation
        //   (phone flat -90 deg -> top-down 88 deg; phone upright 0 deg -> low horizon 8 deg).
        // - Compass OFF: 1:1 manual orbit rotation via manualYawDeg & manualPitchDeg.
        val nowNanos = System.nanoTime()
        val dtSec = if (lastFrameNanos == 0L) 0.016f
        else ((nowNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
        lastFrameNanos = nowNanos

        val targetAzimuthDeg = if (s.isCompassLocked) s.deviceTrueAzimuthDeg else s.manualYawDeg
        val targetElevDeg = if (s.isCompassLocked) {
            CoordinateMath.devicePitchToCompassElevationDeg(s.devicePitchDeg)
        } else {
            s.manualPitchDeg.coerceIn(5f, CoordinateMath.COMPASS_MAX_ELEVATION_DEG)
        }

        if (!cameraInitialized || !s.isCompassLocked) {
            renderedYawDeg = CoordinateMath.normalizeAzimuth(targetAzimuthDeg)
            renderedElevDeg = targetElevDeg
            cameraInitialized = true
        } else {
            // Frame-rate-independent exponential glide for smooth pitch tracking & compass re-lock
            val alpha = 1f - kotlin.math.exp(-dtSec * 12f)
            val dYaw = CoordinateMath.shortestAngleDeltaDeg(renderedYawDeg, targetAzimuthDeg)
            renderedYawDeg = CoordinateMath.normalizeAzimuth(renderedYawDeg + dYaw * alpha)
            renderedElevDeg = (renderedElevDeg + (targetElevDeg - renderedElevDeg) * alpha)
                .coerceIn(CoordinateMath.COMPASS_MIN_ELEVATION_DEG, CoordinateMath.COMPASS_MAX_ELEVATION_DEG)
        }

        val viewAzimuthDeg = renderedYawDeg
        val viewPitchDeg = renderedElevDeg
        val distance = (3.05f / s.zoomScale.coerceIn(0.55f, 2.8f))

        // Singularity-free orbital camera (safe all the way to top-down 88-90 deg without gimbal lock)
        val eyeAndUp = CoordinateMath.computeOrbitCameraEyeAndUp(viewAzimuthDeg, viewPitchDeg, distance)
        val targetY = 0.15f * cos(Math.toRadians(viewPitchDeg.toDouble())).toFloat()

        Matrix.setLookAtM(
            viewMatrix, 0,
            eyeAndUp[0], eyeAndUp[1], eyeAndUp[2],
            0f, targetY, 0f,
            eyeAndUp[3], eyeAndUp[4], eyeAndUp[5]
        )
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(uMvpLocation, 1, false, vpMatrix, 0)
        GLES30.glUniform1f(uPointSizeLocation, 10f)

        // 1. Ground disk (semi-transparent dark blue-slate)
        GLES30.glDepthMask(false)
        drawPrimitives(groundDiskBuffer, groundDiskVertexCount, GLES30.GL_TRIANGLE_FAN, 0.08f, 0.13f, 0.22f, 0.72f)

        // 2. Dome wireframe & altitude rings
        GLES30.glLineWidth(1.5f)
        drawPrimitives(domeWireframeBuffer, domeWireframeVertexCount, GLES30.GL_LINES, 0.30f, 0.45f, 0.68f, 0.30f)

        // 3. Compass ground ticks & observer center crosshair
        GLES30.glLineWidth(1.8f)
        drawPrimitives(compassTicksMinorBuffer, compassTicksMinorCount, GLES30.GL_LINES, 0.48f, 0.62f, 0.80f, 0.45f)
        GLES30.glLineWidth(3.0f)
        drawPrimitives(compassTicksMajorBuffer, compassTicksMajorCount, GLES30.GL_LINES, 0.78f, 0.88f, 1.0f, 0.85f)
        drawPrimitives(observerCrossBuffer, observerCrossCount, GLES30.GL_LINES, 0.60f, 0.80f, 1.0f, 0.75f)

        // 4. Red Triangle Heading Marker on the far rim of the dome (pointing toward phone heading)
        drawHeadingTriangleOnRim(viewAzimuthDeg)

        GLES30.glDepthMask(true)

        // 5. Summer & Winter Solstice reference dashed trajectories (when enabled in Settings)
        if (s.showSolstices && s.solsticePaths != null) {
            drawDashedTrajectory(
                points = s.solsticePaths.summerSolsticePath,
                includeBelowHorizon = s.showBelowHorizon,
                r = 1.0f, g = 0.50f, b = 0.67f, a = 0.65f,
                lineWidth = 2.4f
            )
            drawDashedTrajectory(
                points = s.solsticePaths.winterSolsticePath,
                includeBelowHorizon = s.showBelowHorizon,
                r = 0.31f, g = 0.76f, b = 0.97f, a = 0.65f,
                lineWidth = 2.4f
            )
        }

        // 6. Selected Date Solar Trajectory & 3 Radial Ground Direction Lines
        val daily = s.dailySun
        if (daily != null) {
            // Below-horizon night path (when enabled)
            if (s.showBelowHorizon) {
                drawSolarArcSegment(
                    points = daily.pathPoints,
                    aboveHorizonOnly = false,
                    belowHorizonOnly = true,
                    r = 0.38f, g = 0.48f, b = 0.82f, a = 0.52f,
                    lineWidth = 3.0f
                )
            }
            // Above-horizon daylight path
            drawSolarArcSegment(
                points = daily.pathPoints,
                aboveHorizonOnly = true,
                belowHorizonOnly = false,
                r = 1.0f, g = 0.78f, b = 0.25f, a = 0.96f,
                lineWidth = 5.5f
            )

            // Hourly node dots on path
            drawHourlyDots(daily, s.showBelowHorizon)

            // Radial ground line 1: Sunrise direction
            if (s.visibility.showSunrise && daily.sunrise != null) {
                drawGroundRay(daily.sunrise.azimuthDeg, 1.0f, 0.60f, 0.0f, 0.95f, 4.5f)
            }

            // Radial ground line 3: Sunset direction
            if (s.visibility.showSunset && daily.sunset != null) {
                drawGroundRay(daily.sunset.azimuthDeg, 1.0f, 0.34f, 0.13f, 0.95f, 4.5f)
            }

            // Radial ground line 2 + 3D Sun Marker: Current (selected) sun
            if (s.visibility.showCurrentSun) {
                val sun = daily.currentSun
                val sunVisible = sun.apparentAltitudeDeg >= -0.833 || s.showBelowHorizon
                drawGroundRay(sun.azimuthDeg, 1.0f, 0.84f, 0.31f, 0.98f, 5.0f)

                if (sunVisible) {
                    val sunPos = CoordinateMath.celestialToEus(sun.azimuthDeg, sun.apparentAltitudeDeg, 1.0f)
                    val groundEnd = CoordinateMath.celestialToEus(sun.azimuthDeg, 0.0, 1.0f)
                    // Vertical elevation projection line from ground azimuth point to 3D sun
                    val dropLine = GlUtils.createFloatBuffer(
                        floatArrayOf(
                            groundEnd[0], 0.005f, groundEnd[2],
                            sunPos[0], sunPos[1], sunPos[2]
                        )
                    )
                    GLES30.glLineWidth(2.4f)
                    drawPrimitives(dropLine, 2, GLES30.GL_LINES, 1.0f, 0.88f, 0.45f, 0.55f)

                    // 3D Sun glowing corona + solid core
                    val isAbove = sun.apparentAltitudeDeg >= 0.0
                    drawSunMarker3D(sunPos[0], sunPos[1], sunPos[2], isAbove)
                }
            }
        }

        // 7. Project crisp 2D screen labels (throttled ~30fps to keep Compose smooth)
        val now = System.currentTimeMillis()
        if (now - lastLabelPostTimeMs >= 32L) {
            lastLabelPostTimeMs = now
            projectAndEmitLabels(s)
        }
    }

    private fun drawHeadingTriangleOnRim(azimuthDeg: Float) {
        val azRad = Math.toRadians(azimuthDeg.toDouble())
        val forwardX = sin(azRad).toFloat()
        val forwardZ = -cos(azRad).toFloat()
        val rightX = cos(azRad).toFloat()
        val rightZ = sin(azRad).toFloat()

        // Triangle pointing outward at the far rim of the compass circle (radius 1.02 .. 1.13)
        val tipR = 1.13f
        val baseR = 1.02f
        val halfW = 0.055f
        val y = 0.012f

        val verts = floatArrayOf(
            forwardX * tipR, y, forwardZ * tipR,
            forwardX * baseR - rightX * halfW, y, forwardZ * baseR - rightZ * halfW,
            forwardX * baseR + rightX * halfW, y, forwardZ * baseR + rightZ * halfW
        )
        val buf = GlUtils.createFloatBuffer(verts)
        drawPrimitives(buf, 3, GLES30.GL_TRIANGLES, 1.0f, 0.25f, 0.25f, 1.0f)
    }

    private fun drawGroundRay(azimuthDeg: Double, r: Float, g: Float, b: Float, a: Float, width: Float) {
        val end = CoordinateMath.celestialToEus(azimuthDeg, 0.0, 1.0f)
        val lineBuf = GlUtils.createFloatBuffer(
            floatArrayOf(
                0f, 0.008f, 0f,
                end[0], 0.008f, end[2]
            )
        )
        GLES30.glLineWidth(width)
        drawPrimitives(lineBuf, 2, GLES30.GL_LINES, r, g, b, a)

        // Endpoint dot on horizon
        val dotBuf = GlUtils.createFloatBuffer(floatArrayOf(end[0], 0.012f, end[2]))
        GLES30.glUniform1f(uPointSizeLocation, 14f)
        drawPrimitives(dotBuf, 1, GLES30.GL_POINTS, r, g, b, a)
    }

    private fun drawSolarArcSegment(
        points: List<com.sunlocator.ar.domain.model.SunPosition>,
        aboveHorizonOnly: Boolean,
        belowHorizonOnly: Boolean,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
        lineWidth: Float
    ) {
        if (points.size < 2) return
        val segments = ArrayList<Float>()
        for (i in 0 until points.size - 1) {
            val p0 = points[i]
            val p1 = points[i + 1]
            val isAbove = p0.apparentAltitudeDeg >= -0.85 || p1.apparentAltitudeDeg >= -0.85
            val isBelow = p0.apparentAltitudeDeg < -0.5 || p1.apparentAltitudeDeg < -0.5

            if (aboveHorizonOnly && !isAbove) continue
            if (belowHorizonOnly && !isBelow) continue

            val v0 = CoordinateMath.celestialToEus(p0.azimuthDeg, p0.apparentAltitudeDeg, 1.0f)
            val v1 = CoordinateMath.celestialToEus(p1.azimuthDeg, p1.apparentAltitudeDeg, 1.0f)
            segments.add(v0[0]); segments.add(v0[1]); segments.add(v0[2])
            segments.add(v1[0]); segments.add(v1[1]); segments.add(v1[2])
        }
        if (segments.isEmpty()) return
        val buf = GlUtils.createFloatBuffer(segments.toFloatArray())
        GLES30.glLineWidth(lineWidth)
        drawPrimitives(buf, segments.size / 3, GLES30.GL_LINES, r, g, b, a)
    }

    private fun drawDashedTrajectory(
        points: List<com.sunlocator.ar.domain.model.SunPosition>,
        includeBelowHorizon: Boolean,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
        lineWidth: Float
    ) {
        if (points.size < 2) return
        val segments = ArrayList<Float>()
        for (i in 0 until points.size - 1 step 2) {
            val p0 = points[i]
            val p1 = points[i + 1]
            if (!includeBelowHorizon && p0.apparentAltitudeDeg < -0.5 && p1.apparentAltitudeDeg < -0.5) {
                continue
            }
            val v0 = CoordinateMath.celestialToEus(p0.azimuthDeg, p0.apparentAltitudeDeg, 1.0f)
            val v1 = CoordinateMath.celestialToEus(p1.azimuthDeg, p1.apparentAltitudeDeg, 1.0f)
            segments.add(v0[0]); segments.add(v0[1]); segments.add(v0[2])
            segments.add(v1[0]); segments.add(v1[1]); segments.add(v1[2])
        }
        if (segments.isEmpty()) return
        val buf = GlUtils.createFloatBuffer(segments.toFloatArray())
        GLES30.glLineWidth(lineWidth)
        drawPrimitives(buf, segments.size / 3, GLES30.GL_LINES, r, g, b, a)
    }

    private fun drawHourlyDots(daily: DailySunData, showBelowHorizon: Boolean) {
        val pts = ArrayList<Float>()
        for (h in daily.hourlyMarkers) {
            if (!showBelowHorizon && h.apparentAltitudeDeg < -0.5) continue
            val v = CoordinateMath.celestialToEus(h.azimuthDeg, h.apparentAltitudeDeg, 1.0f)
            pts.add(v[0]); pts.add(v[1]); pts.add(v[2])
        }
        if (pts.isEmpty()) return
        val buf = GlUtils.createFloatBuffer(pts.toFloatArray())
        GLES30.glUniform1f(uPointSizeLocation, 10f)
        drawPrimitives(buf, pts.size / 3, GLES30.GL_POINTS, 1.0f, 0.94f, 0.72f, 0.95f)
    }

    private fun drawSunMarker3D(x: Float, y: Float, z: Float, isAboveHorizon: Boolean) {
        val model = FloatArray(16)
        val mvp = FloatArray(16)

        // Outer soft glow halo
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, x, y, z)
        Matrix.scaleM(model, 0, 0.088f, 0.088f, 0.088f)
        Matrix.multiplyMM(mvp, 0, vpMatrix, 0, model, 0)
        GLES30.glUniformMatrix4fv(uMvpLocation, 1, false, mvp, 0)
        GLES30.glDepthMask(false)
        if (isAboveHorizon) {
            drawPrimitives(sunSphereBuffer, sunSphereVertexCount, GLES30.GL_TRIANGLES, 1.0f, 0.74f, 0.10f, 0.34f)
        } else {
            drawPrimitives(sunSphereBuffer, sunSphereVertexCount, GLES30.GL_TRIANGLES, 0.45f, 0.55f, 0.95f, 0.30f)
        }

        // Solid luminous sun sphere
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, x, y, z)
        Matrix.scaleM(model, 0, 0.048f, 0.048f, 0.048f)
        Matrix.multiplyMM(mvp, 0, vpMatrix, 0, model, 0)
        GLES30.glUniformMatrix4fv(uMvpLocation, 1, false, mvp, 0)
        GLES30.glDepthMask(true)
        if (isAboveHorizon) {
            drawPrimitives(sunSphereBuffer, sunSphereVertexCount, GLES30.GL_TRIANGLES, 1.0f, 0.92f, 0.40f, 1.0f)
        } else {
            drawPrimitives(sunSphereBuffer, sunSphereVertexCount, GLES30.GL_TRIANGLES, 0.62f, 0.70f, 1.0f, 0.90f)
        }

        // Restore shared VP matrix
        GLES30.glUniformMatrix4fv(uMvpLocation, 1, false, vpMatrix, 0)
    }

    private fun projectAndEmitLabels(s: CompassRenderState) {
        val cardinals = ArrayList<ScreenLabel>()
        val cardinalDefs = listOf(
            Triple("N", 0.0, 0xFFFF5252L),
            Triple("NE", 45.0, 0xFF90CAF9L),
            Triple("E", 90.0, 0xFFE3F2FDL),
            Triple("SE", 135.0, 0xFF90CAF9L),
            Triple("S", 180.0, 0xFFE3F2FDL),
            Triple("SW", 225.0, 0xFF90CAF9L),
            Triple("W", 270.0, 0xFFE3F2FDL),
            Triple("NW", 315.0, 0xFF90CAF9L)
        )
        for ((text, az, color) in cardinalDefs) {
            val pos = CoordinateMath.celestialToEus(az, 0.0, 1.15f)
            val p = GlUtils.projectWorldToScreen(pos[0], 0.02f, pos[2], vpMatrix, viewportWidth, viewportHeight)
            if (p.visible) {
                val isPrimary = text.length == 1
                cardinals.add(
                    ScreenLabel(
                        text = text,
                        x = p.x,
                        y = p.y,
                        colorArgb = color,
                        isBold = isPrimary,
                        fontSizeSp = if (isPrimary) 14f else 10.5f
                    )
                )
            }
        }

        val hours = ArrayList<ScreenLabel>()
        val events = ArrayList<ScreenLabel>()
        val daily = s.dailySun
        if (daily != null) {
            daily.hourlyMarkers.forEachIndexed { hour, pos ->
                val isAbove = pos.apparentAltitudeDeg >= -0.5
                if (!s.showBelowHorizon && !isAbove) return@forEachIndexed
                // Show every hour above horizon (or every 2 hours when below to reduce clutter)
                if (!isAbove && hour % 2 != 0) return@forEachIndexed
                val v = CoordinateMath.celestialToEus(pos.azimuthDeg, pos.apparentAltitudeDeg, 1.07f)
                val p = GlUtils.projectWorldToScreen(v[0], v[1], v[2], vpMatrix, viewportWidth, viewportHeight)
                if (p.visible) {
                    hours.add(
                        ScreenLabel(
                            text = "${hour}:00",
                            x = p.x,
                            y = p.y,
                            colorArgb = if (isAbove) 0xFFFFF3C4L else 0xFF9FA8DAL,
                            isBold = hour == 12,
                            fontSizeSp = 10f
                        )
                    )
                }
            }

            if (s.visibility.showSunrise && daily.sunrise != null) {
                val v = CoordinateMath.celestialToEus(daily.sunrise.azimuthDeg, 3.0, 1.08f)
                val p = GlUtils.projectWorldToScreen(v[0], v[1], v[2], vpMatrix, viewportWidth, viewportHeight)
                if (p.visible) {
                    events.add(ScreenLabel("日の出", p.x, p.y, 0xFFFFB74DL, isBold = true, fontSizeSp = 11f))
                }
            }

            if (s.visibility.showSunset && daily.sunset != null) {
                val v = CoordinateMath.celestialToEus(daily.sunset.azimuthDeg, 3.0, 1.08f)
                val p = GlUtils.projectWorldToScreen(v[0], v[1], v[2], vpMatrix, viewportWidth, viewportHeight)
                if (p.visible) {
                    events.add(ScreenLabel("日の入り", p.x, p.y, 0xFFFF7043L, isBold = true, fontSizeSp = 11f))
                }
            }
        }

        onLabelsProjected(
            CompassOverlayLabels(
                cardinalLabels = cardinals,
                hourLabels = hours,
                eventLabels = events
            )
        )
    }

    private fun drawPrimitives(
        buffer: FloatBuffer,
        vertexCount: Int,
        mode: Int,
        r: Float,
        g: Float,
        b: Float,
        a: Float
    ) {
        GLES30.glUniform4f(uColorLocation, r, g, b, a)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, buffer)
        GLES30.glDrawArrays(mode, 0, vertexCount)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun buildStaticGeometry() {
        // 1. Ground disk triangle fan
        val diskSegs = 72
        val diskVerts = FloatArray((diskSegs + 2) * 3)
        diskVerts[0] = 0f; diskVerts[1] = 0f; diskVerts[2] = 0f
        for (i in 0..diskSegs) {
            val angle = Math.toRadians(i * 360.0 / diskSegs)
            val idx = (i + 1) * 3
            diskVerts[idx] = sin(angle).toFloat()
            diskVerts[idx + 1] = 0f
            diskVerts[idx + 2] = -cos(angle).toFloat()
        }
        groundDiskBuffer = GlUtils.createFloatBuffer(diskVerts)
        groundDiskVertexCount = diskSegs + 2

        // 2. Hemisphere wireframe (altitude rings at 0, 30, 60 deg + 12 meridians + inner ground rings)
        val wire = ArrayList<Float>()
        val ringSteps = 72
        for (altDeg in listOf(0.0, 30.0, 60.0)) {
            for (i in 0 until ringSteps) {
                val p0 = CoordinateMath.celestialToEus(i * 360.0 / ringSteps, altDeg, 1.0f)
                val p1 = CoordinateMath.celestialToEus((i + 1) * 360.0 / ringSteps, altDeg, 1.0f)
                wire.add(p0[0]); wire.add(p0[1]); wire.add(p0[2])
                wire.add(p1[0]); wire.add(p1[1]); wire.add(p1[2])
            }
        }
        // Concentric ground rings at r = 0.33, 0.66
        for (rad in listOf(0.33f, 0.66f)) {
            for (i in 0 until ringSteps) {
                val a0 = Math.toRadians(i * 360.0 / ringSteps)
                val a1 = Math.toRadians((i + 1) * 360.0 / ringSteps)
                wire.add((rad * sin(a0)).toFloat()); wire.add(0.002f); wire.add((-rad * cos(a0)).toFloat())
                wire.add((rad * sin(a1)).toFloat()); wire.add(0.002f); wire.add((-rad * cos(a1)).toFloat())
            }
        }
        // Meridian arcs every 30 deg
        for (az in 0 until 360 step 30) {
            for (alt in 0 until 90 step 6) {
                val p0 = CoordinateMath.celestialToEus(az.toDouble(), alt.toDouble(), 1.0f)
                val p1 = CoordinateMath.celestialToEus(az.toDouble(), (alt + 6).toDouble(), 1.0f)
                wire.add(p0[0]); wire.add(p0[1]); wire.add(p0[2])
                wire.add(p1[0]); wire.add(p1[1]); wire.add(p1[2])
            }
        }
        domeWireframeBuffer = GlUtils.createFloatBuffer(wire.toFloatArray())
        domeWireframeVertexCount = wire.size / 3

        // 3. Compass perimeter ticks every 5 deg (major at 30 deg / cardinal)
        val majorTicks = ArrayList<Float>()
        val minorTicks = ArrayList<Float>()
        for (deg in 0 until 360 step 5) {
            val rad = Math.toRadians(deg.toDouble())
            val sx = sin(rad).toFloat()
            val cz = -cos(rad).toFloat()
            val isMajor = deg % 30 == 0
            val innerR = when {
                deg % 90 == 0 -> 0.88f
                deg % 30 == 0 -> 0.92f
                else -> 0.955f
            }
            val outerR = 1.0f
            val target = if (isMajor) majorTicks else minorTicks
            target.add(sx * innerR); target.add(0.004f); target.add(cz * innerR)
            target.add(sx * outerR); target.add(0.004f); target.add(cz * outerR)
        }
        compassTicksMajorBuffer = GlUtils.createFloatBuffer(majorTicks.toFloatArray())
        compassTicksMajorCount = majorTicks.size / 3
        compassTicksMinorBuffer = GlUtils.createFloatBuffer(minorTicks.toFloatArray())
        compassTicksMinorCount = minorTicks.size / 3

        // 4. Center observer crosshair
        val cross = floatArrayOf(
            -0.06f, 0.006f, 0f, 0.06f, 0.006f, 0f,
            0f, 0.006f, -0.06f, 0f, 0.006f, 0.06f
        )
        observerCrossBuffer = GlUtils.createFloatBuffer(cross)
        observerCrossCount = 4

        // 5. Unit UV sphere for 3D Sun marker
        val sphereVerts = ArrayList<Float>()
        val latBands = 12
        val lonBands = 16
        for (lat in 0 until latBands) {
            val theta0 = Math.PI * lat / latBands - Math.PI / 2.0
            val theta1 = Math.PI * (lat + 1) / latBands - Math.PI / 2.0
            for (lon in 0 until lonBands) {
                val phi0 = 2.0 * Math.PI * lon / lonBands
                val phi1 = 2.0 * Math.PI * (lon + 1) / lonBands

                val p00 = spherePoint(theta0, phi0)
                val p10 = spherePoint(theta1, phi0)
                val p11 = spherePoint(theta1, phi1)
                val p01 = spherePoint(theta0, phi1)

                sphereVerts.addAll(p00); sphereVerts.addAll(p10); sphereVerts.addAll(p11)
                sphereVerts.addAll(p00); sphereVerts.addAll(p11); sphereVerts.addAll(p01)
            }
        }
        sunSphereBuffer = GlUtils.createFloatBuffer(sphereVerts.toFloatArray())
        sunSphereVertexCount = sphereVerts.size / 3
    }

    private fun spherePoint(theta: Double, phi: Double): List<Float> {
        val c = cos(theta)
        return listOf(
            (c * cos(phi)).toFloat(),
            sin(theta).toFloat(),
            (c * sin(phi)).toFloat()
        )
    }

    companion object {
        private val VERTEX_SHADER = """
            #version 300 es
            layout(location = 0) in vec3 aPosition;
            uniform mat4 uMvpMatrix;
            uniform float uPointSize;
            void main() {
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
                gl_PointSize = uPointSize;
            }
        """.trimIndent()

        private val FRAGMENT_SHADER = """
            #version 300 es
            precision mediump float;
            uniform vec4 uColor;
            out vec4 fragColor;
            void main() {
                fragColor = uColor;
            }
        """.trimIndent()
    }
}
