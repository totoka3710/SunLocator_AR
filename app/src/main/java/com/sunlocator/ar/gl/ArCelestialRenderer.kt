package com.sunlocator.ar.gl

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.sunlocator.ar.ar.ArCoreFrameResult
import com.sunlocator.ar.ar.ArCoreManager
import com.sunlocator.ar.ar.StreetscapeMeshData
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.model.ArTrackingSource
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.SolsticePaths
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

data class ArOverlayLabels(
    val cardinalLabels: List<ScreenLabel> = emptyList(),
    val hourLabels: List<ScreenLabel> = emptyList(),
    val eventLabels: List<ScreenLabel> = emptyList(),
    val sunLabel: ScreenLabel? = null
)

data class ArRenderState(
    val dailySun: DailySunData? = null,
    val solsticePaths: SolsticePaths? = null,
    val visibility: CardVisibility = CardVisibility(),
    val showBelowHorizon: Boolean = false,
    val showSolstices: Boolean = false,
    val arSphereRadiusMeters: Float = 10_000f,
    val occlusionEnabled: Boolean = true,
    val enableAutoGroundDetection: Boolean = true,
    val manualCameraHeightMeters: Float = 1.40f,
    val applyGroundPlaneOffset: Boolean = false,
    val manualAzimuthOffsetDeg: Float = 0f,
    val fallbackCameraToWorldEus: FloatArray = FloatArray(16).apply {
        this[0] = 1f; this[5] = 1f; this[10] = 1f; this[15] = 1f
    },
    val fallbackAzimuthDeg: Float = 0f,
    val fovHorizontalDeg: Float = 56f,
    val fovVerticalDeg: Float = 74f,
    val digitalZoomRatio: Float = 1.0f,
    val transparentBackground: Boolean = true,
    val drawVirtualSkyGrid: Boolean = false,
    val useArCoreCameraBackground: Boolean = false
)

/**
 * High-precision OpenGL ES 3.0 First-Person AR Celestial Renderer shared by:
 * 1. Camera AR (ARCore OES background + VIO/Geospatial pose + 16-bit Depth + StreetscapeGeometry occlusion)
 * 2. Camera AR Multi-Lens Camera2 mode (transparent overlay with exact dynamic FOVx/FOVy projection)
 * 3. Street View AR (transparent overlay synced to StreetViewPanoramaCamera)
 * 4. Virtual First-Person Fallback (dark sky with azimuth/elevation grid when Street View is unavailable)
 */
class ArCelestialRenderer(
    private val arCoreManager: ArCoreManager? = null,
    private val onArCoreTelemetry: ((ArCoreFrameResult) -> Unit)? = null,
    private val onLabelsProjected: (ArOverlayLabels) -> Unit
) : GLSurfaceView.Renderer {

    @Volatile
    private var state: ArRenderState = ArRenderState()

    private var viewportWidth = 1
    private var viewportHeight = 1
    private var displayRotation = 0

    // GL programs
    private var celestialProgram = 0
    private var depthOnlyProgram = 0
    private var cameraBgProgram = 0

    // Uniform locations for celestial program
    private var uCelMvp = 0
    private var uCelColor = 0
    private var uCelPointSize = 0
    private var uCelDepthDistOverride = 0
    private var uCelOcclusionEnabled = 0
    private var uCelHasDepthTex = 0
    private var uCelDepthTex = 0
    private var uCelViewportSize = 0
    private var uCelUvBottomLeft = 0
    private var uCelUvBottomRight = 0
    private var uCelUvTopLeft = 0
    private var uCelZoomRatio = 0

    // Uniform locations for depth-only StreetscapeGeometry pre-pass
    private var uDepthMvp = 0

    // Uniform locations for ARCore OES camera background
    private var uBgTexture = 0
    private var uBgZoomScale = 0

    private var cameraOesTextureId = -1
    private var depthTextureId = -1
    private var hasValidDepthTexture = false

    private val bgQuadVerts: FloatBuffer = GlUtils.createFloatBuffer(
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    )
    private lateinit var unitSphereBuffer: FloatBuffer
    private var unitSphereVertexCount = 0
    private lateinit var virtualGridBuffer: FloatBuffer
    private var virtualGridVertexCount = 0

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)

    private var lastLabelPostMs = 0L
    private var lastTelemetryPostMs = 0L

    fun updateState(newState: ArRenderState) {
        state = newState
    }

    fun updateDisplayRotation(rotation: Int) {
        displayRotation = rotation
        arCoreManager?.onDisplayGeometryChanged(rotation, viewportWidth, viewportHeight)
    }

    fun getCameraOesTextureId(): Int = cameraOesTextureId

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        celestialProgram = GlUtils.linkProgram(CELESTIAL_VS, CELESTIAL_FS)
        uCelMvp = GLES30.glGetUniformLocation(celestialProgram, "uMvpMatrix")
        uCelColor = GLES30.glGetUniformLocation(celestialProgram, "uColor")
        uCelPointSize = GLES30.glGetUniformLocation(celestialProgram, "uPointSize")
        uCelDepthDistOverride = GLES30.glGetUniformLocation(celestialProgram, "uDepthTestDistanceOverride")
        uCelOcclusionEnabled = GLES30.glGetUniformLocation(celestialProgram, "uOcclusionEnabled")
        uCelHasDepthTex = GLES30.glGetUniformLocation(celestialProgram, "uHasDepthTexture")
        uCelDepthTex = GLES30.glGetUniformLocation(celestialProgram, "uDepthTexture")
        uCelViewportSize = GLES30.glGetUniformLocation(celestialProgram, "uViewportSize")
        uCelUvBottomLeft = GLES30.glGetUniformLocation(celestialProgram, "uUvBottomLeft")
        uCelUvBottomRight = GLES30.glGetUniformLocation(celestialProgram, "uUvBottomRight")
        uCelUvTopLeft = GLES30.glGetUniformLocation(celestialProgram, "uUvTopLeft")
        uCelZoomRatio = GLES30.glGetUniformLocation(celestialProgram, "uZoomRatio")

        depthOnlyProgram = GlUtils.linkProgram(DEPTH_ONLY_VS, DEPTH_ONLY_FS)
        uDepthMvp = GLES30.glGetUniformLocation(depthOnlyProgram, "uMvpMatrix")

        cameraBgProgram = runCatching {
            GlUtils.linkProgram(CAMERA_BG_VS, CAMERA_BG_FS)
        }.getOrElse {
            runCatching {
                GlUtils.linkProgram(CAMERA_BG_VS_FALLBACK, CAMERA_BG_FS_FALLBACK)
            }.getOrDefault(0)
        }
        if (cameraBgProgram != 0) {
            uBgTexture = GLES30.glGetUniformLocation(cameraBgProgram, "uCameraTexture")
            uBgZoomScale = GLES30.glGetUniformLocation(cameraBgProgram, "uZoomRatio")
        }

        // Create OES external texture for ARCore camera feed
        val texIds = IntArray(2)
        GLES30.glGenTextures(2, texIds, 0)
        cameraOesTextureId = texIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        // Create RG8 2D texture for ARCore 16-bit depth map (little-endian millimeters)
        depthTextureId = texIds[1]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)

        buildUnitSphere()
        buildVirtualSkyGrid()

        // If ARCore mode is active, attach OES texture and start/resume ARCore session
        if (state.useArCoreCameraBackground && arCoreManager != null) {
            arCoreManager.startOrResume(cameraOesTextureId)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = max(1, width)
        viewportHeight = max(1, height)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
        arCoreManager?.onDisplayGeometryChanged(displayRotation, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val s = state
        val sphereRadius = s.arSphereRadiusMeters.coerceIn(
            CoordinateMath.MIN_AR_SPHERE_RADIUS_METERS,
            CoordinateMath.MAX_AR_SPHERE_RADIUS_METERS
        )
        // Adaptive near/far clip: keeps 5cm indoor dome (R=0.5m) unclipped while preserving Z-precision up to 50km
        val nearClip = if (sphereRadius < 50f) 0.05f else 0.25f
        val farClip = if (sphereRadius < 50f) {
            max(sphereRadius * 4.0f, 120f)
        } else {
            max(sphereRadius * 1.4f, 65_000f)
        }

        if (s.transparentBackground && !s.drawVirtualSkyGrid && !s.useArCoreCameraBackground) {
            GLES30.glClearColor(0f, 0f, 0f, 0f)
        } else {
            GLES30.glClearColor(0.035f, 0.055f, 0.10f, 1.0f)
        }
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        var arFrame: ArCoreFrameResult? = null
        hasValidDepthTexture = false

        if (s.useArCoreCameraBackground && arCoreManager != null) {
            if (!arCoreManager.isResumed() && cameraOesTextureId > 0) {
                arCoreManager.startOrResume(cameraOesTextureId)
            }
            arFrame = arCoreManager.updateFrame(
                nearClip = nearClip,
                farClip = farClip,
                sensorFallbackAzimuthDeg = s.fallbackAzimuthDeg,
                occlusionEnabled = s.occlusionEnabled,
                enableAutoGroundDetection = s.enableAutoGroundDetection,
                manualCameraHeightMeters = s.manualCameraHeightMeters
            )
            if (arFrame != null) {
                val now = System.currentTimeMillis()
                if (now - lastTelemetryPostMs >= 120L) {
                    lastTelemetryPostMs = now
                    onArCoreTelemetry?.invoke(arFrame)
                }

                // 1. Draw ARCore live camera OES background (with digital zoom UV crop)
                arFrame.backgroundTexCoords?.let { uvs ->
                    drawArCoreCameraBackground(uvs, s.digitalZoomRatio.coerceAtLeast(1.0f))
                }

                // 2. Upload 16-bit depth map texture for near/mid-field occlusion (up to 65m)
                if (s.occlusionEnabled && arFrame.depthBufferRg8 != null &&
                    arFrame.depthWidth > 0 && arFrame.depthHeight > 0
                ) {
                    uploadDepthTexture(arFrame.depthWidth, arFrame.depthHeight, arFrame.depthBufferRg8)
                    hasValidDepthTexture = true
                }
            }
        }

        // Compute Projection Matrix (ARCore intrinsics * digital zoom OR exact Camera2/StreetView FOVx/FOVy)
        val arProj = arFrame?.projectionMatrix
        if (s.useArCoreCameraBackground && arProj != null) {
            System.arraycopy(arProj, 0, projMatrix, 0, 16)
            val z = s.digitalZoomRatio.coerceAtLeast(1.0f)
            projMatrix[0] *= z
            projMatrix[5] *= z
        } else {
            GlUtils.perspectiveFromFovXY(
                outMatrix = projMatrix,
                fovXDeg = s.fovHorizontalDeg,
                fovYDeg = s.fovVerticalDeg,
                near = nearClip,
                far = farClip
            )
        }

        // 3. Far-field Occlusion: depth-only pre-pass for Geospatial StreetscapeGeometry (3D buildings & terrain)
        if (s.occlusionEnabled && arFrame != null && arFrame.streetscapeMeshes.isNotEmpty() &&
            arFrame.cameraViewMatrixVio != null
        ) {
            drawStreetscapeDepthPrePass(arFrame.streetscapeMeshes, arFrame.cameraViewMatrixVio, projMatrix)
        }

        // 4. Compute View Matrix in True-North EUS coordinates + Manual Azimuth Offset Fine-Tuning
        val camToEus = if (s.useArCoreCameraBackground && arFrame?.cameraToWorldEusMatrix != null) {
            arFrame.cameraToWorldEusMatrix
        } else {
            s.fallbackCameraToWorldEus
        }

        // View = transpose(R_camToEus) * RotateY(+manualAzimuthOffsetDeg)
        val rawView = FloatArray(16)
        Matrix.transposeM(rawView, 0, camToEus, 0)
        // Clear any stray translation column
        rawView[12] = 0f; rawView[13] = 0f; rawView[14] = 0f; rawView[15] = 1f

        val offsetRot = FloatArray(16)
        Matrix.setIdentityM(offsetRot, 0)
        // Positive manual offset shifts AR world clockwise (eastward) around +Y (Up)
        Matrix.rotateM(offsetRot, 0, -s.manualAzimuthOffsetDeg, 0f, 1f, 0f)
        Matrix.multiplyMM(viewMatrix, 0, rawView, 0, offsetRot, 0)

        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        // Resolve real ground plane vertical offset below camera lens (delta_h_ground):
        // - Camera AR with ARCore active -> ARCore plane/depth low-pass estimate (or manual fallback)
        // - Camera AR multi-lens/non-ARCore -> user manual eye-height setting
        // - Street View AR -> 0m
        val groundHeightOffsetMeters = when {
            !s.applyGroundPlaneOffset -> 0f
            s.useArCoreCameraBackground && arFrame != null -> arFrame.groundHeightMeters
            else -> CoordinateMath.quantizeCameraHeightMeters(s.manualCameraHeightMeters)
        }

        // 5. Render celestial sphere & real-ground anchored elements
        GLES30.glUseProgram(celestialProgram)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, vpMatrix, 0)
        GLES30.glUniform1f(uCelDepthDistOverride, 0f) // Use exact per-vertex distance length(aPosition)
        GLES30.glUniform1i(uCelOcclusionEnabled, if (s.occlusionEnabled && s.useArCoreCameraBackground) 1 else 0)
        GLES30.glUniform1i(uCelHasDepthTex, if (hasValidDepthTexture) 1 else 0)
        GLES30.glUniform2f(uCelViewportSize, viewportWidth.toFloat(), viewportHeight.toFloat())
        GLES30.glUniform1f(uCelZoomRatio, s.digitalZoomRatio.coerceAtLeast(1.0f))
        val uvArr = arFrame?.backgroundUvArray
        if (uvArr != null && uvArr.size >= 6) {
            GLES30.glUniform2f(uCelUvBottomLeft, uvArr[0], uvArr[1])
            GLES30.glUniform2f(uCelUvBottomRight, uvArr[2], uvArr[3])
            GLES30.glUniform2f(uCelUvTopLeft, uvArr[4], uvArr[5])
        } else {
            GLES30.glUniform2f(uCelUvBottomLeft, 0f, 1f)
            GLES30.glUniform2f(uCelUvBottomRight, 1f, 1f)
            GLES30.glUniform2f(uCelUvTopLeft, 0f, 0f)
        }
        GLES30.glUniform1f(uCelPointSize, 12f)

        if (hasValidDepthTexture) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTextureId)
            GLES30.glUniform1i(uCelDepthTex, 1)
        }

        // Optional virtual azimuth/elevation sky grid (used when Street View is unavailable)
        if (s.drawVirtualSkyGrid) {
            drawVirtualSkyGridScaled(sphereRadius)
        }

        // Real-ground anchored observer footpoint, concentric rings, base horizon ring & solar ground rays
        if (groundHeightOffsetMeters > 0.01f) {
            drawGroundedFootpointAndRings(sphereRadius, groundHeightOffsetMeters)
            if (sphereRadius <= 15f) {
                // Draw subtle translucent 3D dome hemisphere wireframe for indoor/close-range spatial clarity
                drawGroundedDomeWireframe(sphereRadius, groundHeightOffsetMeters)
            }
            s.dailySun?.let { daily ->
                drawGroundedSolarRays(daily, s.visibility, sphereRadius, groundHeightOffsetMeters)
            }
        }

        // Horizon ring (grounded at Y = -groundHeightOffsetMeters) + cardinal ticks + astronomical dip horizon
        drawHorizonAndTicks(sphereRadius, s.dailySun?.horizonDipDeg ?: 0.0, groundHeightOffsetMeters)

        // Summer & Winter Solstice dashed trajectories (centered at observer feet y = -groundHeightOffsetMeters)
        if (s.showSolstices && s.solsticePaths != null) {
            drawDashedPath(
                points = s.solsticePaths.summerSolsticePath,
                radius = sphereRadius,
                yOffset = -groundHeightOffsetMeters,
                showBelowHorizon = s.showBelowHorizon,
                r = 1.0f, g = 0.50f, b = 0.67f, a = 0.72f,
                lineWidth = 3.0f
            )
            drawDashedPath(
                points = s.solsticePaths.winterSolsticePath,
                radius = sphereRadius,
                yOffset = -groundHeightOffsetMeters,
                showBelowHorizon = s.showBelowHorizon,
                r = 0.31f, g = 0.76f, b = 0.97f, a = 0.72f,
                lineWidth = 3.0f
            )
        }

        val daily = s.dailySun
        if (daily != null) {
            // Below-horizon solar trajectory (if enabled)
            if (s.showBelowHorizon) {
                drawSolarTrajectory(
                    points = daily.pathPoints,
                    radius = sphereRadius,
                    yOffset = -groundHeightOffsetMeters,
                    aboveOnly = false,
                    belowOnly = true,
                    r = 0.42f, g = 0.52f, b = 0.90f, a = 0.58f,
                    lineWidth = 3.5f
                )
            }

            // Above-horizon solar trajectory (thick ribbon anchored to foot-centered celestial sphere)
            drawSolarTrajectoryRibbon(
                points = daily.pathPoints,
                radius = sphereRadius,
                yOffset = -groundHeightOffsetMeters,
                r = 1.0f, g = 0.76f, b = 0.22f, a = 0.88f
            )

            // Hourly node dots
            drawHourlyPoints(daily, sphereRadius, -groundHeightOffsetMeters, s.showBelowHorizon)

            // Sunrise horizon beacon
            if (s.visibility.showSunrise && daily.sunrise != null) {
                drawHorizonBeacon(
                    azimuthDeg = daily.sunrise.azimuthDeg,
                    altitudeDeg = -daily.horizonDipDeg,
                    radius = sphereRadius,
                    yOffset = -groundHeightOffsetMeters,
                    r = 1.0f, g = 0.60f, b = 0.0f
                )
            }

            // Sunset horizon beacon
            if (s.visibility.showSunset && daily.sunset != null) {
                drawHorizonBeacon(
                    azimuthDeg = daily.sunset.azimuthDeg,
                    altitudeDeg = -daily.horizonDipDeg,
                    radius = sphereRadius,
                    yOffset = -groundHeightOffsetMeters,
                    r = 1.0f, g = 0.34f, b = 0.13f
                )
            }

            // Selected-time Sun disk (angular diameter ~0.533 deg scaled proportionally to R)
            if (s.visibility.showCurrentSun) {
                val sun = daily.currentSun
                val visible = sun.apparentAltitudeDeg >= -0.833 - daily.horizonDipDeg || s.showBelowHorizon
                if (visible) {
                    val pos = CoordinateMath.celestialToEus(sun.azimuthDeg, sun.apparentAltitudeDeg, sphereRadius)
                    val trueDiskRadius = CoordinateMath.physicalRadiusForAngularDiameter(
                        sphereRadiusMeters = sphereRadius,
                        angularDiameterDeg = sun.angularRadiusDeg * 2.0
                    ).coerceAtLeast(if (sphereRadius <= 3f) sphereRadius * 0.032f else 0f)
                    drawSunAtRadius(
                        x = pos[0],
                        y = pos[1] - groundHeightOffsetMeters,
                        z = pos[2],
                        diskRadius = trueDiskRadius,
                        isAboveHorizon = sun.apparentAltitudeDeg >= 0.0
                    )
                }
            }
        }

        // 6. Project 2D crisp labels for Compose overlay Canvas
        val now = System.currentTimeMillis()
        if (now - lastLabelPostMs >= 32L) {
            lastLabelPostMs = now
            projectAndEmitLabels(s, sphereRadius, groundHeightOffsetMeters)
        }
    }

    private fun drawArCoreCameraBackground(uvBuffer: FloatBuffer, zoomRatio: Float) {
        if (cameraBgProgram == 0) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(cameraBgProgram)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraOesTextureId)
        GLES30.glUniform1i(uBgTexture, 0)
        GLES30.glUniform1f(uBgZoomScale, zoomRatio)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, bgQuadVerts)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 8, uvBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun uploadDepthTexture(width: Int, height: Int, data: ByteBuffer) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RG8,
            width,
            height,
            0,
            GLES30.GL_RG,
            GLES30.GL_UNSIGNED_BYTE,
            data
        )
    }

    private fun drawStreetscapeDepthPrePass(
        meshes: List<StreetscapeMeshData>,
        vioViewMatrix: FloatArray,
        projectionMatrix: FloatArray
    ) {
        GLES30.glUseProgram(depthOnlyProgram)
        GLES30.glColorMask(false, false, false, false)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)

        val mv = FloatArray(16)
        val mvp = FloatArray(16)
        for (mesh in meshes) {
            Matrix.multiplyMM(mv, 0, vioViewMatrix, 0, mesh.modelMatrix, 0)
            Matrix.multiplyMM(mvp, 0, projectionMatrix, 0, mv, 0)
            GLES30.glUniformMatrix4fv(uDepthMvp, 1, false, mvp, 0)

            mesh.vertices.position(0)
            mesh.indices.position(0)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, mesh.vertices)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_INT, mesh.indices)
            GLES30.glDisableVertexAttribArray(0)
        }

        GLES30.glColorMask(true, true, true, true)
    }

    private fun drawVirtualSkyGridScaled(radius: Float) {
        val model = FloatArray(16)
        val mvp = FloatArray(16)
        Matrix.setIdentityM(model, 0)
        Matrix.scaleM(model, 0, radius, radius, radius)
        Matrix.multiplyMM(mvp, 0, vpMatrix, 0, model, 0)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, mvp, 0)
        GLES30.glLineWidth(1.5f)
        drawPrimitives(virtualGridBuffer, virtualGridVertexCount, GLES30.GL_LINES, 0.30f, 0.50f, 0.78f, 0.36f)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, vpMatrix, 0)
    }

    /**
     * Draws observer footpoint crosshair and concentric reference rings directly on the real
     * ground plane Y = -groundHeightOffsetMeters so looking down shows the dome base flush on floor.
     */
    private fun drawGroundedFootpointAndRings(sphereRadius: Float, groundHeightOffsetMeters: Float) {
        val y = -groundHeightOffsetMeters

        // Footpoint crosshair directly below observer (0, -deltaH, 0), scaled cleanly for tiny rooms (R=0.5m)
        val arm = 0.45f.coerceAtMost(sphereRadius * 0.35f)
        val crossVerts = floatArrayOf(
            -arm, y, 0f, arm, y, 0f,
            0f, y, -arm, 0f, y, arm
        )
        GLES30.glLineWidth(2.6f)
        drawPrimitives(GlUtils.createFloatBuffer(crossVerts), 4, GLES30.GL_LINES, 0.45f, 0.85f, 1.0f, 0.85f)

        // Concentric ground compass rings around feet:
        // For small indoor spheres (R <= 10m), draw proportional rings (0.33R, 0.66R);
        // for large outdoor spheres, draw metric rings (0.35m, 1.5m, 4.0m, 10.0m).
        val ringRadii = if (sphereRadius <= 10f) {
            listOf(sphereRadius * 0.33f, sphereRadius * 0.66f).filter { it >= 0.12f }
        } else {
            listOf(0.35f, 1.5f, 4.0f, 10.0f).filter { it < sphereRadius * 0.92f }
        }
        val segs = 72
        for ((idx, r) in ringRadii.withIndex()) {
            val ringVerts = FloatArray(segs * 6)
            for (i in 0 until segs) {
                val p0 = CoordinateMath.groundPlaneToEus(i * 360.0 / segs, r, groundHeightOffsetMeters)
                val p1 = CoordinateMath.groundPlaneToEus((i + 1) * 360.0 / segs, r, groundHeightOffsetMeters)
                val base = i * 6
                ringVerts[base] = p0[0]; ringVerts[base + 1] = p0[1]; ringVerts[base + 2] = p0[2]
                ringVerts[base + 3] = p1[0]; ringVerts[base + 4] = p1[1]; ringVerts[base + 5] = p1[2]
            }
            val alpha = when (idx) {
                0 -> 0.72f
                1 -> 0.52f
                2 -> 0.40f
                else -> 0.30f
            }
            GLES30.glLineWidth(if (idx == 0) 2.2f else 1.7f)
            drawPrimitives(
                GlUtils.createFloatBuffer(ringVerts),
                segs * 2,
                GLES30.GL_LINES,
                0.35f, 0.78f, 0.98f, alpha
            )
        }

        // Cardinal N/E/S/W ticks on the inner floor ring (North highlighted red)
        val compassR = if (sphereRadius <= 10f) sphereRadius * 0.85f else 1.5f
        val nStart = CoordinateMath.groundPlaneToEus(0.0, compassR * 0.72f, groundHeightOffsetMeters)
        val nEnd = CoordinateMath.groundPlaneToEus(0.0, compassR * 1.15f, groundHeightOffsetMeters)
        GLES30.glLineWidth(3.5f)
        drawPrimitives(
            GlUtils.createFloatBuffer(floatArrayOf(nStart[0], nStart[1], nStart[2], nEnd[0], nEnd[1], nEnd[2])),
            2,
            GLES30.GL_LINES,
            1.0f, 0.32f, 0.32f, 0.90f
        )

        val eswTicks = ArrayList<Float>()
        for (az in listOf(90.0, 180.0, 270.0)) {
            val sPt = CoordinateMath.groundPlaneToEus(az, compassR * 0.78f, groundHeightOffsetMeters)
            val ePt = CoordinateMath.groundPlaneToEus(az, compassR * 1.12f, groundHeightOffsetMeters)
            eswTicks.add(sPt[0]); eswTicks.add(sPt[1]); eswTicks.add(sPt[2])
            eswTicks.add(ePt[0]); eswTicks.add(ePt[1]); eswTicks.add(ePt[2])
        }
        GLES30.glLineWidth(2.4f)
        drawPrimitives(
            GlUtils.createFloatBuffer(eswTicks.toFloatArray()),
            eswTicks.size / 3,
            GLES30.GL_LINES,
            0.80f, 0.90f, 1.0f, 0.72f
        )
    }

    /**
     * Draws a subtle translucent upper-hemisphere wireframe anchored on Y = -groundHeightOffsetMeters
     * when sphereRadius <= 15m (indoor miniature dome testing), giving immediate 3D scale on the room floor.
     */
    private fun drawGroundedDomeWireframe(sphereRadius: Float, groundHeightOffsetMeters: Float) {
        val yOff = -groundHeightOffsetMeters
        val lines = ArrayList<Float>()
        val ringSegs = 60
        for (alt in listOf(30.0, 60.0)) {
            for (i in 0 until ringSegs) {
                val p0 = CoordinateMath.celestialToEus(i * 360.0 / ringSegs, alt, sphereRadius)
                val p1 = CoordinateMath.celestialToEus((i + 1) * 360.0 / ringSegs, alt, sphereRadius)
                lines.add(p0[0]); lines.add(p0[1] + yOff); lines.add(p0[2])
                lines.add(p1[0]); lines.add(p1[1] + yOff); lines.add(p1[2])
            }
        }
        for (az in 0 until 360 step 45) {
            for (alt in 0 until 90 step 10) {
                val p0 = CoordinateMath.celestialToEus(az.toDouble(), alt.toDouble(), sphereRadius)
                val p1 = CoordinateMath.celestialToEus(az.toDouble(), (alt + 10).toDouble(), sphereRadius)
                lines.add(p0[0]); lines.add(p0[1] + yOff); lines.add(p0[2])
                lines.add(p1[0]); lines.add(p1[1] + yOff); lines.add(p1[2])
            }
        }
        GLES30.glLineWidth(1.4f)
        drawPrimitives(
            GlUtils.createFloatBuffer(lines.toFloatArray()),
            lines.size / 3,
            GLES30.GL_LINES,
            0.35f, 0.65f, 0.92f, 0.30f
        )
    }

    /**
     * Draws Sunrise, Current Sun, and Sunset radial ground projection rays along Y = -groundHeightOffsetMeters
     * from the observer's feet out to sphereRadius.
     */
    private fun drawGroundedSolarRays(
        daily: DailySunData,
        visibility: CardVisibility,
        sphereRadius: Float,
        groundHeightOffsetMeters: Float
    ) {
        val y = -groundHeightOffsetMeters

        fun drawGroundRay(azimuthDeg: Double, r: Float, g: Float, b: Float, a: Float, width: Float) {
            // Subdivide ray into segments so per-vertex depth testing works cleanly from 0.2m out to R
            val stops = listOf(0.25f, 0.5f, 1.5f, 4.0f, 10.0f, 30.0f, 100.0f, 500.0f, sphereRadius)
                .filter { it <= sphereRadius }
                .let { if (it.isEmpty() || it.last() < sphereRadius) it + sphereRadius else it }
                .distinct()
            val verts = ArrayList<Float>()
            var prev = floatArrayOf(0f, y, 0f)
            for (dist in stops) {
                val next = CoordinateMath.groundPlaneToEus(azimuthDeg, dist, groundHeightOffsetMeters)
                verts.add(prev[0]); verts.add(prev[1]); verts.add(prev[2])
                verts.add(next[0]); verts.add(next[1]); verts.add(next[2])
                prev = next
            }
            if (verts.isEmpty()) return
            GLES30.glLineWidth(width)
            drawPrimitives(GlUtils.createFloatBuffer(verts.toFloatArray()), verts.size / 3, GLES30.GL_LINES, r, g, b, a)
        }

        if (visibility.showSunrise && daily.sunrise != null) {
            drawGroundRay(daily.sunrise.azimuthDeg, 1.0f, 0.60f, 0.0f, 0.72f, 3.0f)
        }
        if (visibility.showCurrentSun) {
            drawGroundRay(daily.currentSun.azimuthDeg, 1.0f, 0.85f, 0.32f, 0.82f, 3.6f)
        }
        if (visibility.showSunset && daily.sunset != null) {
            drawGroundRay(daily.sunset.azimuthDeg, 1.0f, 0.34f, 0.13f, 0.72f, 3.0f)
        }
    }

    private fun drawHorizonAndTicks(
        radius: Float,
        horizonDipDeg: Double,
        groundHeightOffsetMeters: Float
    ) {
        val segs = 144
        // Grounded base horizon circle on Y = -groundHeightOffsetMeters at radius R
        val horizonVerts = FloatArray(segs * 6)
        for (i in 0 until segs) {
            val a0 = i * 360.0 / segs
            val a1 = (i + 1) * 360.0 / segs
            val p0 = CoordinateMath.groundPlaneToEus(a0, radius, groundHeightOffsetMeters)
            val p1 = CoordinateMath.groundPlaneToEus(a1, radius, groundHeightOffsetMeters)
            val base = i * 6
            horizonVerts[base] = p0[0]; horizonVerts[base + 1] = p0[1]; horizonVerts[base + 2] = p0[2]
            horizonVerts[base + 3] = p1[0]; horizonVerts[base + 4] = p1[1]; horizonVerts[base + 5] = p1[2]
        }
        GLES30.glLineWidth(2.6f)
        drawPrimitives(GlUtils.createFloatBuffer(horizonVerts), segs * 2, GLES30.GL_LINES, 0.31f, 0.76f, 0.97f, 0.78f)

        // Optional depressed dip horizon line when at mountain/observation-deck elevation (camera-centered true angle)
        if (horizonDipDeg > 0.15) {
            val dipVerts = ArrayList<Float>()
            for (i in 0 until segs step 2) {
                val p0 = CoordinateMath.celestialToEus(i * 360.0 / segs, -horizonDipDeg, radius)
                val p1 = CoordinateMath.celestialToEus((i + 1) * 360.0 / segs, -horizonDipDeg, radius)
                dipVerts.add(p0[0]); dipVerts.add(p0[1]); dipVerts.add(p0[2])
                dipVerts.add(p1[0]); dipVerts.add(p1[1]); dipVerts.add(p1[2])
            }
            GLES30.glLineWidth(1.8f)
            drawPrimitives(
                GlUtils.createFloatBuffer(dipVerts.toFloatArray()),
                dipVerts.size / 3,
                GLES30.GL_LINES,
                0.31f, 0.85f, 0.80f, 0.55f
            )
        }

        // Azimuth vertical ticks every 15 degrees anchored on grounded horizon ring
        val tickVerts = ArrayList<Float>()
        for (az in 0 until 360 step 15) {
            val halfAlt = if (az % 90 == 0) 2.2 else if (az % 45 == 0) 1.4 else 0.8
            val lo = CoordinateMath.celestialToEus(az.toDouble(), -halfAlt, radius)
            val hi = CoordinateMath.celestialToEus(az.toDouble(), +halfAlt, radius)
            tickVerts.add(lo[0]); tickVerts.add(lo[1] - groundHeightOffsetMeters); tickVerts.add(lo[2])
            tickVerts.add(hi[0]); tickVerts.add(hi[1] - groundHeightOffsetMeters); tickVerts.add(hi[2])
        }
        GLES30.glLineWidth(2.4f)
        drawPrimitives(
            GlUtils.createFloatBuffer(tickVerts.toFloatArray()),
            tickVerts.size / 3,
            GLES30.GL_LINES,
            0.85f, 0.92f, 1.0f, 0.75f
        )
    }

    /**
     * Draws the daylight solar path as a distance-scaled 3D ribbon with constant angular thickness
     * (~0.36 deg) so it renders crisply and scales consistently at any sphere radius R (10m..50km).
     */
    private fun drawSolarTrajectoryRibbon(
        points: List<com.sunlocator.ar.domain.model.SunPosition>,
        radius: Float,
        yOffset: Float,
        r: Float,
        g: Float,
        b: Float,
        a: Float
    ) {
        if (points.size < 2) return
        val halfWidth = CoordinateMath.physicalRadiusForAngularDiameter(radius, 0.36)
            .coerceAtLeast(if (radius <= 5f) radius * 0.008f else 0f)
        val tris = ArrayList<Float>()

        for (i in 0 until points.size - 1) {
            val p0 = points[i]
            val p1 = points[i + 1]
            if (p0.apparentAltitudeDeg < -1.2 && p1.apparentAltitudeDeg < -1.2) continue

            val v0 = CoordinateMath.celestialToEus(p0.azimuthDeg, p0.apparentAltitudeDeg, radius)
            val v1 = CoordinateMath.celestialToEus(p1.azimuthDeg, p1.apparentAltitudeDeg, radius)

            // Tangent T = v1 - v0; radial normal N = v0 (pointing outward from sphere center); binormal B = T x N
            val tx = v1[0] - v0[0]; val ty = v1[1] - v0[1]; val tz = v1[2] - v0[2]
            val bx = ty * v0[2] - tz * v0[1]
            val by = tz * v0[0] - tx * v0[2]
            val bz = tx * v0[1] - ty * v0[0]
            val bLen = kotlin.math.sqrt(bx * bx + by * by + bz * bz)
            if (bLen < 1e-6f) continue
            val sx = (bx / bLen) * halfWidth
            val sy = (by / bLen) * halfWidth
            val sz = (bz / bLen) * halfWidth

            val a0x = v0[0] - sx; val a0y = v0[1] + yOffset - sy; val a0z = v0[2] - sz
            val b0x = v0[0] + sx; val b0y = v0[1] + yOffset + sy; val b0z = v0[2] + sz
            val a1x = v1[0] - sx; val a1y = v1[1] + yOffset - sy; val a1z = v1[2] - sz
            val b1x = v1[0] + sx; val b1y = v1[1] + yOffset + sy; val b1z = v1[2] + sz

            tris.add(a0x); tris.add(a0y); tris.add(a0z)
            tris.add(b0x); tris.add(b0y); tris.add(b0z)
            tris.add(b1x); tris.add(b1y); tris.add(b1z)

            tris.add(a0x); tris.add(a0y); tris.add(a0z)
            tris.add(b1x); tris.add(b1y); tris.add(b1z)
            tris.add(a1x); tris.add(a1y); tris.add(a1z)
        }
        if (tris.isEmpty()) return
        drawPrimitives(GlUtils.createFloatBuffer(tris.toFloatArray()), tris.size / 3, GLES30.GL_TRIANGLES, r, g, b, a)
    }

    private fun drawSolarTrajectory(
        points: List<com.sunlocator.ar.domain.model.SunPosition>,
        radius: Float,
        yOffset: Float,
        aboveOnly: Boolean,
        belowOnly: Boolean,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
        lineWidth: Float
    ) {
        if (points.size < 2) return
        val segs = ArrayList<Float>()
        for (i in 0 until points.size - 1) {
            val p0 = points[i]
            val p1 = points[i + 1]
            if (aboveOnly && p0.apparentAltitudeDeg < -1.0 && p1.apparentAltitudeDeg < -1.0) continue
            if (belowOnly && p0.apparentAltitudeDeg > 0.0 && p1.apparentAltitudeDeg > 0.0) continue
            val v0 = CoordinateMath.celestialToEus(p0.azimuthDeg, p0.apparentAltitudeDeg, radius)
            val v1 = CoordinateMath.celestialToEus(p1.azimuthDeg, p1.apparentAltitudeDeg, radius)
            segs.add(v0[0]); segs.add(v0[1] + yOffset); segs.add(v0[2])
            segs.add(v1[0]); segs.add(v1[1] + yOffset); segs.add(v1[2])
        }
        if (segs.isEmpty()) return
        GLES30.glLineWidth(lineWidth)
        drawPrimitives(GlUtils.createFloatBuffer(segs.toFloatArray()), segs.size / 3, GLES30.GL_LINES, r, g, b, a)
    }

    private fun drawDashedPath(
        points: List<com.sunlocator.ar.domain.model.SunPosition>,
        radius: Float,
        yOffset: Float,
        showBelowHorizon: Boolean,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
        lineWidth: Float
    ) {
        if (points.size < 2) return
        val segs = ArrayList<Float>()
        for (i in 0 until points.size - 1 step 2) {
            val p0 = points[i]
            val p1 = points[i + 1]
            if (!showBelowHorizon && p0.apparentAltitudeDeg < -0.8 && p1.apparentAltitudeDeg < -0.8) continue
            val v0 = CoordinateMath.celestialToEus(p0.azimuthDeg, p0.apparentAltitudeDeg, radius)
            val v1 = CoordinateMath.celestialToEus(p1.azimuthDeg, p1.apparentAltitudeDeg, radius)
            segs.add(v0[0]); segs.add(v0[1] + yOffset); segs.add(v0[2])
            segs.add(v1[0]); segs.add(v1[1] + yOffset); segs.add(v1[2])
        }
        if (segs.isEmpty()) return
        GLES30.glLineWidth(lineWidth)
        drawPrimitives(GlUtils.createFloatBuffer(segs.toFloatArray()), segs.size / 3, GLES30.GL_LINES, r, g, b, a)
    }

    private fun drawHourlyPoints(daily: DailySunData, radius: Float, yOffset: Float, showBelowHorizon: Boolean) {
        val pts = ArrayList<Float>()
        for (h in daily.hourlyMarkers) {
            if (!showBelowHorizon && h.apparentAltitudeDeg < -0.8) continue
            val v = CoordinateMath.celestialToEus(h.azimuthDeg, h.apparentAltitudeDeg, radius)
            pts.add(v[0]); pts.add(v[1] + yOffset); pts.add(v[2])
        }
        if (pts.isEmpty()) return
        GLES30.glUniform1f(uCelPointSize, 13f)
        drawPrimitives(GlUtils.createFloatBuffer(pts.toFloatArray()), pts.size / 3, GLES30.GL_POINTS, 1.0f, 0.96f, 0.80f, 0.96f)
    }

    private fun drawHorizonBeacon(
        azimuthDeg: Double,
        altitudeDeg: Double,
        radius: Float,
        yOffset: Float,
        r: Float,
        g: Float,
        b: Float
    ) {
        val base = CoordinateMath.celestialToEus(azimuthDeg, altitudeDeg - 1.5, radius)
        val top = CoordinateMath.celestialToEus(azimuthDeg, altitudeDeg + 4.0, radius)
        GLES30.glLineWidth(4.5f)
        drawPrimitives(
            GlUtils.createFloatBuffer(
                floatArrayOf(
                    base[0], base[1] + yOffset, base[2],
                    top[0], top[1] + yOffset, top[2]
                )
            ),
            2,
            GLES30.GL_LINES,
            r, g, b, 0.96f
        )

        val dot = CoordinateMath.celestialToEus(azimuthDeg, altitudeDeg, radius)
        val dotY = dot[1] + yOffset
        val dotDist = kotlin.math.sqrt(dot[0] * dot[0] + dotY * dotY + dot[2] * dot[2])
        val beaconRadius = CoordinateMath.physicalRadiusForAngularDiameter(radius, 0.70)
            .coerceAtLeast(if (radius <= 5f) radius * 0.015f else 0f)
        val model = FloatArray(16)
        val mvp = FloatArray(16)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, dot[0], dotY, dot[2])
        Matrix.scaleM(model, 0, beaconRadius, beaconRadius, beaconRadius)
        Matrix.multiplyMM(mvp, 0, vpMatrix, 0, model, 0)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, mvp, 0)
        GLES30.glUniform1f(uCelDepthDistOverride, dotDist)
        drawPrimitives(unitSphereBuffer, unitSphereVertexCount, GLES30.GL_TRIANGLES, r, g, b, 0.95f)
        GLES30.glUniform1f(uCelDepthDistOverride, 0f)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, vpMatrix, 0)
    }

    private fun drawSunAtRadius(
        x: Float,
        y: Float,
        z: Float,
        diskRadius: Float,
        isAboveHorizon: Boolean
    ) {
        val sunDist = kotlin.math.sqrt(x * x + y * y + z * z)
        val model = FloatArray(16)
        val mvp = FloatArray(16)

        // Outer soft corona (2.4x actual angular diameter for visibility)
        val haloRadius = diskRadius * 2.4f
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, x, y, z)
        Matrix.scaleM(model, 0, haloRadius, haloRadius, haloRadius)
        Matrix.multiplyMM(mvp, 0, vpMatrix, 0, model, 0)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, mvp, 0)
        GLES30.glUniform1f(uCelDepthDistOverride, sunDist)
        GLES30.glDepthMask(false)
        if (isAboveHorizon) {
            drawPrimitives(unitSphereBuffer, unitSphereVertexCount, GLES30.GL_TRIANGLES, 1.0f, 0.72f, 0.12f, 0.35f)
        } else {
            drawPrimitives(unitSphereBuffer, unitSphereVertexCount, GLES30.GL_TRIANGLES, 0.48f, 0.58f, 1.0f, 0.30f)
        }

        // Physically exact solar angular diameter disk (~0.533 deg)
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, x, y, z)
        Matrix.scaleM(model, 0, diskRadius, diskRadius, diskRadius)
        Matrix.multiplyMM(mvp, 0, vpMatrix, 0, model, 0)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, mvp, 0)
        GLES30.glDepthMask(true)
        if (isAboveHorizon) {
            drawPrimitives(unitSphereBuffer, unitSphereVertexCount, GLES30.GL_TRIANGLES, 1.0f, 0.95f, 0.45f, 1.0f)
        } else {
            drawPrimitives(unitSphereBuffer, unitSphereVertexCount, GLES30.GL_TRIANGLES, 0.65f, 0.75f, 1.0f, 0.92f)
        }

        GLES30.glUniform1f(uCelDepthDistOverride, 0f)
        GLES30.glUniformMatrix4fv(uCelMvp, 1, false, vpMatrix, 0)
    }

    private fun projectAndEmitLabels(
        s: ArRenderState,
        radius: Float,
        groundHeightOffsetMeters: Float
    ) {
        val cardinals = ArrayList<ScreenLabel>()
        val cardinalDefs = listOf(
            Triple("N (0°)", 0.0, 0xFFFF5252L),
            Triple("NE", 45.0, 0xFF90CAF9L),
            Triple("E (90°)", 90.0, 0xFFE3F2FDL),
            Triple("SE", 135.0, 0xFF90CAF9L),
            Triple("S (180°)", 180.0, 0xFFE3F2FDL),
            Triple("SW", 225.0, 0xFF90CAF9L),
            Triple("W (270°)", 270.0, 0xFFE3F2FDL),
            Triple("NW", 315.0, 0xFF90CAF9L)
        )
        for ((text, az, color) in cardinalDefs) {
            val v = CoordinateMath.celestialToEus(az, -3.0, radius)
            val p = GlUtils.projectWorldToScreen(
                v[0],
                v[1] - groundHeightOffsetMeters,
                v[2],
                vpMatrix,
                viewportWidth,
                viewportHeight
            )
            if (p.visible) {
                cardinals.add(
                    ScreenLabel(
                        text = text,
                        x = p.x,
                        y = p.y,
                        colorArgb = color,
                        isBold = text.contains("("),
                        fontSizeSp = if (text.contains("(")) 13f else 11f
                    )
                )
            }
        }

        val hours = ArrayList<ScreenLabel>()
        val events = ArrayList<ScreenLabel>()
        var sunLabel: ScreenLabel? = null

        val daily = s.dailySun
        val yOff = -groundHeightOffsetMeters
        if (daily != null) {
            daily.hourlyMarkers.forEachIndexed { hour, pos ->
                if (!s.showBelowHorizon && pos.apparentAltitudeDeg < -0.8) return@forEachIndexed
                val v = CoordinateMath.celestialToEus(pos.azimuthDeg, pos.apparentAltitudeDeg + 2.2, radius)
                val p = GlUtils.projectWorldToScreen(v[0], v[1] + yOff, v[2], vpMatrix, viewportWidth, viewportHeight)
                if (p.visible) {
                    hours.add(
                        ScreenLabel(
                            text = "${hour}:00",
                            x = p.x,
                            y = p.y,
                            colorArgb = if (pos.apparentAltitudeDeg >= 0.0) 0xFFFFF3C4L else 0xFF9FA8DAL,
                            isBold = hour == 12,
                            fontSizeSp = 11.5f
                        )
                    )
                }
            }

            if (s.visibility.showSunrise && daily.sunrise != null) {
                val timeStr = daily.sunrise.instant.atZone(daily.zoneId).toLocalTime()
                    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                val v = CoordinateMath.celestialToEus(daily.sunrise.azimuthDeg, 5.2 - daily.horizonDipDeg, radius)
                val p = GlUtils.projectWorldToScreen(v[0], v[1] + yOff, v[2], vpMatrix, viewportWidth, viewportHeight)
                if (p.visible) {
                    events.add(ScreenLabel("日の出 $timeStr", p.x, p.y, 0xFFFFB74DL, isBold = true, fontSizeSp = 12.5f))
                }
            }

            if (s.visibility.showSunset && daily.sunset != null) {
                val timeStr = daily.sunset.instant.atZone(daily.zoneId).toLocalTime()
                    .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                val v = CoordinateMath.celestialToEus(daily.sunset.azimuthDeg, 5.2 - daily.horizonDipDeg, radius)
                val p = GlUtils.projectWorldToScreen(v[0], v[1] + yOff, v[2], vpMatrix, viewportWidth, viewportHeight)
                if (p.visible) {
                    events.add(ScreenLabel("日の入り $timeStr", p.x, p.y, 0xFFFF7043L, isBold = true, fontSizeSp = 12.5f))
                }
            }

            if (s.visibility.showCurrentSun) {
                val sun = daily.currentSun
                if (sun.apparentAltitudeDeg >= -0.833 - daily.horizonDipDeg || s.showBelowHorizon) {
                    val v = CoordinateMath.celestialToEus(sun.azimuthDeg, sun.apparentAltitudeDeg + 2.8, radius)
                    val p = GlUtils.projectWorldToScreen(v[0], v[1] + yOff, v[2], vpMatrix, viewportWidth, viewportHeight)
                    if (p.visible) {
                        sunLabel = ScreenLabel(
                            text = String.format(
                                java.util.Locale.US,
                                "太陽 %.1f° / %+.1f°",
                                sun.azimuthDeg,
                                sun.apparentAltitudeDeg
                            ),
                            x = p.x,
                            y = p.y,
                            colorArgb = 0xFFFFE082L,
                            isBold = true,
                            fontSizeSp = 12f
                        )
                    }
                }
            }
        }

        onLabelsProjected(
            ArOverlayLabels(
                cardinalLabels = cardinals,
                hourLabels = hours,
                eventLabels = events,
                sunLabel = sunLabel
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
        GLES30.glUniform4f(uCelColor, r, g, b, a)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, buffer)
        GLES30.glDrawArrays(mode, 0, vertexCount)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun buildUnitSphere() {
        val verts = ArrayList<Float>()
        val latBands = 14
        val lonBands = 20
        for (lat in 0 until latBands) {
            val t0 = Math.PI * lat / latBands - Math.PI / 2.0
            val t1 = Math.PI * (lat + 1) / latBands - Math.PI / 2.0
            for (lon in 0 until lonBands) {
                val p0 = 2.0 * Math.PI * lon / lonBands
                val p1 = 2.0 * Math.PI * (lon + 1) / lonBands
                val a = spherePt(t0, p0)
                val b = spherePt(t1, p0)
                val c = spherePt(t1, p1)
                val d = spherePt(t0, p1)
                verts.addAll(a); verts.addAll(b); verts.addAll(c)
                verts.addAll(a); verts.addAll(c); verts.addAll(d)
            }
        }
        unitSphereBuffer = GlUtils.createFloatBuffer(verts.toFloatArray())
        unitSphereVertexCount = verts.size / 3
    }

    private fun spherePt(t: Double, p: Double): List<Float> {
        val ct = cos(t)
        return listOf((ct * cos(p)).toFloat(), sin(t).toFloat(), (ct * sin(p)).toFloat())
    }

    private fun buildVirtualSkyGrid() {
        val lines = ArrayList<Float>()
        // Altitude rings every 15 deg from -30 to +75
        val steps = 72
        for (alt in listOf(-30, -15, 15, 30, 45, 60, 75)) {
            for (i in 0 until steps) {
                val p0 = CoordinateMath.celestialToEus(i * 360.0 / steps, alt.toDouble(), 1f)
                val p1 = CoordinateMath.celestialToEus((i + 1) * 360.0 / steps, alt.toDouble(), 1f)
                lines.add(p0[0]); lines.add(p0[1]); lines.add(p0[2])
                lines.add(p1[0]); lines.add(p1[1]); lines.add(p1[2])
            }
        }
        // Azimuth meridians every 30 deg from -45 to +90
        for (az in 0 until 360 step 30) {
            for (alt in -45 until 90 step 5) {
                val p0 = CoordinateMath.celestialToEus(az.toDouble(), alt.toDouble(), 1f)
                val p1 = CoordinateMath.celestialToEus(az.toDouble(), (alt + 5).toDouble(), 1f)
                lines.add(p0[0]); lines.add(p0[1]); lines.add(p0[2])
                lines.add(p1[0]); lines.add(p1[1]); lines.add(p1[2])
            }
        }
        virtualGridBuffer = GlUtils.createFloatBuffer(lines.toFloatArray())
        virtualGridVertexCount = lines.size / 3
    }

    companion object {
        private val CELESTIAL_VS = """
            #version 300 es
            layout(location = 0) in vec3 aPosition;
            uniform mat4 uMvpMatrix;
            uniform float uPointSize;
            out float vFragDistanceMeters;
            void main() {
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
                gl_PointSize = uPointSize;
                vFragDistanceMeters = length(aPosition);
            }
        """.trimIndent()

        /**
         * Fragment shader with ARCore 16-bit Depth API occlusion comparison against
         * exact per-fragment metric distance (both grounded floor rays and celestial sphere R).
         */
        private val CELESTIAL_FS = """
            #version 300 es
            precision highp float;
            in float vFragDistanceMeters;
            uniform vec4 uColor;
            uniform float uDepthTestDistanceOverride;
            uniform int uOcclusionEnabled;
            uniform int uHasDepthTexture;
            uniform sampler2D uDepthTexture;
            uniform vec2 uViewportSize;
            uniform vec2 uUvBottomLeft;
            uniform vec2 uUvBottomRight;
            uniform vec2 uUvTopLeft;
            uniform float uZoomRatio;
            out vec4 fragColor;

            void main() {
                vec4 outCol = uColor;
                if (uOcclusionEnabled == 1 && uHasDepthTexture == 1) {
                    vec2 uv = gl_FragCoord.xy / max(uViewportSize, vec2(1.0));
                    vec2 rawDepthUv = uUvBottomLeft
                        + uv.x * (uUvBottomRight - uUvBottomLeft)
                        + uv.y * (uUvTopLeft - uUvBottomLeft);
                    vec2 depthUv = (rawDepthUv - vec2(0.5)) / max(uZoomRatio, 1.0) + vec2(0.5);
                    vec2 packedDepth = texture(uDepthTexture, clamp(depthUv, 0.0, 1.0)).rg;
                    float depthMm = packedDepth.r * 255.0 + packedDepth.g * 255.0 * 256.0;
                    float realDepthMeters = depthMm * 0.001;
                    float targetDist = (uDepthTestDistanceOverride > 0.0)
                        ? uDepthTestDistanceOverride
                        : vFragDistanceMeters;
                    // 15cm tolerance avoids z-clipping grounded rings against the floor's own depth pixels
                    float occLimit = max(0.08, targetDist - 0.15);
                    if (realDepthMeters > 0.08 && realDepthMeters < occLimit) {
                        float fadeSpan = min(1.5, occLimit * 0.25);
                        float edgeFade = smoothstep(occLimit - fadeSpan, occLimit, realDepthMeters);
                        outCol.a *= edgeFade;
                        if (outCol.a < 0.02) discard;
                    }
                }
                fragColor = outCol;
            }
        """.trimIndent()

        private val DEPTH_ONLY_VS = """
            #version 300 es
            layout(location = 0) in vec3 aPosition;
            uniform mat4 uMvpMatrix;
            void main() {
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
            }
        """.trimIndent()

        private val DEPTH_ONLY_FS = """
            #version 300 es
            precision mediump float;
            void main() {
                // Depth buffer write only (StreetscapeGeometry 3D buildings & terrain occlusion)
            }
        """.trimIndent()

        private val CAMERA_BG_VS = """
            #version 300 es
            layout(location = 0) in vec2 aPosition;
            layout(location = 1) in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """.trimIndent()

        private val CAMERA_BG_FS = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;
            in vec2 vTexCoord;
            uniform samplerExternalOES uCameraTexture;
            uniform float uZoomRatio;
            out vec4 fragColor;
            void main() {
                vec2 zoomedUv = (vTexCoord - vec2(0.5)) / max(uZoomRatio, 1.0) + vec2(0.5);
                fragColor = texture(uCameraTexture, clamp(zoomedUv, 0.0, 1.0));
            }
        """.trimIndent()

        private val CAMERA_BG_VS_FALLBACK = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """.trimIndent()

        private val CAMERA_BG_FS_FALLBACK = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uCameraTexture;
            uniform float uZoomRatio;
            void main() {
                vec2 zoomedUv = (vTexCoord - vec2(0.5)) / max(uZoomRatio, 1.0) + vec2(0.5);
                gl_FragColor = texture2D(uCameraTexture, clamp(zoomedUv, 0.0, 1.0));
            }
        """.trimIndent()
    }
}
