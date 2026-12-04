package com.sunlocator.ar.ui.ar

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sunlocator.ar.ar.ArCoreManager
import com.sunlocator.ar.ar.Camera2FovController
import com.sunlocator.ar.ar.DynamicFovSnapshot
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.ArTelemetry
import com.sunlocator.ar.domain.model.ArTrackingSource
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.domain.model.GroundHeightSource
import com.sunlocator.ar.domain.model.SolsticePaths
import com.sunlocator.ar.gl.ArCelestialRenderer
import com.sunlocator.ar.gl.ArOverlayLabels
import com.sunlocator.ar.gl.ArRenderState
import com.sunlocator.ar.ui.settings.formatDistanceMeters
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceSurfaceVariant
import com.sunlocator.ar.ui.theme.SpaceVoid
import com.sunlocator.ar.ui.theme.StatusGreen
import com.sunlocator.ar.ui.theme.SunriseAmber
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.util.Locale

private enum class ActiveCameraPipeline {
    ARCORE,
    TRANSITIONING_TO_CAMERAX,
    CAMERAX,
    TRANSITIONING_TO_ARCORE
}

/**
 * Current-Location Camera AR View (spec sections 2.3 & 3.2):
 * - Dual seamless pipeline:
 *   1) ARCore VIO + Geospatial VPS + 16-bit Depth + StreetscapeGeometry occlusion (1.0x..2.1x on ARCore devices)
 *   2) CameraX + Camera2 Interop multi-lens zoom (0.5x ultra-wide .. 5x+ telephoto, and fallback on non-ARCore devices)
 *      reading SENSOR_INFO_PHYSICAL_SIZE, LENS_FOCAL_LENGTH, and CONTROL_ZOOM_RATIO every frame for zero-drift FOV sync
 *      while preserving ARCore Geospatial heading bias!
 * - Pinch-to-zoom across all physical cameras + quick lens chips
 * - Manual horizontal azimuth offset fine-tuning mode
 */
@Composable
fun CameraArView(
    dailySun: DailySunData,
    solsticePaths: SolsticePaths,
    visibility: CardVisibility,
    settings: AppSettings,
    orientation: DeviceOrientation,
    arTelemetry: ArTelemetry,
    onUpdateArTelemetry: ((ArTelemetry) -> ArTelemetry) -> Unit,
    onAdjustManualAzimuthOffset: (Float) -> Unit,
    onResetManualAzimuthOffset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!hasCameraPermission) {
        CameraPermissionRequiredPlaceholder(
            onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            modifier = modifier
        )
        return
    }

    val camera2Controller = remember { Camera2FovController(context) }
    val arCoreManager = remember { ArCoreManager(context) }
    val zoomCaps = remember { camera2Controller.queryRearZoomCapabilities() }
    val arCoreInstalled = remember { arCoreManager.isArCoreAvailableAndInstalled() }

    // Dynamic zoom range clamped strictly to actual hardware capabilities
    var liveMinZoom by remember { mutableFloatStateOf(zoomCaps.minZoomRatio) }
    var liveMaxZoom by remember { mutableFloatStateOf(zoomCaps.maxZoomRatio.coerceAtLeast(1.0f)) }

    // Active zoom ratio across all physical lenses (e.g. 0.5x ultra-wide .. 8.0x on Pixel 7a)
    var zoomRatio by remember { mutableFloatStateOf(1.0f) }
    var arCoreRuntimeFailed by remember { mutableStateOf(false) }
    var fovSnapshot by remember {
        mutableStateOf(
            DynamicFovSnapshot(
                minZoomRatio = zoomCaps.minZoomRatio,
                maxZoomRatio = zoomCaps.maxZoomRatio
            )
        )
    }
    var isFineTuningMode by remember { mutableStateOf(false) }
    var overlayLabels by remember { mutableStateOf(ArOverlayLabels()) }

    // Safe pipeline rule:
    // - Use ARCore for >= 1.0f (all standard + telephoto/digital zoom ratios up to liveMaxZoom)
    // - Switch to CameraX ONLY when entering physical ultra-wide (< 1.0f) or if ARCore is unavailable/failed
    val canUseArCore = arCoreInstalled && !arCoreRuntimeFailed
    val desiredUseArCore = canUseArCore && zoomRatio >= 1.0f

    var activePipeline by remember {
        mutableStateOf(
            if (canUseArCore) ActiveCameraPipeline.ARCORE else ActiveCameraPipeline.CAMERAX
        )
    }
    var cameraXBindEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var arCoreBindEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastCameraXFrameMs by remember { mutableLongStateOf(0L) }
    var lastArCoreFrameMs by remember { mutableLongStateOf(0L) }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    val isArCoreActive = activePipeline == ActiveCameraPipeline.ARCORE

    val currentFineTuning by rememberUpdatedState(isFineTuningMode)
    val currentPipeline by rememberUpdatedState(activePipeline)
    val currentMinZoom by rememberUpdatedState(liveMinZoom)
    val currentMaxZoom by rememberUpdatedState(liveMaxZoom)

    // Ordered, race-free camera ownership handoff (ensures ARCore releases camera BEFORE CameraX binds, and vice versa)
    LaunchedEffect(desiredUseArCore) {
        if (desiredUseArCore && (activePipeline == ActiveCameraPipeline.CAMERAX || activePipeline == ActiveCameraPipeline.TRANSITIONING_TO_CAMERAX)) {
            activePipeline = ActiveCameraPipeline.TRANSITIONING_TO_ARCORE
            glViewRef?.onPause()
            camera2Controller.unbind()
            delay(220L)
            arCoreBindEpochMs = System.currentTimeMillis()
            activePipeline = ActiveCameraPipeline.ARCORE
        } else if (!desiredUseArCore && (activePipeline == ActiveCameraPipeline.ARCORE || activePipeline == ActiveCameraPipeline.TRANSITIONING_TO_ARCORE)) {
            activePipeline = ActiveCameraPipeline.TRANSITIONING_TO_CAMERAX
            glViewRef?.onPause()
            arCoreManager.pause()
            delay(260L)
            cameraXBindEpochMs = System.currentTimeMillis()
            activePipeline = ActiveCameraPipeline.CAMERAX
        }
    }

    // Watchdog: recover automatically to 1.0x standard camera if preview frames stall (prevents black screen)
    LaunchedEffect(activePipeline, cameraXBindEpochMs, arCoreBindEpochMs) {
        when (activePipeline) {
            ActiveCameraPipeline.CAMERAX -> {
                val bindTime = cameraXBindEpochMs
                delay(2600L)
                if (activePipeline == ActiveCameraPipeline.CAMERAX && lastCameraXFrameMs < bindTime) {
                    camera2Controller.unbind()
                    if (canUseArCore && zoomRatio < 1.0f) {
                        zoomRatio = 1.0f
                        Toast.makeText(
                            context,
                            "超広角カメラの取得に失敗したため標準(1.0x)へ復旧しました",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else if (zoomRatio != 1.0f) {
                        zoomRatio = 1.0f
                        cameraXBindEpochMs = System.currentTimeMillis()
                    }
                }
            }

            ActiveCameraPipeline.ARCORE -> {
                val bindTime = arCoreBindEpochMs
                delay(3500L)
                if (activePipeline == ActiveCameraPipeline.ARCORE && lastArCoreFrameMs < bindTime) {
                    arCoreManager.pause()
                    arCoreRuntimeFailed = true
                    zoomRatio = 1.0f
                    Toast.makeText(
                        context,
                        "ARCoreカメラ映像が応答しないため標準カメラへ切り替えました",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            else -> Unit
        }
    }

    val arRenderer = remember {
        ArCelestialRenderer(
            arCoreManager = if (arCoreInstalled) arCoreManager else null,
            onArCoreTelemetry = { frameRes ->
                lastArCoreFrameMs = System.currentTimeMillis()
                onUpdateArTelemetry { prev ->
                    prev.copy(
                        trackingSource = frameRes.trackingSource,
                        yawAccuracyDeg = frameRes.yawAccuracyDeg,
                        horizontalAccuracyMeters = frameRes.horizontalAccuracyMeters,
                        isDepthActive = frameRes.depthBufferRg8 != null,
                        isStreetscapeActive = frameRes.streetscapeMeshes.isNotEmpty(),
                        fovHorizontalDeg = frameRes.fovHorizontalDeg / zoomRatio.coerceAtLeast(1f),
                        fovVerticalDeg = frameRes.fovVerticalDeg / zoomRatio.coerceAtLeast(1f),
                        groundHeightMeters = frameRes.groundHeightMeters,
                        groundHeightSource = frameRes.groundHeightSource
                    )
                }
            },
            onLabelsProjected = { labels ->
                overlayLabels = labels
            }
        )
    }

    // Apply preserved ARCore Geospatial heading bias when running in CameraX ultra-wide mode
    val effectiveAzimuthOffset = arTelemetry.manualAzimuthOffsetDeg +
        if (!isArCoreActive) (arCoreManager.getLastGeospatialHeadingBiasDeg() ?: 0f) else 0f

    // Push live render state into OpenGL AR renderer
    LaunchedEffect(
        dailySun,
        solsticePaths,
        visibility,
        settings,
        orientation,
        fovSnapshot,
        zoomRatio,
        effectiveAzimuthOffset,
        isArCoreActive,
        liveMinZoom,
        liveMaxZoom
    ) {
        arRenderer.updateState(
            ArRenderState(
                dailySun = dailySun,
                solsticePaths = solsticePaths,
                visibility = visibility,
                showBelowHorizon = settings.showBelowHorizonPath,
                showSolstices = settings.showSolsticePaths,
                arSphereRadiusMeters = settings.arSphereRadiusMeters,
                occlusionEnabled = settings.enableArOcclusion,
                enableAutoGroundDetection = settings.enableAutoGroundDetection,
                manualCameraHeightMeters = settings.manualCameraHeightMeters,
                applyGroundPlaneOffset = true,
                manualAzimuthOffsetDeg = effectiveAzimuthOffset,
                fallbackCameraToWorldEus = orientation.cameraToWorldEusMatrix,
                fallbackAzimuthDeg = orientation.trueAzimuthDeg,
                fovHorizontalDeg = fovSnapshot.fovHorizontalDeg,
                fovVerticalDeg = fovSnapshot.fovVerticalDeg,
                digitalZoomRatio = if (isArCoreActive) zoomRatio.coerceAtLeast(1.0f) else 1.0f,
                transparentBackground = !isArCoreActive,
                drawVirtualSkyGrid = false,
                useArCoreCameraBackground = isArCoreActive
            )
        )
        onUpdateArTelemetry { prev ->
            prev.copy(
                activeZoomRatio = zoomRatio,
                minZoomRatio = liveMinZoom,
                maxZoomRatio = liveMaxZoom,
                activeLensLabel = if (isArCoreActive) {
                    val tag = if (zoomRatio >= 2.0f) "ARCore望遠" else "ARCore"
                    String.format(Locale.US, "%.1fx %s", zoomRatio, tag)
                } else {
                    fovSnapshot.activeLensLabel
                },
                trackingSource = if (!isArCoreActive) ArTrackingSource.SENSOR_FUSION else prev.trackingSource,
                groundHeightMeters = if (!isArCoreActive || !settings.enableAutoGroundDetection) {
                    settings.manualCameraHeightMeters
                } else {
                    prev.groundHeightMeters
                },
                groundHeightSource = if (!isArCoreActive || !settings.enableAutoGroundDetection) {
                    GroundHeightSource.MANUAL_FALLBACK
                } else {
                    prev.groundHeightSource
                }
            )
        }
    }

    // Keep ARCore display rotation synced
    LaunchedEffect(Unit) {
        @Suppress("DEPRECATION")
        val rot = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.rotation ?: Surface.ROTATION_0
            } else {
                (context.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager)
                    .defaultDisplay.rotation
            }
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
        arRenderer.updateDisplayRotation(rot)
    }

    // Bind active camera pipeline to activity lifecycle
    DisposableEffect(lifecycleOwner, activePipeline) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    glViewRef?.onResume()
                    if (activePipeline == ActiveCameraPipeline.ARCORE) {
                        val texId = arRenderer.getCameraOesTextureId()
                        if (texId > 0) arCoreManager.startOrResume(texId)
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    if (activePipeline == ActiveCameraPipeline.ARCORE) {
                        arCoreManager.pause()
                    }
                    glViewRef?.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (activePipeline == ActiveCameraPipeline.ARCORE) {
                arCoreManager.pause()
            } else if (activePipeline == ActiveCameraPipeline.CAMERAX) {
                camera2Controller.unbind()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            camera2Controller.unbind()
            arCoreManager.close()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SpaceVoid)
            .onSizeChanged { size ->
                camera2Controller.updateViewportSize(size.width, size.height)
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        if (pressed.size >= 2) {
                            // Strictly clamped 2-finger pinch zoom across actual device [minZoom, maxZoom]
                            val zoomChange = event.calculateZoom()
                            if (zoomChange != 1f && zoomChange.isFinite()) {
                                val nextZoom = (zoomRatio * zoomChange).coerceIn(currentMinZoom, currentMaxZoom)
                                zoomRatio = nextZoom
                                if (currentPipeline == ActiveCameraPipeline.CAMERAX) {
                                    camera2Controller.setZoomRatio(nextZoom)
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } else if (pressed.size == 1 && currentFineTuning) {
                            // Horizontal finger drag for fine azimuth offset alignment (spec 2.3)
                            val pan = event.calculatePan()
                            if (pan.x != 0f) {
                                onAdjustManualAzimuthOffset(pan.x * 0.06f)
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                }
            }
    ) {
        // Phased surface hosting: guarantees complete camera hardware release before mounting next pipeline
        when (activePipeline) {
            ActiveCameraPipeline.ARCORE -> {
                key("arcore_surface") {
                    AndroidView(
                        factory = { ctx ->
                            camera2Controller.unbind()
                            GLSurfaceView(ctx).apply {
                                setEGLContextClientVersion(3)
                                setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                                setRenderer(arRenderer)
                                renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                                glViewRef = this
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            ActiveCameraPipeline.CAMERAX -> {
                // PERFORMANCE (SurfaceView Z=-2) + Translucent GLSurfaceView (ZOrderMediaOverlay Z=-1)
                // avoids SurfaceView punching black holes over TextureView!
                key("camerax_surface") {
                    Box(modifier = Modifier.fillMaxSize()) {
                        AndroidView(
                            factory = { ctx ->
                                PreviewView(ctx).apply {
                                    scaleType = PreviewView.ScaleType.FILL_CENTER
                                    implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                                    camera2Controller.bindToPreview(
                                        lifecycleOwner = lifecycleOwner,
                                        previewView = this,
                                        initialZoomRatio = zoomRatio.coerceIn(liveMinZoom, liveMaxZoom),
                                        onZoomBoundsUpdated = { minZ, maxZ ->
                                            liveMinZoom = minZ
                                            liveMaxZoom = maxZ
                                            val clamped = zoomRatio.coerceIn(minZ, maxZ)
                                            if (clamped != zoomRatio) {
                                                zoomRatio = clamped
                                            }
                                        },
                                        onFrameReceived = {
                                            lastCameraXFrameMs = System.currentTimeMillis()
                                        },
                                        onBindError = {
                                            if (canUseArCore) {
                                                zoomRatio = 1.0f
                                            }
                                        },
                                        onFovUpdated = { snap ->
                                            fovSnapshot = snap
                                            onUpdateArTelemetry { prev ->
                                                prev.copy(
                                                    fovHorizontalDeg = snap.fovHorizontalDeg,
                                                    fovVerticalDeg = snap.fovVerticalDeg,
                                                    activeLensLabel = snap.activeLensLabel
                                                )
                                            }
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )

                        AndroidView(
                            factory = { ctx ->
                                GLSurfaceView(ctx).apply {
                                    setEGLContextClientVersion(3)
                                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                                    holder.setFormat(PixelFormat.TRANSLUCENT)
                                    setZOrderMediaOverlay(true)
                                    setRenderer(arRenderer)
                                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                                    glViewRef = this
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            ActiveCameraPipeline.TRANSITIONING_TO_CAMERAX,
            ActiveCameraPipeline.TRANSITIONING_TO_ARCORE -> {
                // Brief dark frame (~220ms) while physical camera hardware switches lenses cleanly
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(SpaceVoid),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (activePipeline == ActiveCameraPipeline.TRANSITIONING_TO_CAMERAX) {
                            "超広角レンズへ切替中..."
                        } else {
                            "ARCore標準レンズへ切替中..."
                        },
                        color = SkyCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Crisp HiDPI 2D Projected AR Labels + Subtle Center Reticle
        ArLabelCanvasOverlay(
            labels = overlayLabels,
            modifier = Modifier.fillMaxSize()
        )

        // Top HUD: ARCore Tracking / Occlusion / Dynamic FOV Status Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val (trackLabel, trackColor) = when (arTelemetry.trackingSource) {
                ArTrackingSource.GEOSPATIAL_VPS -> {
                    val acc = arTelemetry.yawAccuracyDeg?.let { String.format(Locale.US, " ±%.1f°", it) } ?: ""
                    "VIO+VPS空間ロック$acc" to StatusGreen
                }
                ArTrackingSource.ARCORE_VIO -> "ARCore VIO空間ロック" to SkyCyan
                ArTrackingSource.SENSOR_FUSION -> "超広角 + ジャイロ補正" to SolarGold
            }

            Column(
                modifier = Modifier
                    .background(SpaceSurface.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                    .border(1.dp, trackColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = trackLabel,
                    color = trackColor,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold
                )
                val occStatus = if (settings.enableArOcclusion) {
                    val src = when {
                        arTelemetry.isDepthActive && arTelemetry.isStreetscapeActive -> "Depth+3D地形"
                        arTelemetry.isDepthActive -> "Depth有効"
                        arTelemetry.isStreetscapeActive -> "3D地形有効"
                        else -> "待機中"
                    }
                    "R=${formatDistanceMeters(settings.arSphereRadiusMeters)} ・ 遮蔽:$src"
                } else {
                    "R=${formatDistanceMeters(settings.arSphereRadiusMeters)} ・ 遮蔽:OFF"
                }
                val groundSrcText = when (arTelemetry.groundHeightSource) {
                    GroundHeightSource.ARCORE_PLANE -> "床検出"
                    GroundHeightSource.ARCORE_DEPTH -> "深度推定"
                    GroundHeightSource.MANUAL_FALLBACK -> "目線設定"
                }
                val groundText = String.format(
                    Locale.US,
                    "地面 %.2fm(%s)",
                    arTelemetry.groundHeightMeters,
                    groundSrcText
                )
                Text(
                    text = "$occStatus ・ FOV ${arTelemetry.fovHorizontalDeg.toInt()}°×${arTelemetry.fovVerticalDeg.toInt()}°",
                    color = TextSecondary,
                    fontSize = 9.5.sp
                )
                Text(
                    text = groundText,
                    color = SkyCyan,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            // Right-side controls: VIO Re-Lock + Manual Horizontal Azimuth Offset Fine-Tuning
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isArCoreActive) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(SpaceSurface.copy(alpha = 0.75f))
                            .border(1.dp, SkyCyan.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                            .clickable {
                                arCoreManager.relockOrientation()
                                arCoreManager.resetGroundHeightEstimate()
                                Toast.makeText(context, "ARCore VIO方位・地面高さを再ロックしました", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.GpsFixed,
                            contentDescription = "方位再ロック",
                            tint = SkyCyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "再ロック",
                            color = SkyCyan,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isFineTuningMode) SolarGold.copy(alpha = 0.25f) else SpaceSurface.copy(alpha = 0.75f)
                        )
                        .border(
                            1.dp,
                            if (isFineTuningMode || arTelemetry.manualAzimuthOffsetDeg != 0f) SolarGold else SpaceBorder,
                            RoundedCornerShape(10.dp)
                        )
                        .clickable { isFineTuningMode = !isFineTuningMode }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "方位オフセット微調整",
                        tint = if (isFineTuningMode) SolarGold else TextPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    val label = if (arTelemetry.manualAzimuthOffsetDeg != 0f) {
                        String.format(Locale.US, "微調整 %+.1f°", arTelemetry.manualAzimuthOffsetDeg)
                    } else {
                        "方位微調整"
                    }
                    Text(
                        text = label,
                        color = if (isFineTuningMode) SolarGold else TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Fine-Tuning Mode Banner (when active)
        if (isFineTuningMode) {
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 120.dp)
                    .background(SpaceSurface.copy(alpha = 0.88f), RoundedCornerShape(12.dp))
                    .border(1.dp, SolarGold, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "左右ドラッグで方位を微調整 (%+.1f°)",
                        arTelemetry.manualAzimuthOffsetDeg
                    ),
                    color = SolarGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(SpaceSurfaceVariant)
                        .clickable { onResetManualAzimuthOffset() }
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = "リセット",
                        tint = SkyCyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text("0°", color = SkyCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Bottom-center Multi-Lens Quick Zoom Selector Bar (0.5x / 1x / 2x / 3x / 5x)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp)
                .background(SpaceSurface.copy(alpha = 0.72f), RoundedCornerShape(18.dp))
                .border(1.dp, SpaceBorder, RoundedCornerShape(18.dp))
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val presets = buildList {
                if (liveMinZoom < 0.98f) add(liveMinZoom)
                add(1.0f)
                if (liveMaxZoom >= 2.0f) add(2.0f)
                if (liveMaxZoom >= 3.0f) add(3.0f)
                if (liveMaxZoom >= 5.0f) add(5.0f)
            }
            presets.forEach { preset ->
                val clampedPreset = preset.coerceIn(liveMinZoom, liveMaxZoom)
                val isSelected = kotlin.math.abs(zoomRatio - clampedPreset) < 0.22f
                val text = if (clampedPreset < 1f) {
                    String.format(Locale.US, "%.1fx", clampedPreset)
                } else {
                    "${clampedPreset.toInt()}x"
                }
                Text(
                    text = text,
                    color = if (isSelected) Color(0xFF1A1200) else TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) SolarGold else Color.Transparent)
                        .clickable {
                            zoomRatio = clampedPreset
                            if (activePipeline == ActiveCameraPipeline.CAMERAX) {
                                camera2Controller.setZoomRatio(clampedPreset)
                            }
                        }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
            Text(
                text = arTelemetry.activeLensLabel,
                color = TextSecondary,
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }
    }
}

@Composable
fun ArLabelCanvasOverlay(
    labels: ArOverlayLabels,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    Canvas(modifier = modifier) {
        // Subtle center sighting reticle for precision landmark alignment
        val cx = size.width / 2f
        val cy = size.height / 2f
        val gap = 6.dp.toPx()
        val arm = 14.dp.toPx()
        val reticleColor = Color.White.copy(alpha = 0.45f)
        drawLine(reticleColor, Offset(cx - arm, cy), Offset(cx - gap, cy), strokeWidth = 1.5.dp.toPx())
        drawLine(reticleColor, Offset(cx + gap, cy), Offset(cx + arm, cy), strokeWidth = 1.5.dp.toPx())
        drawLine(reticleColor, Offset(cx, cy - arm), Offset(cx, cy - gap), strokeWidth = 1.5.dp.toPx())
        drawLine(reticleColor, Offset(cx, cy + gap), Offset(cx, cy + arm), strokeWidth = 1.5.dp.toPx())

        val nativeCanvas = drawContext.canvas.nativeCanvas
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            setShadowLayer(5f, 0f, 2f, 0xDD000000.toInt())
        }

        fun drawList(list: List<com.sunlocator.ar.gl.ScreenLabel>) {
            for (lbl in list) {
                paint.color = lbl.colorArgb.toInt()
                paint.textSize = with(density) { lbl.fontSizeSp.sp.toPx() }
                paint.typeface = if (lbl.isBold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                nativeCanvas.drawText(lbl.text, lbl.x, lbl.y, paint)
            }
        }

        drawList(labels.cardinalLabels)
        drawList(labels.hourLabels)
        drawList(labels.eventLabels)
        labels.sunLabel?.let { drawList(listOf(it)) }
    }
}

@Composable
private fun CameraPermissionRequiredPlaceholder(
    onRequestPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SpaceVoid),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(28.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CameraAlt,
                contentDescription = null,
                tint = SolarGold,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = "カメラARにはカメラ権限が必要です",
                color = TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "リアルタイムの現地映像に太陽軌道と初日の出位置を高精度に重ねるため、カメラへのアクセスを許可してください。",
                color = TextSecondary,
                fontSize = 12.5.sp,
                textAlign = TextAlign.Center,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onRequestPermission,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SolarGold,
                    contentColor = Color(0xFF1A1200)
                )
            ) {
                Text("カメラを許可", fontWeight = FontWeight.Bold)
            }
        }
    }
}
