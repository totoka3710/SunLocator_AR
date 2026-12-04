package com.sunlocator.ar.ar

import android.app.Activity
import android.content.Context
import android.media.Image
import android.opengl.Matrix
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Earth
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.StreetscapeGeometry
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.astronomy.GroundHeightFilter
import com.sunlocator.ar.domain.model.ArTrackingSource
import com.sunlocator.ar.domain.model.GroundHeightSource
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.atan
import kotlin.math.hypot

data class StreetscapeMeshData(
    val modelMatrix: FloatArray,
    val vertices: FloatBuffer,
    val indices: IntBuffer,
    val indexCount: Int
)

data class ArCoreFrameResult(
    val trackingSource: ArTrackingSource,
    val cameraToWorldEusMatrix: FloatArray?,   // True-North EUS pose (null if not tracking yet)
    val projectionMatrix: FloatArray?,         // ARCore intrinsic projection (at 1x before digital zoom)
    val fovHorizontalDeg: Float,
    val fovVerticalDeg: Float,
    val yawAccuracyDeg: Double?,
    val horizontalAccuracyMeters: Double?,
    val hasDisplayGeometryChanged: Boolean,
    val backgroundTexCoords: FloatBuffer?,
    val backgroundUvArray: FloatArray?,        // [blX, blY, brX, brY, tlX, tlY, trX, trY]
    val depthWidth: Int,
    val depthHeight: Int,
    val depthBufferRg8: ByteBuffer?,           // 16-bit depth packed into RG8 bytes (mm)
    val streetscapeMeshes: List<StreetscapeMeshData>,
    val cameraViewMatrixVio: FloatArray?,      // ARCore VIO view matrix for rendering StreetscapeGeometry
    val geospatialHeadingOffsetDeg: Float?,    // Calibration bias for handing off to multi-lens mode
    val groundHeightMeters: Float,             // Resolved vertical distance camera -> real ground (m)
    val groundHeightSource: GroundHeightSource
)

/**
 * Manages ARCore Session lifecycle with:
 * - VIO (6DoF visual-inertial tracking)
 * - Geospatial API / VPS (Earth.cameraGeospatialPose -> EastUpSouthQuaternion & yaw accuracy)
 * - Depth API (16-bit depth image acquireDepthImage16Bits() up to 65m when combined with Geospatial Depth)
 * - Streetscape Geometry API (3D buildings & terrain meshes for far-distance occlusion)
 */
class ArCoreManager(private val context: Context) {

    private val sessionLock = Any()
    private var session: Session? = null
    @Volatile
    private var isSessionResumed: Boolean = false
    private var isDepthSupported = false
    private var isGeospatialSupported = false
    private var cameraTextureId: Int = -1
    private var viewportWidth = 1
    private var viewportHeight = 1
    private var displayRotation = 0

    // Pre-allocated NDC quad & transformed UV buffers for camera background rendering
    private val quadCoords = floatArrayOf(
        -1f, -1f,
        +1f, -1f,
        -1f, +1f,
        +1f, +1f
    )
    private val transformedUvCoords = FloatArray(8)
    private val uvBuffer: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(java.nio.ByteOrder.nativeOrder())
        .asFloatBuffer()

    // Locked VIO-to-TrueNorth yaw offset: once locked on startup (or upgraded once by high-accuracy VPS),
    // 1.0x ARCore mode tracks pure 6DoF Visual-Inertial Odometry with ZERO per-frame magnetometer wobble.
    private var lockedVioYawOffsetDeg: Float? = null
    private var hasLockedWithVps: Boolean = false
    private var lastGeospatialHeadingBiasDeg: Float? = null
    private val groundHeightFilter = GroundHeightFilter()

    fun isArCoreAvailableAndInstalled(): Boolean {
        return try {
            val availability = ArCoreApk.getInstance().checkAvailability(context)
            availability.isSupported && availability == ArCoreApk.Availability.SUPPORTED_INSTALLED
        } catch (_: Exception) {
            false
        }
    }

    fun requestInstallIfNeeded(activity: Activity): Boolean {
        return try {
            val status = ArCoreApk.getInstance().requestInstall(activity, false)
            status == ArCoreApk.InstallStatus.INSTALLED
        } catch (_: Exception) {
            false
        }
    }

    fun startOrResume(textureId: Int): Boolean = synchronized(sessionLock) {
        cameraTextureId = textureId
        return try {
            if (session == null) {
                val newSession = Session(context)
                val config = Config(newSession).apply {
                    focusMode = Config.FocusMode.AUTO
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    planeFindingMode = Config.PlaneFindingMode.HORIZONTAL

                    isDepthSupported = newSession.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
                    depthMode = if (isDepthSupported) {
                        Config.DepthMode.AUTOMATIC
                    } else {
                        Config.DepthMode.DISABLED
                    }

                    isGeospatialSupported = newSession.isGeospatialModeSupported(Config.GeospatialMode.ENABLED)
                    if (isGeospatialSupported) {
                        geospatialMode = Config.GeospatialMode.ENABLED
                        streetscapeGeometryMode = Config.StreetscapeGeometryMode.ENABLED
                    }
                }
                newSession.configure(config)
                session = newSession
            }
            if (cameraTextureId > 0) {
                session?.setCameraTextureName(cameraTextureId)
            }
            session?.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
            session?.resume()
            isSessionResumed = true
            true
        } catch (_: Exception) {
            isSessionResumed = false
            close()
            false
        }
    }

    fun onDisplayGeometryChanged(rotation: Int, width: Int, height: Int) = synchronized(sessionLock) {
        displayRotation = rotation
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        try {
            session?.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
        } catch (_: Exception) {
        }
    }

    fun pause() = synchronized(sessionLock) {
        isSessionResumed = false
        try {
            session?.pause()
        } catch (_: Exception) {
        }
    }

    fun close() = synchronized(sessionLock) {
        isSessionResumed = false
        try {
            session?.pause()
        } catch (_: Exception) {
        }
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        lockedVioYawOffsetDeg = null
        hasLockedWithVps = false
        groundHeightFilter.reset()
    }

    fun isResumed(): Boolean = isSessionResumed

    /**
     * Explicitly clears the VIO True-North lock so the next tracking frame re-samples
     * VPS / calibrated True North and re-locks spatial orientation.
     */
    fun relockOrientation() = synchronized(sessionLock) {
        lockedVioYawOffsetDeg = null
        hasLockedWithVps = false
    }

    fun resetGroundHeightEstimate() = synchronized(sessionLock) {
        groundHeightFilter.reset()
    }

    fun getLastGeospatialHeadingBiasDeg(): Float? = lastGeospatialHeadingBiasDeg

    /**
     * Updates the ARCore session for the current GL frame and extracts fused EUS pose,
     * dynamic camera intrinsics, 16-bit depth map, horizontal ground-plane height,
     * and StreetscapeGeometry meshes.
     */
    fun updateFrame(
        nearClip: Float,
        farClip: Float,
        sensorFallbackAzimuthDeg: Float,
        occlusionEnabled: Boolean,
        enableAutoGroundDetection: Boolean,
        manualCameraHeightMeters: Float
    ): ArCoreFrameResult? = synchronized(sessionLock) {
        if (!isSessionResumed) return null
        val activeSession = session ?: return null
        val frame: Frame = try {
            activeSession.update()
        } catch (_: Exception) {
            return null
        }

        val camera = frame.camera

        // Transform background OES texture UVs for current display orientation & aspect ratio
        val geomChanged = frame.hasDisplayGeometryChanged()
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
            quadCoords,
            Coordinates2d.TEXTURE_NORMALIZED,
            transformedUvCoords
        )
        uvBuffer.clear()
        uvBuffer.put(transformedUvCoords)
        uvBuffer.position(0)

        // Extract ARCore camera projection matrix & exact FOV
        val proj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, nearClip, farClip)
        val fovXDeg = Math.toDegrees(2.0 * atan(1.0 / proj[0].toDouble().coerceAtLeast(1e-4))).toFloat()
        val fovYDeg = Math.toDegrees(2.0 * atan(1.0 / proj[5].toDouble().coerceAtLeast(1e-4))).toFloat()

        // Extract VIO camera matrix (gravity-aligned +Y Up, rock-solid 6DoF visual-inertial tracking)
        val vioView = FloatArray(16)
        val vioCamToLocal = FloatArray(16)
        camera.getViewMatrix(vioView, 0)
        camera.displayOrientedPose.toMatrix(vioCamToLocal, 0)
        // Strip translation for pure orientation rotation matrix
        val vioRotOnly = vioCamToLocal.copyOf().apply {
            this[12] = 0f; this[13] = 0f; this[14] = 0f; this[15] = 1f
        }

        var trackingSource = ArTrackingSource.SENSOR_FUSION
        var camToEus: FloatArray? = null
        var yawAccuracyDeg: Double? = null
        var horizontalAccuracyMeters: Double? = null

        val earth: Earth? = try {
            activeSession.earth
        } catch (_: Exception) {
            null
        }
        var vpsAzimuthDeg: Float? = null
        if (earth != null && earth.trackingState == TrackingState.TRACKING) {
            val geoPose = earth.cameraGeospatialPose
            yawAccuracyDeg = geoPose.orientationYawAccuracy
            horizontalAccuracyMeters = geoPose.horizontalAccuracy
            val q = geoPose.eastUpSouthQuaternion
            val geoEusMat = CoordinateMath.quaternionToMatrix4x4(q[0], q[1], q[2], q[3])
            val (geoAz, _) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(geoEusMat)
            vpsAzimuthDeg = geoAz
            lastGeospatialHeadingBiasDeg =
                CoordinateMath.normalizeSigned180((geoAz - sensorFallbackAzimuthDeg).toDouble()).toFloat()
        }

        // VIO-first spatial lock:
        // Once VIO is tracking, lock the rigid VIO-to-TrueNorth yaw offset ONCE (bootstrapping from
        // Geospatial VPS if available, else calibrated True-North sensor). If high-precision VPS
        // (<= 6 deg) arrives later for the first time, upgrade the lock ONCE, then freeze completely
        // so ARCore 6DoF VIO keeps the sun & sky dome bolted solidly in space with zero compass wobble!
        if (camera.trackingState == TrackingState.TRACKING) {
            val (vioAz, _) = CoordinateMath.extractAzimuthAndPitchFromCameraEus(vioRotOnly)

            if (lockedVioYawOffsetDeg == null) {
                val initTargetAz = if (vpsAzimuthDeg != null && (yawAccuracyDeg ?: 99.0) <= 15.0) {
                    hasLockedWithVps = true
                    vpsAzimuthDeg
                } else {
                    hasLockedWithVps = false
                    sensorFallbackAzimuthDeg
                }
                lockedVioYawOffsetDeg = CoordinateMath.shortestAngleDeltaDeg(vioAz, initTargetAz)
            } else if (!hasLockedWithVps && vpsAzimuthDeg != null && (yawAccuracyDeg ?: 99.0) <= 6.0) {
                // One-time precision upgrade from sensor bootstrap to VPS True North
                lockedVioYawOffsetDeg = CoordinateMath.shortestAngleDeltaDeg(vioAz, vpsAzimuthDeg)
                hasLockedWithVps = true
            }

            val yawOffset = lockedVioYawOffsetDeg ?: 0f
            camToEus = CoordinateMath.rotateEusMatrixClockwiseYaw(vioRotOnly, yawOffset)
            trackingSource = if (hasLockedWithVps) {
                ArTrackingSource.GEOSPATIAL_VPS
            } else {
                ArTrackingSource.ARCORE_VIO
            }
        }

        // 3. Acquire 16-bit Depth Image (used for occlusion up to 65m and fallback ground height estimation)
        var depthW = 0
        var depthH = 0
        var depthBytes: ByteBuffer? = null
        var depthRowStride = 0
        if ((occlusionEnabled || enableAutoGroundDetection) &&
            isDepthSupported &&
            camera.trackingState == TrackingState.TRACKING
        ) {
            var depthImage: Image? = null
            try {
                depthImage = frame.acquireDepthImage16Bits()
                depthW = depthImage.width
                depthH = depthImage.height
                val plane = depthImage.planes[0]
                depthRowStride = plane.rowStride
                val src = plane.buffer
                val copy = ByteBuffer.allocateDirect(src.remaining()).order(java.nio.ByteOrder.nativeOrder())
                copy.put(src)
                copy.position(0)
                depthBytes = copy
            } catch (_: NotYetAvailableException) {
            } catch (_: Exception) {
            } finally {
                depthImage?.close()
            }
        }

        // 3b. Real Ground Height Estimation (Priority 1: ARCore Horizontal Planes, Priority 2: Depth samples)
        if (enableAutoGroundDetection && camera.trackingState == TrackingState.TRACKING) {
            val planeGroundDeltaH = estimateGroundHeightFromHorizontalPlanes(activeSession, camera)
            if (planeGroundDeltaH != null) {
                groundHeightFilter.updateFromPlane(planeGroundDeltaH)
            } else if (depthBytes != null && depthW > 0 && depthH > 0) {
                val depthGroundDeltaH = estimateGroundHeightFromDepth(
                    camera = camera,
                    depthBytes = depthBytes,
                    depthWidth = depthW,
                    depthHeight = depthH,
                    rowStride = depthRowStride
                )
                if (depthGroundDeltaH != null) {
                    groundHeightFilter.updateFromDepth(depthGroundDeltaH)
                }
                depthBytes.position(0)
            }
        }
        val resolvedGround = groundHeightFilter.resolve(
            enableAutoGroundDetection = enableAutoGroundDetection,
            manualFallbackHeightMeters = manualCameraHeightMeters,
            isArCoreActive = true
        )

        // 4. Acquire Geospatial Streetscape Geometry (3D buildings & terrain for far occlusion)
        val streetscapeMeshes = ArrayList<StreetscapeMeshData>()
        if (occlusionEnabled && isGeospatialSupported && camera.trackingState == TrackingState.TRACKING) {
            try {
                val trackables = activeSession.getAllTrackables(StreetscapeGeometry::class.java)
                for (geom in trackables) {
                    if (geom.trackingState != TrackingState.TRACKING) continue
                    val mesh = geom.mesh
                    val verts = mesh.vertexList
                    val idxs = mesh.indexList
                    if (verts.limit() < 9 || idxs.limit() < 3) continue
                    val modelMat = FloatArray(16)
                    geom.meshPose.toMatrix(modelMat, 0)
                    streetscapeMeshes.add(
                        StreetscapeMeshData(
                            modelMatrix = modelMat,
                            vertices = verts,
                            indices = idxs,
                            indexCount = idxs.limit()
                        )
                    )
                }
            } catch (_: Exception) {
            }
        }

        return ArCoreFrameResult(
            trackingSource = trackingSource,
            cameraToWorldEusMatrix = camToEus,
            projectionMatrix = proj,
            fovHorizontalDeg = fovXDeg,
            fovVerticalDeg = fovYDeg,
            yawAccuracyDeg = yawAccuracyDeg,
            horizontalAccuracyMeters = horizontalAccuracyMeters,
            hasDisplayGeometryChanged = geomChanged,
            backgroundTexCoords = uvBuffer,
            backgroundUvArray = transformedUvCoords.copyOf(),
            depthWidth = if (occlusionEnabled) depthW else 0,
            depthHeight = if (occlusionEnabled) depthH else 0,
            depthBufferRg8 = if (occlusionEnabled) depthBytes else null,
            streetscapeMeshes = streetscapeMeshes,
            cameraViewMatrixVio = vioView,
            geospatialHeadingOffsetDeg = lastGeospatialHeadingBiasDeg,
            groundHeightMeters = resolvedGround.heightMeters,
            groundHeightSource = resolvedGround.source
        )
    }

    /**
     * Finds the lowest plausible upward-facing horizontal plane below the camera
     * (floor/ground) and returns vertical distance cameraY - planeY in meters.
     */
    private fun estimateGroundHeightFromHorizontalPlanes(
        activeSession: Session,
        camera: com.google.ar.core.Camera
    ): Float? {
        return try {
            val camPose = camera.pose
            val camX = camPose.tx()
            val camY = camPose.ty()
            val camZ = camPose.tz()

            var bestLargeGroundDeltaH: Float? = null
            var bestAnyGroundDeltaH: Float? = null

            val planes = activeSession.getAllTrackables(Plane::class.java)
            for (plane in planes) {
                if (plane.trackingState != TrackingState.TRACKING) continue
                if (plane.subsumedBy != null) continue
                if (plane.type != Plane.Type.HORIZONTAL_UPWARD_FACING) continue

                val pPose = plane.centerPose
                val deltaH = camY - pPose.ty()
                if (deltaH !in GroundHeightFilter.MIN_VALID_PLANE_HEIGHT..GroundHeightFilter.MAX_VALID_PLANE_HEIGHT) {
                    continue
                }
                val horizDist = hypot((pPose.tx() - camX).toDouble(), (pPose.tz() - camZ).toDouble())
                if (horizDist > 12.0) continue

                // Prefer the lowest horizontal plane (largest deltaH) so tables/benches do not mask real ground
                val area = plane.extentX * plane.extentZ
                if (area >= 0.16f) {
                    if (bestLargeGroundDeltaH == null || deltaH > bestLargeGroundDeltaH) {
                        bestLargeGroundDeltaH = deltaH
                    }
                }
                if (bestAnyGroundDeltaH == null || deltaH > bestAnyGroundDeltaH) {
                    bestAnyGroundDeltaH = deltaH
                }
            }
            bestLargeGroundDeltaH ?: bestAnyGroundDeltaH
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Estimates vertical drop from camera to floor using downward-pointing 16-bit depth pixels
     * projected through ARCore camera intrinsics and gravity-aligned VIO pose.
     */
    private fun estimateGroundHeightFromDepth(
        camera: com.google.ar.core.Camera,
        depthBytes: ByteBuffer,
        depthWidth: Int,
        depthHeight: Int,
        rowStride: Int
    ): Float? {
        return try {
            val intrinsics = camera.imageIntrinsics
            val imgDims = intrinsics.imageDimensions
            if (imgDims[0] <= 0 || imgDims[1] <= 0) return null
            val fx = intrinsics.focalLength[0] * (depthWidth.toFloat() / imgDims[0].toFloat())
            val fy = intrinsics.focalLength[1] * (depthHeight.toFloat() / imgDims[1].toFloat())
            val cx = intrinsics.principalPoint[0] * (depthWidth.toFloat() / imgDims[0].toFloat())
            val cy = intrinsics.principalPoint[1] * (depthHeight.toFloat() / imgDims[1].toFloat())
            if (fx < 1f || fy < 1f) return null

            val camMat = FloatArray(16)
            camera.pose.toMatrix(camMat, 0)
            // World Y component of camera-space vector (xc, yc, zc) using column-major camMat:
            // worldY = camMat[1]*xc + camMat[5]*yc + camMat[9]*zc
            val r10 = camMat[1]
            val r11 = camMat[5]
            val r12 = camMat[9]

            val candidates = ArrayList<Float>(16)
            val cols = 5
            val rows = 5
            for (r in 0 until rows) {
                val py = ((r + 0.5f) / rows * depthHeight).toInt().coerceIn(0, depthHeight - 1)
                for (c in 0 until cols) {
                    val px = ((c + 0.5f) / cols * depthWidth).toInt().coerceIn(0, depthWidth - 1)
                    val offset = py * rowStride + px * 2
                    if (offset + 1 >= depthBytes.limit()) continue
                    val lo = depthBytes.get(offset).toInt() and 0xFF
                    val hi = depthBytes.get(offset + 1).toInt() and 0xFF
                    val depthMm = lo or (hi shl 8)
                    val depthM = depthMm * 0.001f
                    if (depthM < 0.5f || depthM > 8.0f) continue

                    val xc = (px - cx) / fx * depthM
                    val yc = -(py - cy) / fy * depthM
                    val zc = -depthM

                    val worldDeltaY = r10 * xc + r11 * yc + r12 * zc
                    val rayDownCos = -worldDeltaY / depthM
                    // Only consider pixels pointing meaningfully downward toward ground (> ~20 deg below horizontal)
                    if (rayDownCos > 0.34f) {
                        val deltaH = -worldDeltaY
                        if (deltaH in GroundHeightFilter.MIN_VALID_DEPTH_HEIGHT..GroundHeightFilter.MAX_VALID_DEPTH_HEIGHT) {
                            candidates.add(deltaH)
                        }
                    }
                }
            }
            if (candidates.size < 4) return null
            candidates.sort()
            // Use 75th percentile (deeper/lower downward hits) to bias toward ground over mid-height objects
            candidates[(candidates.size * 3) / 4]
        } catch (_: Exception) {
            null
        }
    }
}
