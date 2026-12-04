package com.sunlocator.ar.ui.compass

import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.domain.model.SolsticePaths
import com.sunlocator.ar.gl.Compass3DRenderer
import com.sunlocator.ar.gl.CompassOverlayLabels
import com.sunlocator.ar.gl.CompassRenderState
import com.sunlocator.ar.ui.theme.CompassRed
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.TextSecondary
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Main Screen 1: 3D Compass View (Overhead Celestial Hemisphere Dome) per spec section 2.2.
 *
 * Gesture controls (zero overlay buttons per spec):
 * - Double-tap: toggle compass sync ON/OFF (with haptic + Toast feedback)
 *   - Compass ON: auto-rotates to True North heading; drag disabled; pinch-zoom enabled
 *   - Compass OFF: free 1-finger drag rotation (yaw & pitch) + pinch-zoom enabled
 * - 3-finger long press (>= 600ms): launches Compass Calibration Dialog
 */
@Composable
fun Compass3DScreen(
    dailySun: DailySunData,
    solsticePaths: SolsticePaths,
    visibility: CardVisibility,
    settings: AppSettings,
    orientation: DeviceOrientation,
    manualAzimuthOffsetDeg: Float,
    isCompassSyncEnabled: Boolean,
    onToggleCompassSync: () -> Boolean,
    onThreeFingerLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Apply shared manual azimuth fine-tuning offset consistently with AR View
    val effectiveTrueAzimuthDeg = CoordinateMath.normalizeAzimuth(
        orientation.trueAzimuthDeg - manualAzimuthOffsetDeg
    )

    var overlayLabels by remember { mutableStateOf(CompassOverlayLabels()) }
    var manualYawDeg by remember { mutableFloatStateOf(effectiveTrueAzimuthDeg) }
    var manualPitchDeg by remember {
        mutableFloatStateOf(CoordinateMath.devicePitchToCompassElevationDeg(orientation.pitchDeg))
    }
    var zoomScale by remember { mutableFloatStateOf(1.0f) }

    val currentCompassSync by rememberUpdatedState(isCompassSyncEnabled)
    val currentOnToggleSync by rememberUpdatedState(onToggleCompassSync)
    val currentOnCalibration by rememberUpdatedState(onThreeFingerLongPress)

    val renderer = remember {
        Compass3DRenderer { projected ->
            overlayLabels = projected
        }
    }

    // Keep manual yaw/pitch synced while compass is locked so unlocking preserves exact viewpoint
    LaunchedEffect(isCompassSyncEnabled, effectiveTrueAzimuthDeg, orientation.pitchDeg) {
        if (isCompassSyncEnabled) {
            manualYawDeg = effectiveTrueAzimuthDeg
            manualPitchDeg = CoordinateMath.devicePitchToCompassElevationDeg(orientation.pitchDeg)
        }
    }

    // Push latest render state into OpenGL renderer
    LaunchedEffect(
        dailySun,
        solsticePaths,
        visibility,
        settings,
        effectiveTrueAzimuthDeg,
        orientation.pitchDeg,
        isCompassSyncEnabled,
        manualYawDeg,
        manualPitchDeg,
        zoomScale
    ) {
        renderer.updateState(
            CompassRenderState(
                dailySun = dailySun,
                solsticePaths = solsticePaths,
                visibility = visibility,
                showBelowHorizon = settings.showBelowHorizonPath,
                showSolstices = settings.showSolsticePaths,
                deviceTrueAzimuthDeg = effectiveTrueAzimuthDeg,
                devicePitchDeg = orientation.pitchDeg,
                isCompassLocked = isCompassSyncEnabled,
                manualYawDeg = manualYawDeg,
                manualPitchDeg = manualPitchDeg,
                zoomScale = zoomScale
            )
        )
    }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    DisposableEffect(lifecycleOwner, glViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> glViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                var lastSingleTapTimeMs = 0L
                var lastSingleTapPos = Offset.Zero

                coroutineScope {
                    awaitEachGesture {
                        var maxPointersInGesture = 0
                        var totalSingleFingerMove = 0f
                        var firstDownTimeMs = System.currentTimeMillis()
                        var firstDownPos = Offset.Zero
                        var threeFingerJob: kotlinx.coroutines.Job? = null
                        var calibrationTriggered = false
                        var threeFingerStartPositions: Map<Long, Offset> = emptyMap()

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            val count = pressed.size

                            if (maxPointersInGesture == 0 && count > 0) {
                                firstDownTimeMs = System.currentTimeMillis()
                                firstDownPos = pressed.first().position
                            }
                            if (count > maxPointersInGesture) {
                                maxPointersInGesture = count
                            }

                            // 3-Finger Long Press detection (hold >= 600ms without big drag)
                            if (count >= 3 && threeFingerJob == null && !calibrationTriggered) {
                                threeFingerStartPositions = pressed.associate { it.id.value to it.position }
                                threeFingerJob = launch {
                                    delay(600L)
                                    calibrationTriggered = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentOnCalibration()
                                }
                            } else if (count < 3) {
                                threeFingerJob?.cancel()
                                threeFingerJob = null
                            } else if (count >= 3 && threeFingerJob != null) {
                                // Cancel 3-finger long press if user moves fingers significantly
                                val movedTooMuch = pressed.any { ch ->
                                    val start = threeFingerStartPositions[ch.id.value]
                                    start != null && (ch.position - start).getDistance() > 75f
                                }
                                if (movedTooMuch) {
                                    threeFingerJob?.cancel()
                                    threeFingerJob = null
                                }
                            }

                            if (count == 0) {
                                threeFingerJob?.cancel()
                                // Evaluate single-finger quick tap -> double-tap detection
                                val elapsed = System.currentTimeMillis() - firstDownTimeMs
                                if (!calibrationTriggered &&
                                    maxPointersInGesture == 1 &&
                                    elapsed < 260L &&
                                    totalSingleFingerMove < 32f
                                ) {
                                    val now = System.currentTimeMillis()
                                    val dist = (firstDownPos - lastSingleTapPos).getDistance()
                                    if (now - lastSingleTapTimeMs < 340L && dist < 110f) {
                                        // Double-tap recognized!
                                        lastSingleTapTimeMs = 0L
                                        val (curYaw, curElev) = renderer.getCurrentCameraAngles()
                                        val enabled = currentOnToggleSync()
                                        if (!enabled) {
                                            // Inherit exact camera azimuth & elevation at moment of unlock
                                            manualYawDeg = curYaw
                                            manualPitchDeg = curElev
                                        }
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        val msg = if (enabled) {
                                            "コンパス連動: ON"
                                        } else {
                                            "コンパス連動: OFF（ドラッグで自由回転）"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    } else {
                                        lastSingleTapTimeMs = now
                                        lastSingleTapPos = firstDownPos
                                    }
                                }
                                break
                            }

                            if (!calibrationTriggered) {
                                if (count == 2) {
                                    // Pinch-to-zoom enabled in BOTH Compass ON and Compass OFF modes
                                    val zoomChange = event.calculateZoom()
                                    if (zoomChange != 1f && zoomChange.isFinite()) {
                                        zoomScale = (zoomScale * zoomChange).coerceIn(0.55f, 2.8f)
                                    }
                                    event.changes.forEach { it.consume() }
                                } else if (count == 1) {
                                    val pan = event.calculatePan()
                                    totalSingleFingerMove += pan.getDistance()
                                    // Single-finger drag rotation ONLY when compass sync is OFF (spec 2.2)
                                    // Rightward drag (+pan.x) rotates dome right, matching finger movement
                                    if (!currentCompassSync && pan != Offset.Zero) {
                                        manualYawDeg = CoordinateMath.normalizeAzimuth(manualYawDeg + pan.x * 0.32f)
                                        manualPitchDeg = (manualPitchDeg + pan.y * 0.28f)
                                            .coerceIn(5f, CoordinateMath.COMPASS_MAX_ELEVATION_DEG)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
    ) {
        // OpenGL ES 3.0 3D Celestial Dome View
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    glViewRef = this
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Crisp HiDPI 2D Projected Labels + Top Red Heading Triangle Pointer
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Fixed top-center red triangle pointer ("画面奥側の赤い三角マーカー")
            val triCenterX = size.width / 2f
            val triTopY = with(density) { 8.dp.toPx() }
            val triHeight = with(density) { 12.dp.toPx() }
            val triHalfW = with(density) { 8.dp.toPx() }
            val triPath = Path().apply {
                moveTo(triCenterX, triTopY + triHeight)
                lineTo(triCenterX - triHalfW, triTopY)
                lineTo(triCenterX + triHalfW, triTopY)
                close()
            }
            drawPath(path = triPath, color = CompassRed)

            // Draw projected 3D labels
            val nativeCanvas = drawContext.canvas.nativeCanvas
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                setShadowLayer(4f, 0f, 1.5f, 0xCC000000.toInt())
            }

            fun drawLabelList(labels: List<com.sunlocator.ar.gl.ScreenLabel>) {
                for (lbl in labels) {
                    textPaint.color = lbl.colorArgb.toInt()
                    textPaint.textSize = with(density) { lbl.fontSizeSp.sp.toPx() }
                    textPaint.typeface = if (lbl.isBold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    nativeCanvas.drawText(lbl.text, lbl.x, lbl.y, textPaint)
                }
            }

            drawLabelList(overlayLabels.cardinalLabels)
            drawLabelList(overlayLabels.hourLabels)
            drawLabelList(overlayLabels.eventLabels)
        }

        // Subtle read-only gesture status indicator (NOT an interactive button, per spec 2.2)
        Text(
            text = if (isCompassSyncEnabled) {
                "コンパス連動 ON ・ ダブルタップ切替 / 3本指長押し補正"
            } else {
                "自由回転モード ・ ドラッグ回転可 / ダブルタップで連動復帰"
            },
            color = if (isCompassSyncEnabled) SkyCyan else SolarGold,
            fontSize = 10.sp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp)
                .background(SpaceSurface.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 3.dp)
        )

        if (settings.showSolsticePaths) {
            Text(
                text = "破線: 夏至(桃) / 冬至(水色)",
                color = TextSecondary,
                fontSize = 9.5.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 10.dp, bottom = 6.dp)
                    .background(SpaceSurface.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }
}
