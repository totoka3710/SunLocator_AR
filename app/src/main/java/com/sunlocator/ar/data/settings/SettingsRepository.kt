package com.sunlocator.ar.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.TimezoneMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "sunlocator_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val TIMEZONE_MODE = stringPreferencesKey("timezone_mode")
        val SHOW_BELOW_HORIZON = booleanPreferencesKey("show_below_horizon")
        val SHOW_SOLSTICE_PATHS = booleanPreferencesKey("show_solstice_paths")
        val ENABLE_ELEVATION_DIP = booleanPreferencesKey("enable_elevation_dip")
        val AR_SPHERE_RADIUS = floatPreferencesKey("ar_sphere_radius_meters")
        val ENABLE_AR_OCCLUSION = booleanPreferencesKey("enable_ar_occlusion")
        val ENABLE_AUTO_GROUND_DETECTION = booleanPreferencesKey("enable_auto_ground_detection")
        val MANUAL_CAMERA_HEIGHT = floatPreferencesKey("manual_camera_height_meters")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val tzMode = runCatching {
            TimezoneMode.valueOf(prefs[Keys.TIMEZONE_MODE] ?: TimezoneMode.DEVICE_SYSTEM.name)
        }.getOrDefault(TimezoneMode.DEVICE_SYSTEM)

        AppSettings(
            timezoneMode = tzMode,
            showBelowHorizonPath = prefs[Keys.SHOW_BELOW_HORIZON] ?: false,
            showSolsticePaths = prefs[Keys.SHOW_SOLSTICE_PATHS] ?: false,
            enableElevationDipCorrection = prefs[Keys.ENABLE_ELEVATION_DIP] ?: true,
            arSphereRadiusMeters = CoordinateMath.quantizeArSphereRadiusMeters(
                prefs[Keys.AR_SPHERE_RADIUS] ?: 10_000f
            ),
            enableArOcclusion = prefs[Keys.ENABLE_AR_OCCLUSION] ?: true,
            enableAutoGroundDetection = prefs[Keys.ENABLE_AUTO_GROUND_DETECTION] ?: true,
            manualCameraHeightMeters = CoordinateMath.quantizeCameraHeightMeters(
                prefs[Keys.MANUAL_CAMERA_HEIGHT] ?: CoordinateMath.DEFAULT_CAMERA_HEIGHT_METERS
            )
        )
    }

    suspend fun setTimezoneMode(mode: TimezoneMode) {
        context.settingsDataStore.edit { it[Keys.TIMEZONE_MODE] = mode.name }
    }

    suspend fun setShowBelowHorizonPath(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SHOW_BELOW_HORIZON] = enabled }
    }

    suspend fun setShowSolsticePaths(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SHOW_SOLSTICE_PATHS] = enabled }
    }

    suspend fun setEnableElevationDipCorrection(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ENABLE_ELEVATION_DIP] = enabled }
    }

    suspend fun setArSphereRadiusMeters(radiusMeters: Float) {
        context.settingsDataStore.edit {
            it[Keys.AR_SPHERE_RADIUS] = CoordinateMath.quantizeArSphereRadiusMeters(radiusMeters)
        }
    }

    suspend fun setEnableArOcclusion(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ENABLE_AR_OCCLUSION] = enabled }
    }

    suspend fun setEnableAutoGroundDetection(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ENABLE_AUTO_GROUND_DETECTION] = enabled }
    }

    suspend fun setManualCameraHeightMeters(heightMeters: Float) {
        val quantized = CoordinateMath.quantizeCameraHeightMeters(heightMeters)
        context.settingsDataStore.edit { it[Keys.MANUAL_CAMERA_HEIGHT] = quantized }
    }
}
