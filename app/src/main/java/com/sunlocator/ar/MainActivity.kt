package com.sunlocator.ar

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sunlocator.ar.domain.model.AppScreen
import com.sunlocator.ar.ui.MainViewModel
import com.sunlocator.ar.ui.ar.ArScreen
import com.sunlocator.ar.ui.compass.Compass3DScreen
import com.sunlocator.ar.ui.components.AppNavigationDrawerContent
import com.sunlocator.ar.ui.components.BottomSunControlPanel
import com.sunlocator.ar.ui.components.CommonHeaderBar
import com.sunlocator.ar.ui.components.CompassCalibrationDialog
import com.sunlocator.ar.ui.map.MapPickerScreen
import com.sunlocator.ar.ui.settings.SettingsScreen
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceVoid
import com.sunlocator.ar.ui.theme.SunLocatorTheme
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SunLocatorTheme {
                SunLocatorRootApp()
            }
        }
    }
}

@Composable
fun SunLocatorRootApp(
    viewModel: MainViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val apiKeyState by viewModel.apiKeyState.collectAsStateWithLifecycle()
    val dailySun by viewModel.dailySunData.collectAsStateWithLifecycle()
    val solsticePaths by viewModel.solsticePaths.collectAsStateWithLifecycle()
    val orientation by viewModel.orientation.collectAsStateWithLifecycle()
    val arTelemetry by viewModel.arTelemetry.collectAsStateWithLifecycle()
    val networkType by viewModel.networkType.collectAsStateWithLifecycle()

    var showMissingApiKeyPrompt by remember { mutableStateOf(!apiKeyState.isConfigured) }

    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        hasLocationPermission = granted
        if (granted) {
            viewModel.onLocationPermissionGranted()
        }
    }

    // Request location permission on startup if missing
    LaunchedEffect(Unit) {
        if (hasLocationPermission) {
            viewModel.onLocationPermissionGranted()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    // Bind device attitude/magnetic sensors to activity lifecycle
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.startSensors()
                Lifecycle.Event.ON_PAUSE -> viewModel.stopSensors()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopSensors()
        }
    }

    // Surface transient Toast status feedback
    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage
        if (msg != null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.consumeStatusMessage()
        }
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    // System Back Gesture hierarchical navigation:
    // - Compass 3D & AR View are parallel top-level screens (Back exits/backgrounds app directly)
    // - Open Drawer, Calibration Dialog, Settings, or Map Picker returns to the previous main screen
    val isSubScreen = uiState.currentScreen == AppScreen.SETTINGS ||
        uiState.currentScreen == AppScreen.MAP_PICKER
    BackHandler(enabled = uiState.showCalibrationDialog || drawerState.isOpen || isSubScreen) {
        when {
            uiState.showCalibrationDialog -> viewModel.dismissCalibrationDialog()
            drawerState.isOpen -> scope.launch { drawerState.close() }
            isSubScreen -> viewModel.navigateBackToMain()
        }
    }

    // Disable edge swipe on Map & 3D Compass so map panning and dome rotation never accidentally pull drawer
    val gesturesEnabled = drawerState.isOpen || uiState.currentScreen == AppScreen.SETTINGS

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = gesturesEnabled,
        drawerContent = {
            AppNavigationDrawerContent(
                currentScreen = uiState.currentScreen,
                locationSource = uiState.location.source,
                onSelectScreen = { screen ->
                    scope.launch { drawerState.close() }
                    viewModel.navigateTo(screen)
                }
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SpaceVoid)
        ) {
            // Common Header UI across all screens
            CommonHeaderBar(
                location = uiState.location,
                activeZoneId = uiState.activeZoneId,
                orientation = orientation,
                manualAzimuthOffsetDeg = arTelemetry.manualAzimuthOffsetDeg,
                isRefreshing = uiState.isRefreshing,
                onMenuClick = { scope.launch { drawerState.open() } },
                onRefreshClick = {
                    if (!hasLocationPermission) {
                        locationPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                    viewModel.refreshGpsAndCompass(hasLocationPermission)
                }
            )

            // Main content area
            Box(modifier = Modifier.weight(1f)) {
                when (uiState.currentScreen) {
                    AppScreen.COMPASS_3D -> {
                        Compass3DScreen(
                            dailySun = dailySun,
                            solsticePaths = solsticePaths,
                            visibility = uiState.cardVisibility,
                            settings = uiState.settings,
                            orientation = orientation,
                            manualAzimuthOffsetDeg = arTelemetry.manualAzimuthOffsetDeg,
                            isCompassSyncEnabled = uiState.isCompassSyncEnabled,
                            onToggleCompassSync = viewModel::toggleCompassSync,
                            onThreeFingerLongPress = viewModel::openCalibrationDialog
                        )
                    }

                    AppScreen.AR_VIEW -> {
                        ArScreen(
                            location = uiState.location,
                            dailySun = dailySun,
                            solsticePaths = solsticePaths,
                            visibility = uiState.cardVisibility,
                            settings = uiState.settings,
                            orientation = orientation,
                            arTelemetry = arTelemetry,
                            networkType = networkType,
                            isCellularWithoutWifi = viewModel::isCellularWithoutWifi,
                            onUpdateArTelemetry = viewModel::updateArTelemetry,
                            onAdjustManualAzimuthOffset = viewModel::adjustManualAzimuthOffset,
                            onResetManualAzimuthOffset = viewModel::resetManualAzimuthOffset
                        )
                    }

                    AppScreen.MAP_PICKER -> {
                        MapPickerScreen(
                            currentLocation = uiState.location,
                            previewInfo = uiState.mapPreviewInfo,
                            isPreviewLoading = uiState.isMapPreviewLoading,
                            onCrosshairMoved = viewModel::previewMapCrosshair,
                            onSearchPlace = viewModel::searchMapPlace,
                            onConfirmLocation = viewModel::confirmMapLocation,
                            onUseCurrentLocation = {
                                viewModel.switchToCurrentLocation(hasLocationPermission)
                            }
                        )
                    }

                    AppScreen.SETTINGS -> {
                        SettingsScreen(
                            settings = uiState.settings,
                            apiKeyState = apiKeyState,
                            currentElevationMeters = uiState.location.elevationMeters,
                            onTimezoneModeChanged = viewModel::setTimezoneMode,
                            onShowBelowHorizonChanged = viewModel::setShowBelowHorizonPath,
                            onShowSolsticePathsChanged = viewModel::setShowSolsticePaths,
                            onEnableElevationDipChanged = viewModel::setEnableElevationDipCorrection,
                            onArSphereRadiusChanged = viewModel::setArSphereRadiusMeters,
                            onEnableArOcclusionChanged = viewModel::setEnableArOcclusion,
                            onEnableAutoGroundDetectionChanged = viewModel::setEnableAutoGroundDetection,
                            onManualCameraHeightChanged = viewModel::setManualCameraHeightMeters,
                            onSaveCustomApiKey = viewModel::saveCustomApiKey,
                            onClearCustomApiKey = viewModel::clearCustomApiKey,
                            onNavigateBack = viewModel::navigateBackToMain
                        )
                    }
                }
            }

            // Shared Bottom Data Cards & 24h Time Slider on 3D Compass and AR Views
            if (uiState.currentScreen == AppScreen.COMPASS_3D || uiState.currentScreen == AppScreen.AR_VIEW) {
                BottomSunControlPanel(
                    dailySun = dailySun,
                    selectedDate = uiState.selectedDate,
                    selectedTime = uiState.selectedTime,
                    visibility = uiState.cardVisibility,
                    onToggleSunrise = viewModel::toggleSunriseVisibility,
                    onToggleCurrentSun = viewModel::toggleCurrentSunVisibility,
                    onToggleSunset = viewModel::toggleSunsetVisibility,
                    onJumpToSunrise = viewModel::jumpToSunrise,
                    onJumpToSolarNoon = viewModel::jumpToSolarNoon,
                    onJumpToSunset = viewModel::jumpToSunset,
                    onDateSelected = viewModel::setSelectedDate,
                    onTimeSelected = viewModel::setSelectedTime,
                    onSliderMinutesChanged = viewModel::setTimeMinutesOfDay,
                    onResetToNow = viewModel::resetToNow
                )
            }
        }
    }

    // 3-Finger Long Press Compass Calibration Dialog
    if (uiState.showCalibrationDialog) {
        CompassCalibrationDialog(
            orientation = orientation,
            onResetSensors = { viewModel.refreshGpsAndCompass(hasLocationPermission) },
            onDismiss = viewModel::dismissCalibrationDialog
        )
    }

    // Startup prompt when built with DUMMY_KEY and no in-app API key has been configured yet
    if (showMissingApiKeyPrompt && !apiKeyState.isConfigured) {
        AlertDialog(
            onDismissRequest = { showMissingApiKeyPrompt = false },
            containerColor = SpaceSurface,
            title = {
                Text(
                    text = "Google Maps API キーが未設定です",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "マップ位置選択・標高自動取得・ストリートビューAR・ARCore VPSを利用するには、設定画面からご自身の Google Maps API キーを入力してください（3Dコンパスビューはそのまま利用できます）。",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMissingApiKeyPrompt = false
                        viewModel.navigateTo(AppScreen.SETTINGS)
                    }
                ) {
                    Text("設定画面で入力", color = SolarGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showMissingApiKeyPrompt = false }) {
                    Text("あとで", color = TextSecondary)
                }
            }
        )
    }
}
