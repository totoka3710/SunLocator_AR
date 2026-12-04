package com.sunlocator.ar.ui.ar

import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.Matrix
import android.os.Bundle
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.maps.MapsInitializer
import com.google.android.gms.maps.StreetViewPanorama
import com.google.android.gms.maps.StreetViewPanoramaOptions
import com.google.android.gms.maps.StreetViewPanoramaView
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.StreetViewPanoramaCamera
import com.google.android.gms.maps.model.StreetViewPanoramaLocation
import com.google.android.gms.maps.model.StreetViewSource
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.ArTelemetry
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.domain.model.GeoLocation
import com.sunlocator.ar.domain.model.NetworkType
import com.sunlocator.ar.domain.model.SolsticePaths
import com.sunlocator.ar.gl.GlUtils
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceVoid
import com.sunlocator.ar.ui.theme.SunriseAmber
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.tan

private const val TAG_STREET_VIEW = "StreetViewArView"

private enum class StreetViewLoadState {
    AWAITING_CELLULAR_CONSENT,
    LOADING,
    AVAILABLE,
    UNAVAILABLE_FALLBACK
}

/**
 * Map-Selected Location Street View AR View (spec sections 2.3 & 3.3):
 * - Mobile Data Protection: confirmation dialog before loading Street View on cellular (non-Wi-Fi)
 * - Navigation Lock: isUserNavigationEnabled = false (360° rotation only, forbids jumping locations)
 * - Progressive Search Radius Retry: 150m OUTDOOR -> 300m OUTDOOR -> 300m DEFAULT (incl. Photo Spheres)
 * - Isolated StreetViewPanoramaView lifecycle (never destroyed prematurely on recomposition)
 * - Hardware-accelerated Compose Canvas 3D-projected AR celestial overlay (zero SurfaceView hole-punching
 *   over StreetViewPanoramaView's TextureView) + Virtual First-Person Azimuth/Elevation Grid fallback.
 */
@Composable
fun StreetViewArView(
    location: GeoLocation,
    dailySun: DailySunData,
    solsticePaths: SolsticePaths,
    visibility: CardVisibility,
    settings: AppSettings,
    orientation: DeviceOrientation,
    arTelemetry: ArTelemetry,
    networkType: NetworkType,
    isCellularWithoutWifi: () -> Boolean,
    onAdjustManualAzimuthOffset: (Float) -> Unit,
    onResetManualAzimuthOffset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val locationKey = "${location.latitude}_${location.longitude}"
    var loadState by remember(locationKey) {
        mutableStateOf(
            if (isCellularWithoutWifi()) StreetViewLoadState.AWAITING_CELLULAR_CONSENT
            else StreetViewLoadState.LOADING
        )
    }

    var unavailableReason by remember(locationKey) {
        mutableStateOf("選択地点周辺にストリートビュー画像が存在しないため、方位・高度グリッドのみの仮想一人称ビューを表示しています。")
    }

    var isSensorSyncEnabled by remember { mutableStateOf(false) }
    var isFineTuningMode by remember { mutableStateOf(false) }

    // Camera viewpoint (bearing 0..360 True North, tilt -90..+90, StreetView zoom >= 0)
    var viewBearingDeg by remember(locationKey) {
        mutableFloatStateOf(dailySun.sunrise?.azimuthDeg?.toFloat() ?: 90f)
    }
    var viewTiltDeg by remember(locationKey) { mutableFloatStateOf(8f) }
    var streetViewZoom by remember(locationKey) { mutableFloatStateOf(0f) }

    var viewportW by remember { mutableFloatStateOf(1080f) }
    var viewportH by remember { mutableFloatStateOf(1920f) }
    var panoramaRef by remember(locationKey) { mutableStateOf<StreetViewPanorama?>(null) }

    val currentSensorSync by rememberUpdatedState(isSensorSyncEnabled)
    val currentFineTuning by rememberUpdatedState(isFineTuningMode)

    // Generous 10s network timeout covering 150m -> 300m retry stages
    LaunchedEffect(loadState, locationKey) {
        if (loadState == StreetViewLoadState.LOADING) {
            delay(10_000L)
            if (loadState == StreetViewLoadState.LOADING) {
                Log.w(
                    TAG_STREET_VIEW,
                    "Timeout waiting for Street View panorama at lat=${location.latitude}, lon=${location.longitude}"
                )
                unavailableReason =
                    "ストリートビュー画像の取得がタイムアウトしたため、方位・高度グリッドのみの仮想一人称ビューを表示しています。"
                loadState = StreetViewLoadState.UNAVAILABLE_FALLBACK
            }
        }
    }

    // Drive StreetView camera from device gyro/compass when Sensor Sync is enabled
    LaunchedEffect(isSensorSyncEnabled, orientation.trueAzimuthDeg, orientation.pitchDeg, loadState) {
        if (isSensorSyncEnabled) {
            viewBearingDeg = CoordinateMath.normalizeAzimuth(
                orientation.trueAzimuthDeg - arTelemetry.manualAzimuthOffsetDeg
            )
            viewTiltDeg = orientation.pitchDeg.coerceIn(-85f, 85f)
            if (loadState == StreetViewLoadState.AVAILABLE) {
                panoramaRef?.let { pano ->
                    val cam = StreetViewPanoramaCamera.Builder()
                        .bearing(viewBearingDeg)
                        .tilt(viewTiltDeg)
                        .zoom(streetViewZoom)
                        .build()
                    pano.animateTo(cam, 50L)
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SpaceVoid)
            .onSizeChanged { size ->
                viewportW = size.width.toFloat().coerceAtLeast(1f)
                viewportH = size.height.toFloat().coerceAtLeast(1f)
            }
    ) {
        // 1. Isolated Google Street View 360° Panorama Host (mounted only after cellular consent / Wi-Fi)
        if (loadState == StreetViewLoadState.LOADING || loadState == StreetViewLoadState.AVAILABLE) {
            key(locationKey) {
                StreetViewPanoramaHost(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    initialBearing = viewBearingDeg,
                    initialTilt = viewTiltDeg,
                    onPanoramaReady = { pano -> panoramaRef = pano },
                    onPanoramaLoaded = {
                        loadState = StreetViewLoadState.AVAILABLE
                    },
                    onPanoramaUnavailable = { reason ->
                        unavailableReason = reason
                        loadState = StreetViewLoadState.UNAVAILABLE_FALLBACK
                    },
                    onCameraChanged = { bearing, tilt, zoom ->
                        if (!currentSensorSync) {
                            viewBearingDeg = CoordinateMath.normalizeAzimuth(bearing)
                            viewTiltDeg = tilt.coerceIn(-89f, 89f)
                        }
                        streetViewZoom = zoom
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // 2. Touch drag handler for Fallback Virtual Grid OR Azimuth Fine-Tuning Mode
        if (loadState != StreetViewLoadState.AVAILABLE || isFineTuningMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(loadState, isFineTuningMode, isSensorSyncEnabled) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            if (currentFineTuning) {
                                onAdjustManualAzimuthOffset(dragAmount.x * 0.06f)
                            } else if (!currentSensorSync) {
                                viewBearingDeg = CoordinateMath.normalizeAzimuth(viewBearingDeg - dragAmount.x * 0.22f)
                                viewTiltDeg = (viewTiltDeg + dragAmount.y * 0.20f).coerceIn(-85f, 85f)
                            }
                        }
                    }
            )
        }

        // 3. Hardware-Accelerated 3D-Projected AR Celestial Overlay (zero SurfaceView z-order conflict!)
        StreetViewCelestialCanvasOverlay(
            dailySun = dailySun,
            solsticePaths = solsticePaths,
            visibility = visibility,
            settings = settings,
            viewBearingDeg = viewBearingDeg,
            viewTiltDeg = viewTiltDeg,
            streetViewZoom = streetViewZoom,
            manualAzimuthOffsetDeg = if (isSensorSyncEnabled) 0f else arTelemetry.manualAzimuthOffsetDeg,
            drawVirtualSkyGrid = loadState != StreetViewLoadState.AVAILABLE,
            modifier = Modifier.fillMaxSize()
        )

        // 4. Top HUD Controls: Mode badge (navigation locked), Gyro/Drag switch, Azimuth Fine-Tuning
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .background(SpaceSurface.copy(alpha = 0.80f), RoundedCornerShape(10.dp))
                        .border(1.dp, SkyCyan.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = SkyCyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when (loadState) {
                            StreetViewLoadState.AVAILABLE -> "ストリートビューAR（移動ロック・360°回転のみ）"
                            StreetViewLoadState.LOADING -> "ストリートビュー読込中..."
                            StreetViewLoadState.AWAITING_CELLULAR_CONSENT -> "モバイルデータ確認中"
                            StreetViewLoadState.UNAVAILABLE_FALLBACK -> "仮想一人称グリッドビュー"
                        },
                        color = SkyCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSensorSyncEnabled) SolarGold.copy(alpha = 0.22f)
                                else SpaceSurface.copy(alpha = 0.80f)
                            )
                            .border(
                                1.dp,
                                if (isSensorSyncEnabled) SolarGold else SpaceBorder,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable { isSensorSyncEnabled = !isSensorSyncEnabled }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isSensorSyncEnabled) Icons.Default.Explore else Icons.Default.TouchApp,
                            contentDescription = null,
                            tint = if (isSensorSyncEnabled) SolarGold else TextPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = if (isSensorSyncEnabled) "ジャイロ" else "ドラッグ",
                            color = if (isSensorSyncEnabled) SolarGold else TextPrimary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isFineTuningMode) SolarGold.copy(alpha = 0.25f)
                                else SpaceSurface.copy(alpha = 0.80f)
                            )
                            .border(
                                1.dp,
                                if (isFineTuningMode || arTelemetry.manualAzimuthOffsetDeg != 0f) SolarGold else SpaceBorder,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable { isFineTuningMode = !isFineTuningMode }
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "方位微調整",
                            tint = if (isFineTuningMode) SolarGold else TextPrimary,
                            modifier = Modifier.size(13.dp)
                        )
                        if (arTelemetry.manualAzimuthOffsetDeg != 0f) {
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = String.format(Locale.US, "%+.1f°", arTelemetry.manualAzimuthOffsetDeg),
                                color = SolarGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (loadState == StreetViewLoadState.UNAVAILABLE_FALLBACK) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SpaceSurface.copy(alpha = 0.88f), RoundedCornerShape(10.dp))
                        .border(1.dp, SunriseAmber.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = SunriseAmber,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = unavailableReason,
                        color = TextPrimary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }
        }

        // Bottom readout of simulated panorama viewing direction
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
                .background(SpaceSurface.copy(alpha = 0.72f), RoundedCornerShape(12.dp))
                .border(1.dp, SpaceBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = String.format(
                    Locale.US,
                    "視点方位 %.1f°(%s) / 仰角 %+.1f°",
                    viewBearingDeg,
                    CoordinateMath.azimuthToCardinalJp(viewBearingDeg.toDouble()),
                    viewTiltDeg
                ),
                color = TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            if (arTelemetry.manualAzimuthOffsetDeg != 0f) {
                Text(
                    text = "補正0°",
                    color = SkyCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onResetManualAzimuthOffset() }
                )
            }
        }
    }

    // Mobile Data Warning Confirmation Dialog before loading Street View (spec 2.3 & 3.3)
    if (loadState == StreetViewLoadState.AWAITING_CELLULAR_CONSENT) {
        AlertDialog(
            onDismissRequest = {
                unavailableReason = "モバイルデータ通信での読み込みをキャンセルしました。仮想一人称グリッドビューを表示しています。"
                loadState = StreetViewLoadState.UNAVAILABLE_FALLBACK
            },
            containerColor = SpaceSurface,
            title = {
                Text(
                    text = "モバイルデータ通信の確認",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "モバイルデータ通信を使用します。ストリートビューを読み込みますか？\n（通信量保護のため、読み込み後も別地点への移動操作は無効化されます）",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { loadState = StreetViewLoadState.LOADING }
                ) {
                    Text("OK", color = SolarGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        unavailableReason = "モバイルデータ通信での読み込みを行わず、仮想一人称グリッドビューを表示しています。"
                        loadState = StreetViewLoadState.UNAVAILABLE_FALLBACK
                    }
                ) {
                    Text("キャンセル", color = TextSecondary)
                }
            }
        )
    }
}

/**
 * Isolated host owning StreetViewPanoramaView and its exact Android lifecycle,
 * guaranteeing it is never destroyed prematurely on parent recompositions.
 * Performs progressive search radius expansion: 150m OUTDOOR -> 300m OUTDOOR -> 300m DEFAULT.
 */
@Composable
private fun StreetViewPanoramaHost(
    latitude: Double,
    longitude: Double,
    initialBearing: Float,
    initialTilt: Float,
    onPanoramaReady: (StreetViewPanorama) -> Unit,
    onPanoramaLoaded: () -> Unit,
    onPanoramaUnavailable: (String) -> Unit,
    onCameraChanged: (bearing: Float, tilt: Float, zoom: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentOnReady by rememberUpdatedState(onPanoramaReady)
    val currentOnLoaded by rememberUpdatedState(onPanoramaLoaded)
    val currentOnUnavailable by rememberUpdatedState(onPanoramaUnavailable)
    val currentOnCameraChanged by rememberUpdatedState(onCameraChanged)

    val svView = remember(latitude, longitude) {
        runCatching { MapsInitializer.initialize(context.applicationContext) }
        val options = StreetViewPanoramaOptions()
            .userNavigationEnabled(false) // Navigation lock per spec 2.3
            .panningGesturesEnabled(true)
            .zoomGesturesEnabled(true)
            .streetNamesEnabled(false)
        StreetViewPanoramaView(context, options).apply {
            onCreate(Bundle())
        }
    }

    // Properly synchronize StreetViewPanoramaView lifecycle with LifecycleOwner
    DisposableEffect(lifecycleOwner, svView) {
        var started = false
        var resumed = false

        fun syncToState(state: Lifecycle.State) {
            if (state.isAtLeast(Lifecycle.State.STARTED) && !started) {
                svView.onStart()
                started = true
            }
            if (state.isAtLeast(Lifecycle.State.RESUMED) && !resumed) {
                svView.onResume()
                resumed = true
            }
        }

        syncToState(lifecycleOwner.lifecycle.currentState)

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) {
                    svView.onStart(); started = true
                }
                Lifecycle.Event.ON_RESUME -> if (!resumed) {
                    svView.onResume(); resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> if (resumed) {
                    svView.onPause(); resumed = false
                }
                Lifecycle.Event.ON_STOP -> if (started) {
                    svView.onStop(); started = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        val targetLatLng = LatLng(latitude, longitude)
        svView.getStreetViewPanoramaAsync { panorama ->
            currentOnReady(panorama)
            panorama.isUserNavigationEnabled = false
            panorama.isPanningGesturesEnabled = true
            panorama.isZoomGesturesEnabled = true
            panorama.isStreetNamesEnabled = false

            val initCam = StreetViewPanoramaCamera.Builder()
                .bearing(initialBearing)
                .tilt(initialTilt)
                .zoom(0f)
                .build()
            panorama.animateTo(initCam, 0L)

            var searchStage = 0 // 0: 150m OUTDOOR, 1: 300m OUTDOOR, 2: 300m DEFAULT (incl. Photo Spheres)

            panorama.setOnStreetViewPanoramaChangeListener { svLoc ->
                val loc: StreetViewPanoramaLocation? = panorama.location ?: svLoc
                if (loc != null && !loc.panoId.isNullOrBlank()) {
                    Log.i(
                        TAG_STREET_VIEW,
                        "Panorama loaded (stage=$searchStage, panoId=${loc.panoId}, pos=${loc.position})"
                    )
                    currentOnLoaded()
                } else {
                    Log.w(
                        TAG_STREET_VIEW,
                        "Panorama null at lat=$latitude, lon=$longitude (stage=$searchStage)"
                    )
                    when (searchStage) {
                        0 -> {
                            searchStage = 1
                            Log.d(TAG_STREET_VIEW, "Retrying Street View with radius=300m OUTDOOR")
                            panorama.setPosition(targetLatLng, 300, StreetViewSource.OUTDOOR)
                        }
                        1 -> {
                            searchStage = 2
                            Log.d(TAG_STREET_VIEW, "Retrying Street View with radius=300m DEFAULT")
                            panorama.setPosition(targetLatLng, 300, StreetViewSource.DEFAULT)
                        }
                        else -> {
                            currentOnUnavailable(
                                "選択地点の半径300m以内にストリートビュー画像が見つかりませんでした。方位・高度グリッドのみの仮想一人称ビューを表示しています。"
                            )
                        }
                    }
                }
            }

            panorama.setOnStreetViewPanoramaCameraChangeListener { cam ->
                currentOnCameraChanged(cam.bearing, cam.tilt, cam.zoom)
            }

            // Register listener FIRST, then explicitly issue initial 150m OUTDOOR search
            Log.d(TAG_STREET_VIEW, "Requesting Street View at lat=$latitude, lon=$longitude, radius=150m OUTDOOR")
            panorama.setPosition(targetLatLng, 150, StreetViewSource.OUTDOOR)
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (resumed) svView.onPause()
            if (started) svView.onStop()
            svView.onDestroy()
        }
    }

    AndroidView(
        factory = { svView },
        modifier = modifier
    )
}

/**
 * 3D-projected Compose Canvas AR overlay for Street View AR & Virtual First-Person Fallback.
 * Shares exact EUS projection math with OpenGL ES 3.0 renderer while avoiding TextureView/SurfaceView z-fighting.
 */
@Composable
private fun StreetViewCelestialCanvasOverlay(
    dailySun: DailySunData,
    solsticePaths: SolsticePaths,
    visibility: CardVisibility,
    settings: AppSettings,
    viewBearingDeg: Float,
    viewTiltDeg: Float,
    streetViewZoom: Float,
    manualAzimuthOffsetDeg: Float,
    drawVirtualSkyGrid: Boolean,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm") }

    Canvas(
        modifier = modifier.background(if (drawVirtualSkyGrid) SpaceVoid else Color.Transparent)
    ) {
        val w = size.width.toInt().coerceAtLeast(1)
        val h = size.height.toInt().coerceAtLeast(1)
        val aspect = (w.toFloat() / h.toFloat()).coerceIn(0.35f, 2.8f)

        // Google Street View base FOV ≈ 90° / 2^zoom
        val baseFovDeg = (90.0 / 2.0.pow(streetViewZoom.toDouble().coerceIn(0.0, 4.0))).coerceIn(10.0, 110.0)
        val fovXDeg: Float
        val fovYDeg: Float
        if (aspect < 1f) {
            fovXDeg = baseFovDeg.toFloat()
            fovYDeg = Math.toDegrees(2.0 * atan(tan(Math.toRadians(baseFovDeg * 0.5)) / aspect))
                .toFloat().coerceIn(15f, 135f)
        } else {
            fovYDeg = baseFovDeg.toFloat()
            fovXDeg = Math.toDegrees(2.0 * atan(tan(Math.toRadians(baseFovDeg * 0.5)) * aspect))
                .toFloat().coerceIn(15f, 135f)
        }

        val projMatrix = FloatArray(16)
        GlUtils.perspectiveFromFovXY(projMatrix, fovXDeg, fovYDeg, near = 0.5f, far = 2000f)

        val camToEus = CoordinateMath.bearingTiltToCameraEusMatrix(viewBearingDeg, viewTiltDeg)
        val rawView = FloatArray(16)
        Matrix.transposeM(rawView, 0, camToEus, 0)
        rawView[12] = 0f; rawView[13] = 0f; rawView[14] = 0f; rawView[15] = 1f

        val offsetRot = FloatArray(16)
        Matrix.setIdentityM(offsetRot, 0)
        Matrix.rotateM(offsetRot, 0, -manualAzimuthOffsetDeg, 0f, 1f, 0f)

        val viewMatrix = FloatArray(16)
        Matrix.multiplyMM(viewMatrix, 0, rawView, 0, offsetRot, 0)

        val vpMatrix = FloatArray(16)
        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)

        val r = 100f

        fun projectCelestial(azDeg: Double, altDeg: Double): Offset? {
            val v = CoordinateMath.celestialToEus(azDeg, altDeg, r)
            val p = GlUtils.projectWorldToScreen(v[0], v[1], v[2], vpMatrix, w, h)
            return if (p.visible) Offset(p.x, p.y) else null
        }

        fun drawSegmentIfVisible(a: Offset?, b: Offset?, color: Color, strokeWidthPx: Float) {
            if (a != null && b != null) {
                val dx = a.x - b.x
                val dy = a.y - b.y
                if (dx * dx + dy * dy < (w * 1.6f) * (w * 1.6f)) {
                    drawLine(color = color, start = a, end = b, strokeWidth = strokeWidthPx, cap = StrokeCap.Round)
                }
            }
        }

        // 1. Virtual Azimuth/Elevation Sky Grid (Fallback mode)
        if (drawVirtualSkyGrid) {
            val gridColor = Color(0x554D80C7)
            val gridStroke = 1.dp.toPx()
            for (alt in listOf(-30.0, -15.0, 15.0, 30.0, 45.0, 60.0, 75.0)) {
                for (az in 0 until 360 step 10) {
                    drawSegmentIfVisible(
                        projectCelestial(az.toDouble(), alt),
                        projectCelestial((az + 10).toDouble(), alt),
                        gridColor,
                        gridStroke
                    )
                }
            }
            for (az in 0 until 360 step 30) {
                for (alt in -45 until 90 step 10) {
                    drawSegmentIfVisible(
                        projectCelestial(az.toDouble(), alt.toDouble()),
                        projectCelestial(az.toDouble(), (alt + 10).toDouble()),
                        gridColor,
                        gridStroke
                    )
                }
            }
        }

        // 2. Horizon Line (0 deg) + Optional Dip Horizon + 15-deg Azimuth Ticks
        val horizonColor = Color(0xC74FC3F7)
        val horizonStroke = 2.dp.toPx()
        for (az in 0 until 360 step 5) {
            drawSegmentIfVisible(
                projectCelestial(az.toDouble(), 0.0),
                projectCelestial((az + 5).toDouble(), 0.0),
                horizonColor,
                horizonStroke
            )
        }
        if (dailySun.horizonDipDeg > 0.15) {
            val dipColor = Color(0x8C4FD9CC)
            for (az in 0 until 360 step 10) {
                drawSegmentIfVisible(
                    projectCelestial(az.toDouble(), -dailySun.horizonDipDeg),
                    projectCelestial((az + 5).toDouble(), -dailySun.horizonDipDeg),
                    dipColor,
                    1.4.dp.toPx()
                )
            }
        }
        for (az in 0 until 360 step 15) {
            val halfAlt = if (az % 90 == 0) 2.2 else if (az % 45 == 0) 1.4 else 0.8
            drawSegmentIfVisible(
                projectCelestial(az.toDouble(), -halfAlt),
                projectCelestial(az.toDouble(), +halfAlt),
                Color(0xBFD9EBFF),
                1.8.dp.toPx()
            )
        }

        // 3. Summer & Winter Solstice Dashed Trajectories
        if (settings.showSolsticePaths) {
            fun drawDashed(points: List<com.sunlocator.ar.domain.model.SunPosition>, col: Color) {
                for (i in 0 until points.size - 1 step 2) {
                    val p0 = points[i]; val p1 = points[i + 1]
                    if (!settings.showBelowHorizonPath && p0.apparentAltitudeDeg < -0.8 && p1.apparentAltitudeDeg < -0.8) {
                        continue
                    }
                    drawSegmentIfVisible(
                        projectCelestial(p0.azimuthDeg, p0.apparentAltitudeDeg),
                        projectCelestial(p1.azimuthDeg, p1.apparentAltitudeDeg),
                        col,
                        2.dp.toPx()
                    )
                }
            }
            drawDashed(solsticePaths.summerSolsticePath, Color(0xB8FF80AB))
            drawDashed(solsticePaths.winterSolsticePath, Color(0xB84FC3F7))
        }

        // 4. Solar Trajectory (Daylight & Optional Night)
        val pts = dailySun.pathPoints
        for (i in 0 until pts.size - 1) {
            val p0 = pts[i]; val p1 = pts[i + 1]
            val isAbove = p0.apparentAltitudeDeg >= -1.0 || p1.apparentAltitudeDeg >= -1.0
            if (!isAbove && !settings.showBelowHorizonPath) continue
            val col = if (isAbove) Color(0xE0FFC238) else Color(0x946B85E6)
            val widthPx = if (isAbove) 3.5.dp.toPx() else 2.dp.toPx()
            drawSegmentIfVisible(
                projectCelestial(p0.azimuthDeg, p0.apparentAltitudeDeg),
                projectCelestial(p1.azimuthDeg, p1.apparentAltitudeDeg),
                col,
                widthPx
            )
        }

        // 5. Sunrise & Sunset Beacons
        if (visibility.showSunrise && dailySun.sunrise != null) {
            val az = dailySun.sunrise.azimuthDeg
            val alt = -dailySun.horizonDipDeg
            drawSegmentIfVisible(
                projectCelestial(az, alt - 1.5),
                projectCelestial(az, alt + 4.0),
                Color(0xF5FF9800),
                3.dp.toPx()
            )
            projectCelestial(az, alt)?.let { pt ->
                drawCircle(color = Color(0xFFFF9800), radius = 6.dp.toPx(), center = pt)
            }
        }
        if (visibility.showSunset && dailySun.sunset != null) {
            val az = dailySun.sunset.azimuthDeg
            val alt = -dailySun.horizonDipDeg
            drawSegmentIfVisible(
                projectCelestial(az, alt - 1.5),
                projectCelestial(az, alt + 4.0),
                Color(0xF5FF5722),
                3.dp.toPx()
            )
            projectCelestial(az, alt)?.let { pt ->
                drawCircle(color = Color(0xFFFF5722), radius = 6.dp.toPx(), center = pt)
            }
        }

        // 6. Selected-Time Sun Disk (exact angular radius scaled to current StreetView FOV!)
        if (visibility.showCurrentSun) {
            val sun = dailySun.currentSun
            val showSun = sun.apparentAltitudeDeg >= -0.833 - dailySun.horizonDipDeg || settings.showBelowHorizonPath
            if (showSun) {
                projectCelestial(sun.azimuthDeg, sun.apparentAltitudeDeg)?.let { center ->
                    // Exact pixel radius for solar angular semi-diameter (~0.2666 deg) at current FOV
                    val pxPerDeg = w / fovXDeg.coerceAtLeast(1f)
                    val diskRadiusPx = (sun.angularRadiusDeg.toFloat() * pxPerDeg).coerceAtLeast(5.dp.toPx())
                    val isAbove = sun.apparentAltitudeDeg >= 0.0
                    drawCircle(
                        color = if (isAbove) Color(0x59FFB81F) else Color(0x4D7A94FF),
                        radius = diskRadiusPx * 2.4f,
                        center = center
                    )
                    drawCircle(
                        color = if (isAbove) Color(0xFFFFF273) else Color(0xEAA6BFFF),
                        radius = diskRadiusPx,
                        center = center
                    )
                }
            }
        }

        // 7. Center Sighting Reticle + Crisp Projected Labels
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

        fun drawTextLabel(text: String, pos: Offset?, argb: Long, sp: Float, bold: Boolean) {
            if (pos == null) return
            paint.color = argb.toInt()
            paint.textSize = with(density) { sp.sp.toPx() }
            paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            nativeCanvas.drawText(text, pos.x, pos.y, paint)
        }

        val cardinals = listOf(
            Triple("N (0°)", 0.0, 0xFFFF5252L),
            Triple("NE", 45.0, 0xFF90CAF9L),
            Triple("E (90°)", 90.0, 0xFFE3F2FDL),
            Triple("SE", 135.0, 0xFF90CAF9L),
            Triple("S (180°)", 180.0, 0xFFE3F2FDL),
            Triple("SW", 225.0, 0xFF90CAF9L),
            Triple("W (270°)", 270.0, 0xFFE3F2FDL),
            Triple("NW", 315.0, 0xFF90CAF9L)
        )
        for ((txt, az, col) in cardinals) {
            drawTextLabel(txt, projectCelestial(az, -3.0), col, if (txt.contains("(")) 13f else 11f, txt.contains("("))
        }

        dailySun.hourlyMarkers.forEachIndexed { hour, pos ->
            if (!settings.showBelowHorizonPath && pos.apparentAltitudeDeg < -0.8) return@forEachIndexed
            projectCelestial(pos.azimuthDeg, pos.apparentAltitudeDeg)?.let { dot ->
                drawCircle(color = Color(0xF5FFF5CC), radius = 3.5.dp.toPx(), center = dot)
            }
            drawTextLabel(
                "${hour}:00",
                projectCelestial(pos.azimuthDeg, pos.apparentAltitudeDeg + 2.2),
                if (pos.apparentAltitudeDeg >= 0.0) 0xFFFFF3C4L else 0xFF9FA8DAL,
                11.5f,
                hour == 12
            )
        }

        if (visibility.showSunrise && dailySun.sunrise != null) {
            val t = dailySun.sunrise.instant.atZone(dailySun.zoneId).toLocalTime().format(timeFmt)
            drawTextLabel(
                "日の出 $t",
                projectCelestial(dailySun.sunrise.azimuthDeg, 5.2 - dailySun.horizonDipDeg),
                0xFFFFB74DL,
                12.5f,
                true
            )
        }
        if (visibility.showSunset && dailySun.sunset != null) {
            val t = dailySun.sunset.instant.atZone(dailySun.zoneId).toLocalTime().format(timeFmt)
            drawTextLabel(
                "日の入り $t",
                projectCelestial(dailySun.sunset.azimuthDeg, 5.2 - dailySun.horizonDipDeg),
                0xFFFF7043L,
                12.5f,
                true
            )
        }
        if (visibility.showCurrentSun) {
            val sun = dailySun.currentSun
            if (sun.apparentAltitudeDeg >= -0.833 - dailySun.horizonDipDeg || settings.showBelowHorizonPath) {
                val label = String.format(Locale.US, "太陽 %.1f° / %+.1f°", sun.azimuthDeg, sun.apparentAltitudeDeg)
                drawTextLabel(label, projectCelestial(sun.azimuthDeg, sun.apparentAltitudeDeg + 2.8), 0xFFFFE082L, 12f, true)
            }
        }
    }
}
