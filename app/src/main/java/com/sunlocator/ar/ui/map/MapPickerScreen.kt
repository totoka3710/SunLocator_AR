package com.sunlocator.ar.ui.map

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapType
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.rememberCameraPositionState
import com.sunlocator.ar.data.network.GeoEnrichmentResult
import com.sunlocator.ar.data.network.SearchLocationResult
import com.sunlocator.ar.domain.model.GeoLocation
import com.sunlocator.ar.ui.theme.CompassRed
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceSurfaceVariant
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Map Location Selection Screen per specification section 2.4:
 * - Google Maps SDK with tap-to-move AND center crosshair selection
 * - Auto-fetches elevation (Elevation API + cacheDir) & place name
 * - Supports place/coordinate search and switching back to live GPS location
 */
@Composable
fun MapPickerScreen(
    currentLocation: GeoLocation,
    previewInfo: GeoEnrichmentResult?,
    isPreviewLoading: Boolean,
    onCrosshairMoved: (Double, Double) -> Unit,
    onSearchPlace: suspend (String) -> SearchLocationResult?,
    onConfirmLocation: (Double, Double) -> Unit,
    onUseCurrentLocation: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val initialLatLng = remember(currentLocation.latitude, currentLocation.longitude) {
        LatLng(currentLocation.latitude, currentLocation.longitude)
    }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(initialLatLng, 14f)
    }

    var mapType by remember { mutableStateOf(MapType.HYBRID) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }

    val target = cameraPositionState.position.target

    // Auto-fetch cached/remote elevation & place name whenever crosshair settles
    LaunchedEffect(cameraPositionState.isMoving, target.latitude, target.longitude) {
        if (!cameraPositionState.isMoving) {
            onCrosshairMoved(target.latitude, target.longitude)
        }
    }

    fun executeSearch() {
        val q = searchQuery.trim()
        if (q.isEmpty()) return
        scope.launch {
            isSearching = true
            val result = onSearchPlace(q)
            isSearching = false
            if (result != null) {
                cameraPositionState.animate(
                    CameraUpdateFactory.newLatLngZoom(LatLng(result.latitude, result.longitude), 15f)
                )
            } else {
                Toast.makeText(context, "場所が見つかりませんでした: $q", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        GoogleMap(
            modifier = Modifier.fillMaxSize(),
            cameraPositionState = cameraPositionState,
            properties = MapProperties(mapType = mapType),
            uiSettings = MapUiSettings(
                zoomControlsEnabled = false,
                compassEnabled = true,
                myLocationButtonEnabled = false
            ),
            onMapClick = { tappedLatLng ->
                scope.launch {
                    cameraPositionState.animate(CameraUpdateFactory.newLatLng(tappedLatLng))
                }
            }
        )

        // Fixed Center Crosshair (tap map OR pan map to aim)
        Canvas(
            modifier = Modifier
                .size(48.dp)
                .align(Alignment.Center)
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = 13.dp.toPx()
            val arm = 22.dp.toPx()
            drawCircle(color = Color.Black.copy(alpha = 0.5f), radius = r + 1.5.dp.toPx(), center = Offset(cx, cy))
            drawCircle(
                color = CompassRed,
                radius = r,
                center = Offset(cx, cy),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
            )
            drawLine(CompassRed, Offset(cx - arm, cy), Offset(cx - r * 0.45f, cy), strokeWidth = 2.dp.toPx())
            drawLine(CompassRed, Offset(cx + r * 0.45f, cy), Offset(cx + arm, cy), strokeWidth = 2.dp.toPx())
            drawLine(CompassRed, Offset(cx, cy - arm), Offset(cx, cy - r * 0.45f), strokeWidth = 2.dp.toPx())
            drawLine(CompassRed, Offset(cx, cy + r * 0.45f), Offset(cx, cy + arm), strokeWidth = 2.dp.toPx())
            drawCircle(color = SolarGold, radius = 2.5.dp.toPx(), center = Offset(cx, cy))
        }

        // Top Search Bar + Map Layer Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("地名・ランドマーク・緯度,経度", fontSize = 13.sp, color = TextSecondary) },
                singleLine = true,
                trailingIcon = {
                    if (isSearching) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = SolarGold)
                    } else {
                        IconButton(onClick = ::executeSearch) {
                            Icon(Icons.Default.Search, contentDescription = "検索", tint = SolarGold)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { executeSearch() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = SpaceSurface.copy(alpha = 0.92f),
                    unfocusedContainerColor = SpaceSurface.copy(alpha = 0.88f),
                    focusedBorderColor = SolarGold,
                    unfocusedBorderColor = SpaceBorder,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )

            // Map layer cycle button (Hybrid -> Terrain -> Normal)
            IconButton(
                onClick = {
                    mapType = when (mapType) {
                        MapType.HYBRID -> MapType.TERRAIN
                        MapType.TERRAIN -> MapType.NORMAL
                        else -> MapType.HYBRID
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .background(SpaceSurface.copy(alpha = 0.92f), CircleShape)
                    .border(1.dp, SpaceBorder, CircleShape)
            ) {
                Icon(Icons.Default.Layers, contentDescription = "地図レイヤー切替", tint = SkyCyan)
            }
        }

        // Bottom Crosshair Info & Confirmation Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(SpaceSurface.copy(alpha = 0.95f))
                .border(0.5.dp, SpaceBorder)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = previewInfo?.placeName ?: "地点情報を取得中...",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val coordText = String.format(
                        Locale.US,
                        "緯度 %.5f  経度 %.5f",
                        target.latitude,
                        target.longitude
                    )
                    Text(text = coordText, color = TextSecondary, fontSize = 12.sp)
                }

                Column(horizontalAlignment = Alignment.End) {
                    if (isPreviewLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = SkyCyan)
                    } else {
                        val elevText = String.format(Locale.US, "標高 %.1f m", previewInfo?.elevationMeters ?: 0.0)
                        Text(text = elevText, color = SkyCyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = previewInfo?.localZoneId?.id ?: "",
                            color = TextSecondary,
                            fontSize = 10.5.sp
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onUseCurrentLocation,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SkyCyan),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("現在地に戻す", fontSize = 12.5.sp)
                }

                Button(
                    onClick = { onConfirmLocation(target.latitude, target.longitude) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SolarGold,
                        contentColor = Color(0xFF1A1200)
                    ),
                    modifier = Modifier.weight(1.25f)
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("この地点を選択", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}
