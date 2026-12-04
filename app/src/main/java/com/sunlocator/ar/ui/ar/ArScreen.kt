package com.sunlocator.ar.ui.ar

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.ArTelemetry
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.domain.model.GeoLocation
import com.sunlocator.ar.domain.model.LocationSource
import com.sunlocator.ar.domain.model.NetworkType
import com.sunlocator.ar.domain.model.SolsticePaths

/**
 * Main Screen 2: First-Person AR View (spec section 2.3).
 * Automatically switches mode based on observation location source:
 * - CURRENT_LOCATION -> Live Camera AR (ARCore VIO/Geospatial/Depth + Multi-Lens Camera2 dynamic FOV)
 * - MAP_SELECTED     -> Google Street View 360° AR (Cellular warning + Navigation lock + Virtual grid fallback)
 */
@Composable
fun ArScreen(
    location: GeoLocation,
    dailySun: DailySunData,
    solsticePaths: SolsticePaths,
    visibility: CardVisibility,
    settings: AppSettings,
    orientation: DeviceOrientation,
    arTelemetry: ArTelemetry,
    networkType: NetworkType,
    isCellularWithoutWifi: () -> Boolean,
    onUpdateArTelemetry: ((ArTelemetry) -> ArTelemetry) -> Unit,
    onAdjustManualAzimuthOffset: (Float) -> Unit,
    onResetManualAzimuthOffset: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (location.source) {
        LocationSource.CURRENT_LOCATION -> {
            CameraArView(
                dailySun = dailySun,
                solsticePaths = solsticePaths,
                visibility = visibility,
                settings = settings,
                orientation = orientation,
                arTelemetry = arTelemetry,
                onUpdateArTelemetry = onUpdateArTelemetry,
                onAdjustManualAzimuthOffset = onAdjustManualAzimuthOffset,
                onResetManualAzimuthOffset = onResetManualAzimuthOffset,
                modifier = modifier
            )
        }

        LocationSource.MAP_SELECTED -> {
            StreetViewArView(
                location = location,
                dailySun = dailySun,
                solsticePaths = solsticePaths,
                visibility = visibility,
                settings = settings,
                orientation = orientation,
                arTelemetry = arTelemetry,
                networkType = networkType,
                isCellularWithoutWifi = isCellularWithoutWifi,
                onAdjustManualAzimuthOffset = onAdjustManualAzimuthOffset,
                onResetManualAzimuthOffset = onResetManualAzimuthOffset,
                modifier = modifier
            )
        }
    }
}
