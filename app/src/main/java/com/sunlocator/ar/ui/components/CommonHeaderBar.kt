package com.sunlocator.ar.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.domain.model.GeoLocation
import com.sunlocator.ar.domain.model.LocationSource
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Common Header UI per specification section 2.1:
 * - Left: Hamburger menu button
 * - Center: Selected location name, active timezone, elevation, current device orientation (True North azimuth & pitch)
 * - Right: GPS & Compass immediate refresh button
 */
@Composable
fun CommonHeaderBar(
    location: GeoLocation,
    activeZoneId: ZoneId,
    orientation: DeviceOrientation,
    manualAzimuthOffsetDeg: Float,
    isRefreshing: Boolean,
    onMenuClick: () -> Unit,
    onRefreshClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val zoneOffsetStr = activeZoneId.rules.getOffset(Instant.now()).id.let {
        if (it == "Z") "UTC+0" else "UTC$it"
    }
    val zoneShort = activeZoneId.id.substringAfterLast('/')
    val effectiveAzimuthDeg = CoordinateMath.normalizeAzimuth(
        orientation.trueAzimuthDeg - manualAzimuthOffsetDeg
    )
    val cardinal = CoordinateMath.azimuthToCardinalJp(effectiveAzimuthDeg.toDouble())
    val orientText = String.format(
        Locale.US,
        "真北 %05.1f°(%s)  仰角 %+05.1f°",
        effectiveAzimuthDeg,
        cardinal,
        orientation.pitchDeg
    )
    val metaText = String.format(
        Locale.US,
        "%s(%s) ・ 標高 %.0fm",
        zoneShort,
        zoneOffsetStr,
        location.elevationMeters
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(SpaceSurface.copy(alpha = 0.90f))
            .statusBarsPadding()
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: Hamburger menu
        IconButton(onClick = onMenuClick) {
            Icon(
                imageVector = Icons.Default.Menu,
                contentDescription = "メニューを開く",
                tint = TextPrimary
            )
        }

        // Center: Location, TZ, Elevation, Device True-North Azimuth/Pitch
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                val badgeColor = if (location.source == LocationSource.CURRENT_LOCATION) SkyCyan else SolarGold
                val badgeText = if (location.source == LocationSource.CURRENT_LOCATION) "現在地" else "マップ"
                Text(
                    text = badgeText,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                    modifier = Modifier
                        .border(1.dp, badgeColor.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = location.placeName,
                    color = TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = metaText,
                color = TextSecondary,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = orientText,
                color = SolarGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Right: GPS & Compass Refresh Button
        IconButton(
            onClick = onRefreshClick,
            enabled = !isRefreshing
        ) {
            if (isRefreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = SkyCyan,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = Icons.Default.MyLocation,
                    contentDescription = "GPS・コンパスを再取得",
                    tint = SkyCyan
                )
            }
        }
    }
}
