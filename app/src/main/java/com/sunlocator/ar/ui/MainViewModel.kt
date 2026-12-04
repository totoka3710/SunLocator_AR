package com.sunlocator.ar.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sunlocator.ar.data.cache.LocationDataCache
import com.sunlocator.ar.data.location.LocationTracker
import com.sunlocator.ar.data.network.GeoEnrichmentResult
import com.sunlocator.ar.data.network.GoogleGeoApiClient
import com.sunlocator.ar.data.network.NetworkMonitor
import com.sunlocator.ar.data.network.SearchLocationResult
import com.sunlocator.ar.data.sensor.DeviceOrientationTracker
import com.sunlocator.ar.data.settings.ApiKeyState
import com.sunlocator.ar.data.settings.ApiKeyStorage
import com.sunlocator.ar.data.settings.SettingsRepository
import com.sunlocator.ar.domain.astronomy.SolarCalculator
import com.sunlocator.ar.domain.model.AppScreen
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.ArTelemetry
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.domain.model.GeoLocation
import com.sunlocator.ar.domain.model.LocationSource
import com.sunlocator.ar.domain.model.NetworkType
import com.sunlocator.ar.domain.model.SolsticePaths
import com.sunlocator.ar.domain.model.TimezoneMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

data class MainUiState(
    val currentScreen: AppScreen = AppScreen.COMPASS_3D,
    val previousMainScreen: AppScreen = AppScreen.COMPASS_3D,
    val location: GeoLocation = DEFAULT_TOKYO_LOCATION,
    val selectedDate: LocalDate = LocalDate.now(),
    val selectedTime: LocalTime = LocalTime.now().withSecond(0).withNano(0),
    val cardVisibility: CardVisibility = CardVisibility(),
    val settings: AppSettings = AppSettings(),
    val isCompassSyncEnabled: Boolean = true,
    val showCalibrationDialog: Boolean = false,
    val isRefreshing: Boolean = false,
    val statusMessage: String? = null,
    val mapPreviewInfo: GeoEnrichmentResult? = null,
    val isMapPreviewLoading: Boolean = false
) {
    val activeZoneId: ZoneId
        get() = when (settings.timezoneMode) {
            TimezoneMode.DEVICE_SYSTEM -> ZoneId.systemDefault()
            TimezoneMode.LOCATION_LOCAL -> location.localZoneId
        }

    companion object {
        val DEFAULT_TOKYO_LOCATION = GeoLocation(
            latitude = 35.6812,
            longitude = 139.7671,
            elevationMeters = 4.0,
            placeName = "東京都千代田区（初期位置）",
            localZoneId = ZoneId.of("Asia/Tokyo"),
            source = LocationSource.CURRENT_LOCATION
        )
    }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application)
    private val apiKeyStorage = ApiKeyStorage(application)
    private val locationCache = LocationDataCache(application)
    private val geoApiClient = GoogleGeoApiClient(application, locationCache, apiKeyStorage)
    private val locationTracker = LocationTracker(application)
    val orientationTracker = DeviceOrientationTracker(application)
    val networkMonitor = NetworkMonitor(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    val apiKeyState: StateFlow<ApiKeyState> = apiKeyStorage.state
    val orientation: StateFlow<DeviceOrientation> = orientationTracker.orientation
    val networkType: StateFlow<NetworkType> = networkMonitor.networkType

    private val _arTelemetry = MutableStateFlow(ArTelemetry())
    val arTelemetry: StateFlow<ArTelemetry> = _arTelemetry.asStateFlow()

    private var mapPreviewJob: Job? = null

    /**
     * Reactive high-precision daily astronomical calculation (runs on Default dispatcher).
     */
    val dailySunData: StateFlow<DailySunData> = _uiState
        .combine(settingsRepo.settingsFlow) { ui, settings ->
            val zone = when (settings.timezoneMode) {
                TimezoneMode.DEVICE_SYSTEM -> ZoneId.systemDefault()
                TimezoneMode.LOCATION_LOCAL -> ui.location.localZoneId
            }
            SolarCalculator.calculateDailySunData(
                date = ui.selectedDate,
                selectedTime = ui.selectedTime,
                zoneId = zone,
                latitudeDeg = ui.location.latitude,
                longitudeDeg = ui.location.longitude,
                elevationMeters = ui.location.elevationMeters,
                enableElevationDipCorrection = settings.enableElevationDipCorrection
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = SolarCalculator.calculateDailySunData(
                date = LocalDate.now(),
                selectedTime = LocalTime.now().withSecond(0).withNano(0),
                zoneId = ZoneId.systemDefault(),
                latitudeDeg = MainUiState.DEFAULT_TOKYO_LOCATION.latitude,
                longitudeDeg = MainUiState.DEFAULT_TOKYO_LOCATION.longitude,
                elevationMeters = MainUiState.DEFAULT_TOKYO_LOCATION.elevationMeters,
                enableElevationDipCorrection = true
            )
        )

    /**
     * Reactive Summer & Winter Solstice reference paths.
     */
    val solsticePaths: StateFlow<SolsticePaths> = _uiState
        .combine(settingsRepo.settingsFlow) { ui, settings ->
            val zone = when (settings.timezoneMode) {
                TimezoneMode.DEVICE_SYSTEM -> ZoneId.systemDefault()
                TimezoneMode.LOCATION_LOCAL -> ui.location.localZoneId
            }
            SolarCalculator.calculateSolsticePaths(
                year = ui.selectedDate.year,
                zoneId = zone,
                latitudeDeg = ui.location.latitude,
                longitudeDeg = ui.location.longitude
            )
        }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Lazily,
            initialValue = SolarCalculator.calculateSolsticePaths(
                year = LocalDate.now().year,
                zoneId = ZoneId.systemDefault(),
                latitudeDeg = MainUiState.DEFAULT_TOKYO_LOCATION.latitude,
                longitudeDeg = MainUiState.DEFAULT_TOKYO_LOCATION.longitude
            )
        )

    init {
        networkMonitor.start()
        orientationTracker.updateGeomagneticLocation(
            latitude = MainUiState.DEFAULT_TOKYO_LOCATION.latitude,
            longitude = MainUiState.DEFAULT_TOKYO_LOCATION.longitude,
            elevationMeters = MainUiState.DEFAULT_TOKYO_LOCATION.elevationMeters
        )

        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { savedSettings ->
                _uiState.update { it.copy(settings = savedSettings) }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        orientationTracker.stop()
        networkMonitor.stop()
    }

    fun startSensors() = orientationTracker.start()
    fun stopSensors() = orientationTracker.stop()

    fun navigateTo(screen: AppScreen) {
        _uiState.update { current ->
            val prevMain = if (current.currentScreen == AppScreen.COMPASS_3D || current.currentScreen == AppScreen.AR_VIEW) {
                current.currentScreen
            } else {
                current.previousMainScreen
            }
            current.copy(currentScreen = screen, previousMainScreen = prevMain)
        }
    }

    fun navigateBackToMain() {
        _uiState.update { it.copy(currentScreen = it.previousMainScreen) }
    }

    /**
     * Header top-right button: immediately re-acquires GNSS location + elevation + place name
     * and resets attitude & magnetic sensors.
     */
    fun refreshGpsAndCompass(hasLocationPermission: Boolean) {
        orientationTracker.reset()
        _arTelemetry.update { it.copy(manualAzimuthOffsetDeg = 0f) }

        if (!hasLocationPermission) {
            emitStatus("姿勢・磁気センサーをリセットしました（位置情報権限なし）")
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                val fix = locationTracker.fetchFreshLocation()
                if (fix != null) {
                    val immediateElev = fix.altitudeMeters ?: _uiState.value.location.elevationMeters
                    _uiState.update { state ->
                        state.copy(
                            location = state.location.copy(
                                latitude = fix.latitude,
                                longitude = fix.longitude,
                                elevationMeters = immediateElev,
                                source = LocationSource.CURRENT_LOCATION,
                                accuracyMeters = fix.accuracyMeters
                            )
                        )
                    }
                    orientationTracker.updateGeomagneticLocation(
                        latitude = fix.latitude,
                        longitude = fix.longitude,
                        elevationMeters = immediateElev
                    )

                    val enriched = geoApiClient.enrichLocation(
                        latitude = fix.latitude,
                        longitude = fix.longitude,
                        fallbackElevationMeters = immediateElev
                    )
                    _uiState.update { state ->
                        state.copy(
                            location = GeoLocation(
                                latitude = fix.latitude,
                                longitude = fix.longitude,
                                elevationMeters = enriched.elevationMeters,
                                placeName = enriched.placeName,
                                localZoneId = enriched.localZoneId,
                                source = LocationSource.CURRENT_LOCATION,
                                accuracyMeters = fix.accuracyMeters
                            )
                        )
                    }
                    orientationTracker.updateGeomagneticLocation(
                        latitude = fix.latitude,
                        longitude = fix.longitude,
                        elevationMeters = enriched.elevationMeters
                    )
                    emitStatus("GPS・標高・コンパスを更新しました")
                } else {
                    emitStatus("コンパスをリセットしました（GPS測位待機中）")
                }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun onLocationPermissionGranted() {
        if (_uiState.value.location.source == LocationSource.CURRENT_LOCATION) {
            refreshGpsAndCompass(hasLocationPermission = true)
        }
    }

    fun previewMapCrosshair(latitude: Double, longitude: Double) {
        mapPreviewJob?.cancel()
        mapPreviewJob = viewModelScope.launch {
            _uiState.update { it.copy(isMapPreviewLoading = true) }
            delay(350L) // Debounce pan gestures to minimize API calls
            val enriched = geoApiClient.enrichLocation(latitude, longitude, fallbackElevationMeters = 0.0)
            _uiState.update {
                it.copy(mapPreviewInfo = enriched, isMapPreviewLoading = false)
            }
        }
    }

    suspend fun searchMapPlace(query: String): SearchLocationResult? {
        return geoApiClient.searchPlace(query)
    }

    fun confirmMapLocation(latitude: Double, longitude: Double) {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            val enriched = geoApiClient.enrichLocation(latitude, longitude, fallbackElevationMeters = 0.0)
            val newLocation = GeoLocation(
                latitude = latitude,
                longitude = longitude,
                elevationMeters = enriched.elevationMeters,
                placeName = enriched.placeName,
                localZoneId = enriched.localZoneId,
                source = LocationSource.MAP_SELECTED
            )
            orientationTracker.updateGeomagneticLocation(
                latitude = newLocation.latitude,
                longitude = newLocation.longitude,
                elevationMeters = newLocation.elevationMeters
            )
            _uiState.update { state ->
                state.copy(
                    location = newLocation,
                    isRefreshing = false,
                    currentScreen = state.previousMainScreen
                )
            }
            emitStatus("観測地点を「${enriched.placeName}」に設定しました")
        }
    }

    fun switchToCurrentLocation(hasLocationPermission: Boolean) {
        _uiState.update { state ->
            state.copy(
                location = state.location.copy(source = LocationSource.CURRENT_LOCATION),
                currentScreen = state.previousMainScreen
            )
        }
        refreshGpsAndCompass(hasLocationPermission)
    }

    // ---- Date / Time controls ----

    fun setSelectedDate(date: LocalDate) {
        _uiState.update { it.copy(selectedDate = date) }
        val loc = _uiState.value.location
        val millis = ZonedDateTime.of(date, _uiState.value.selectedTime, _uiState.value.activeZoneId)
            .toInstant().toEpochMilli()
        orientationTracker.updateGeomagneticLocation(loc.latitude, loc.longitude, loc.elevationMeters, millis)
    }

    fun setSelectedTime(time: LocalTime) {
        _uiState.update { it.copy(selectedTime = time.withSecond(0).withNano(0)) }
    }

    fun setTimeMinutesOfDay(minutes: Int) {
        val clamped = minutes.coerceIn(0, 1439)
        setSelectedTime(LocalTime.of(clamped / 60, clamped % 60))
    }

    fun resetToNow() {
        val zone = _uiState.value.activeZoneId
        val now = ZonedDateTime.now(zone)
        _uiState.update {
            it.copy(
                selectedDate = now.toLocalDate(),
                selectedTime = now.toLocalTime().withSecond(0).withNano(0)
            )
        }
    }

    // ---- Bottom Data Card interactions ----

    fun toggleSunriseVisibility() {
        _uiState.update { it.copy(cardVisibility = it.cardVisibility.copy(showSunrise = !it.cardVisibility.showSunrise)) }
    }

    fun toggleCurrentSunVisibility() {
        _uiState.update { it.copy(cardVisibility = it.cardVisibility.copy(showCurrentSun = !it.cardVisibility.showCurrentSun)) }
    }

    fun toggleSunsetVisibility() {
        _uiState.update { it.copy(cardVisibility = it.cardVisibility.copy(showSunset = !it.cardVisibility.showSunset)) }
    }

    fun jumpToSunrise() {
        val sunrise = dailySunData.value.sunrise
        if (sunrise != null) {
            val zdt = sunrise.instant.atZone(_uiState.value.activeZoneId)
            _uiState.update { it.copy(selectedTime = zdt.toLocalTime().withNano(0)) }
            emitStatus("日の出時刻へ移動しました")
        } else {
            emitStatus("この日の日の出はありません")
        }
    }

    fun jumpToSolarNoon() {
        val noon = dailySunData.value.solarNoon
        val zdt = noon.instant.atZone(_uiState.value.activeZoneId)
        _uiState.update { it.copy(selectedTime = zdt.toLocalTime().withNano(0)) }
        emitStatus("南中時刻へ移動しました")
    }

    fun jumpToSunset() {
        val sunset = dailySunData.value.sunset
        if (sunset != null) {
            val zdt = sunset.instant.atZone(_uiState.value.activeZoneId)
            _uiState.update { it.copy(selectedTime = zdt.toLocalTime().withNano(0)) }
            emitStatus("日の入り時刻へ移動しました")
        } else {
            emitStatus("この日の日の入りはありません")
        }
    }

    // ---- 3D Compass gestures ----

    fun toggleCompassSync(): Boolean {
        var newValue = true
        _uiState.update {
            newValue = !it.isCompassSyncEnabled
            it.copy(isCompassSyncEnabled = newValue)
        }
        return newValue
    }

    fun openCalibrationDialog() {
        _uiState.update { it.copy(showCalibrationDialog = true) }
    }

    fun dismissCalibrationDialog() {
        _uiState.update { it.copy(showCalibrationDialog = false) }
    }

    // ---- Settings ----

    fun setTimezoneMode(mode: TimezoneMode) {
        viewModelScope.launch { settingsRepo.setTimezoneMode(mode) }
    }

    fun setShowBelowHorizonPath(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowBelowHorizonPath(enabled) }
    }

    fun setShowSolsticePaths(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setShowSolsticePaths(enabled) }
    }

    fun setEnableElevationDipCorrection(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setEnableElevationDipCorrection(enabled) }
    }

    fun setArSphereRadiusMeters(radiusMeters: Float) {
        viewModelScope.launch { settingsRepo.setArSphereRadiusMeters(radiusMeters) }
    }

    fun setEnableArOcclusion(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setEnableArOcclusion(enabled) }
    }

    fun setEnableAutoGroundDetection(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setEnableAutoGroundDetection(enabled) }
    }

    fun setManualCameraHeightMeters(heightMeters: Float) {
        viewModelScope.launch { settingsRepo.setManualCameraHeightMeters(heightMeters) }
    }

    fun saveCustomApiKey(key: String) {
        apiKeyStorage.saveCustomApiKey(key)
        emitStatus("APIキーを暗号化保存しました")
    }

    fun clearCustomApiKey() {
        apiKeyStorage.clearCustomApiKey()
        emitStatus("カスタムAPIキーを削除しデフォルトへ戻しました")
    }

    // ---- AR Telemetry & Fine-Tuning ----

    fun updateArTelemetry(transform: (ArTelemetry) -> ArTelemetry) {
        _arTelemetry.update(transform)
    }

    fun adjustManualAzimuthOffset(deltaDeg: Float) {
        _arTelemetry.update {
            val next = (it.manualAzimuthOffsetDeg + deltaDeg).coerceIn(-45f, 45f)
            it.copy(manualAzimuthOffsetDeg = next)
        }
    }

    fun resetManualAzimuthOffset() {
        _arTelemetry.update { it.copy(manualAzimuthOffsetDeg = 0f) }
    }

    fun isCellularWithoutWifi(): Boolean = networkMonitor.isCellularWithoutWifi()

    fun consumeStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun emitStatus(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }
}
