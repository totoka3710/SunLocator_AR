package com.sunlocator.ar.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sunlocator.ar.domain.model.AppScreen
import com.sunlocator.ar.domain.model.LocationSource
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceSurfaceVariant
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary

/**
 * Navigation Drawer per specification section 2.1:
 * 1. 3Dコンパスビュー（俯瞰モード）
 * 2. ARビュー（カメラAR / ストリートビューAR）
 * 3. マップ位置選択
 * 4. 設定
 */
@Composable
fun AppNavigationDrawerContent(
    currentScreen: AppScreen,
    locationSource: LocationSource,
    onSelectScreen: (AppScreen) -> Unit
) {
    ModalDrawerSheet(
        modifier = Modifier.width(292.dp),
        drawerContainerColor = SpaceSurface,
        drawerContentColor = TextPrimary
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)) {
            Text(
                text = "SunLocator AR",
                color = SolarGold,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "高精度太陽位置予測・ARロケハン",
                color = TextSecondary,
                fontSize = 12.sp
            )
        }

        HorizontalDivider(color = SpaceBorder)
        Spacer(modifier = Modifier.height(10.dp))

        val itemColors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = SpaceSurfaceVariant,
            selectedIconColor = SolarGold,
            selectedTextColor = SolarGold,
            unselectedIconColor = TextSecondary,
            unselectedTextColor = TextPrimary
        )

        NavigationDrawerItem(
            icon = { Icon(Icons.Default.Explore, contentDescription = null) },
            label = {
                Column {
                    Text("3Dコンパスビュー", fontWeight = FontWeight.SemiBold)
                    Text("俯瞰ドームモード", fontSize = 11.sp, color = TextSecondary)
                }
            },
            selected = currentScreen == AppScreen.COMPASS_3D,
            onClick = { onSelectScreen(AppScreen.COMPASS_3D) },
            colors = itemColors,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )

        val arSubtitle = if (locationSource == LocationSource.CURRENT_LOCATION) {
            "現在地：カメラAR"
        } else {
            "マップ地点：ストリートビューAR"
        }
        NavigationDrawerItem(
            icon = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
            label = {
                Column {
                    Text("ARビュー", fontWeight = FontWeight.SemiBold)
                    Text(arSubtitle, fontSize = 11.sp, color = SkyCyan)
                }
            },
            selected = currentScreen == AppScreen.AR_VIEW,
            onClick = { onSelectScreen(AppScreen.AR_VIEW) },
            colors = itemColors,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )

        NavigationDrawerItem(
            icon = { Icon(Icons.Default.Map, contentDescription = null) },
            label = {
                Column {
                    Text("マップ位置選択", fontWeight = FontWeight.SemiBold)
                    Text("任意の観測地点・標高を取得", fontSize = 11.sp, color = TextSecondary)
                }
            },
            selected = currentScreen == AppScreen.MAP_PICKER,
            onClick = { onSelectScreen(AppScreen.MAP_PICKER) },
            colors = itemColors,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = SpaceBorder)
        Spacer(modifier = Modifier.height(8.dp))

        NavigationDrawerItem(
            icon = { Icon(Icons.Default.Settings, contentDescription = null) },
            label = { Text("設定", fontWeight = FontWeight.SemiBold) },
            selected = currentScreen == AppScreen.SETTINGS,
            onClick = { onSelectScreen(AppScreen.SETTINGS) },
            colors = itemColors,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )
    }
}
