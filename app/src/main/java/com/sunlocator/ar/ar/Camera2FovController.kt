package com.sunlocator.ar.ar

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.util.Range
import android.util.SizeF
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlin.math.atan
import kotlin.math.max

data class DynamicFovSnapshot(
    val fovHorizontalDeg: Float = 56f,
    val fovVerticalDeg: Float = 74f,
    val zoomRatio: Float = 1.0f,
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 5.0f,
    val activeLensLabel: String = "1.0x 広角",
    val activePhysicalId: String? = null,
    val focalLengthMm: Float = 4.5f
)

data class DeviceZoomCapabilities(
    val minZoomRatio: Float = 1.0f,
    val maxZoomRatio: Float = 5.0f,
    val supportsUltraWide: Boolean = false
)

/**
 * Controls CameraX + Camera2 Interop for full multi-camera (ultra-wide / wide / telephoto)
 * pinch-to-zoom and per-frame dynamic FOVx / FOVy synchronization per spec sections 2.3 & 3.2.
 *
 * Reads active physical camera SENSOR_INFO_PHYSICAL_SIZE, LENS_FOCAL_LENGTH, and CONTROL_ZOOM_RATIO
 * (and SCALER_CROP_REGION) every frame to eliminate AR projection drift at any zoom factor.
 */
class Camera2FovController(private val context: Context) {

    private val cameraManager =
        context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null

    @Volatile
    private var viewportWidth: Int = 1080

    @Volatile
    private var viewportHeight: Int = 1920

    @Volatile
    private var logicalCameraId: String? = null

    @Volatile
    private var baseWideFocalLengthMm: Float = 4.5f

    @Volatile
    private var baseWideSensorWidthMm: Float = 6.4f

    @Volatile
    private var minZoomRatio: Float = 1.0f

    @Volatile
    private var maxZoomRatio: Float = 5.0f

    private val characteristicsCache = HashMap<String, CameraCharacteristics>()

    fun queryRearZoomCapabilities(): DeviceZoomCapabilities {
        return try {
            val rearIds = cameraManager.cameraIdList.filter { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
            if (rearIds.isEmpty()) return DeviceZoomCapabilities()

            // Prefer logical multi-camera (widest zoom range, supporting ultra-wide < 1.0x)
            var bestMin = 1.0f
            var bestMax = 1.0f
            var foundAny = false

            for (id in rearIds) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val range: Range<Float>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                } else {
                    null
                }
                val minZ = (range?.lower ?: 1.0f).coerceAtLeast(0.1f)
                val maxZ = (range?.upper
                    ?: chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)
                    ?: 4.0f).coerceAtLeast(1.0f)

                if (!foundAny || minZ < bestMin || (minZ == bestMin && maxZ > bestMax)) {
                    bestMin = minZ
                    bestMax = maxZ
                    foundAny = true
                }
            }

            minZoomRatio = bestMin
            maxZoomRatio = bestMax

            DeviceZoomCapabilities(
                minZoomRatio = bestMin,
                maxZoomRatio = bestMax,
                supportsUltraWide = bestMin < 0.98f
            )
        } catch (_: Exception) {
            DeviceZoomCapabilities()
        }
    }

    fun updateViewportSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            viewportWidth = width
            viewportHeight = height
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun bindToPreview(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        initialZoomRatio: Float,
        onZoomBoundsUpdated: (minZoom: Float, maxZoom: Float) -> Unit,
        onFrameReceived: () -> Unit,
        onBindError: (Throwable) -> Unit,
        onFovUpdated: (DynamicFovSnapshot) -> Unit
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val previewBuilder = Preview.Builder()
                val captureCallback = object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        onFrameReceived()
                        val snapshot = computeDynamicFov(result)
                        if (snapshot != null) {
                            onFovUpdated(snapshot)
                        }
                    }
                }
                Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(captureCallback)

                val preview = previewBuilder.build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview
                )
                boundCamera = camera

                val cam2Info = Camera2CameraInfo.from(camera.cameraInfo)
                logicalCameraId = cam2Info.cameraId
                cacheBaseWideCharacteristics(cam2Info.cameraId)

                camera.cameraInfo.zoomState.observe(lifecycleOwner) { zs ->
                    if (zs != null) {
                        minZoomRatio = zs.minZoomRatio
                        maxZoomRatio = zs.maxZoomRatio
                        onZoomBoundsUpdated(zs.minZoomRatio, zs.maxZoomRatio)
                    }
                }

                camera.cameraInfo.zoomState.value?.let { zs ->
                    minZoomRatio = zs.minZoomRatio
                    maxZoomRatio = zs.maxZoomRatio
                    onZoomBoundsUpdated(zs.minZoomRatio, zs.maxZoomRatio)
                }

                setZoomRatio(initialZoomRatio)
            } catch (t: Throwable) {
                onBindError(t)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun setZoomRatio(targetRatio: Float): Float {
        val camera = boundCamera ?: return targetRatio.coerceIn(minZoomRatio, maxZoomRatio)
        val zs = camera.cameraInfo.zoomState.value
        val minZ = (zs?.minZoomRatio ?: minZoomRatio).coerceAtLeast(0.1f)
        val maxZ = (zs?.maxZoomRatio ?: maxZoomRatio).coerceAtLeast(minZ)
        minZoomRatio = minZ
        maxZoomRatio = maxZ
        val clamped = targetRatio.coerceIn(minZ, maxZ)
        try {
            camera.cameraControl.setZoomRatio(clamped)
        } catch (_: Exception) {
        }
        return clamped
    }

    fun unbind() {
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        boundCamera = null
    }

    private fun getCachedCharacteristics(cameraId: String): CameraCharacteristics? {
        return characteristicsCache[cameraId] ?: try {
            cameraManager.getCameraCharacteristics(cameraId).also {
                characteristicsCache[cameraId] = it
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun cacheBaseWideCharacteristics(logicalId: String) {
        val chars = getCachedCharacteristics(logicalId) ?: return
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val phys = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (focal != null && focal > 0f) baseWideFocalLengthMm = focal
        if (phys != null && phys.width > 0f) baseWideSensorWidthMm = phys.width
    }

    private fun computeDynamicFov(result: TotalCaptureResult): DynamicFovSnapshot? {
        val logicalId = logicalCameraId ?: return null
        val logicalChars = getCachedCharacteristics(logicalId) ?: return null

        // Determine currently active physical camera (ultra-wide / wide / tele) on logical multi-camera
        val activePhysicalId: String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            result.get(android.hardware.camera2.CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        } else {
            null
        }

        val activeId = activePhysicalId ?: logicalId
        val activeChars = getCachedCharacteristics(activeId) ?: logicalChars
        val physicalSize: SizeF = activeChars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?: logicalChars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?: return null

        val physicalResult = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && activePhysicalId != null) {
            result.physicalCameraTotalResults[activePhysicalId]
        } else {
            null
        }

        val focalLengthMm = (physicalResult?.get(android.hardware.camera2.CaptureResult.LENS_FOCAL_LENGTH)
            ?: result.get(android.hardware.camera2.CaptureResult.LENS_FOCAL_LENGTH)
            ?: activeChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            ?: baseWideFocalLengthMm).coerceAtLeast(0.5f)

        val currentZoomRatio = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            result.get(android.hardware.camera2.CaptureResult.CONTROL_ZOOM_RATIO)
        } else {
            null
        }) ?: boundCamera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1.0f

        // Compute digital crop factor applied to the active physical sensor:
        // Prefer active physical SCALER_CROP_REGION / ACTIVE_ARRAY_SIZE if available;
        // otherwise compute relative optical magnification of active physical lens vs 1.0x wide lens.
        val activeArray = activeChars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val physCrop = physicalResult?.get(android.hardware.camera2.CaptureResult.SCALER_CROP_REGION)
            ?: if (activePhysicalId == null) {
                result.get(android.hardware.camera2.CaptureResult.SCALER_CROP_REGION)
            } else {
                null
            }

        val digitalCropScale: Float = if (activeArray != null && physCrop != null &&
            physCrop.width() > 0 && physCrop.height() > 0 &&
            physCrop.width() < activeArray.width()
        ) {
            activeArray.width().toFloat() / physCrop.width().toFloat()
        } else {
            // Compute optical magnification of active physical lens compared to 1x wide baseline
            val baseFovRatio = baseWideSensorWidthMm / baseWideFocalLengthMm
            val activeFovRatio = physicalSize.width / focalLengthMm
            val opticalMag = (baseFovRatio / activeFovRatio).coerceAtLeast(0.25f)
            (currentZoomRatio / opticalMag).coerceAtLeast(1.0f)
        }

        val effectiveSensorLongMm = physicalSize.width / digitalCropScale
        val effectiveSensorShortMm = physicalSize.height / digitalCropScale

        val sensorOrientation = activeChars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val vw = max(1, viewportWidth).toFloat()
        val vh = max(1, viewportHeight).toFloat()
        val isPortraitView = vh >= vw

        // Align sensor axes to screen axes (most phone rear sensors are landscape 90°/270°)
        val sensorScreenW: Float
        val sensorScreenH: Float
        if (isPortraitView && (sensorOrientation == 90 || sensorOrientation == 270)) {
            sensorScreenW = effectiveSensorShortMm
            sensorScreenH = effectiveSensorLongMm
        } else {
            sensorScreenW = effectiveSensorLongMm
            sensorScreenH = effectiveSensorShortMm
        }

        // Account for PreviewView FILL_CENTER center-crop when sensor aspect != viewport aspect
        val viewAspect = vw / vh
        val sensorAspect = sensorScreenW / sensorScreenH
        val visibleSensorW: Float
        val visibleSensorH: Float
        if (viewAspect > sensorAspect) {
            // Viewport is wider than sensor -> top/bottom cropped
            visibleSensorW = sensorScreenW
            visibleSensorH = sensorScreenW / viewAspect
        } else {
            // Viewport is taller than sensor -> left/right cropped
            visibleSensorH = sensorScreenH
            visibleSensorW = sensorScreenH * viewAspect
        }

        val fovXDeg = Math.toDegrees(2.0 * atan((visibleSensorW / (2.0 * focalLengthMm)))).toFloat()
            .coerceIn(4f, 150f)
        val fovYDeg = Math.toDegrees(2.0 * atan((visibleSensorH / (2.0 * focalLengthMm)))).toFloat()
            .coerceIn(4f, 150f)

        val lensCategory = when {
            currentZoomRatio < 0.85f -> "超広角"
            currentZoomRatio >= 2.2f -> "望遠"
            else -> "広角"
        }
        val lensLabel = String.format(java.util.Locale.US, "%.1fx %s", currentZoomRatio, lensCategory)

        return DynamicFovSnapshot(
            fovHorizontalDeg = fovXDeg,
            fovVerticalDeg = fovYDeg,
            zoomRatio = currentZoomRatio,
            minZoomRatio = minZoomRatio,
            maxZoomRatio = maxZoomRatio,
            activeLensLabel = lensLabel,
            activePhysicalId = activeId,
            focalLengthMm = focalLengthMm
        )
    }
}
