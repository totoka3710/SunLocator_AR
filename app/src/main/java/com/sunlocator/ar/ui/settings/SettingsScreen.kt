package com.sunlocator.ar.ui.settings

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.maps.MapsInitializer
import com.sunlocator.ar.data.settings.ApiKeySource
import com.sunlocator.ar.data.settings.ApiKeyState
import com.sunlocator.ar.domain.astronomy.CoordinateMath
import com.sunlocator.ar.domain.astronomy.SolarCalculator
import com.sunlocator.ar.domain.model.AppSettings
import com.sunlocator.ar.domain.model.TimezoneMode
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
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

@Composable
fun SettingsScreen(
    settings: AppSettings,
    apiKeyState: ApiKeyState,
    currentElevationMeters: Double,
    onTimezoneModeChanged: (TimezoneMode) -> Unit,
    onShowBelowHorizonChanged: (Boolean) -> Unit,
    onShowSolsticePathsChanged: (Boolean) -> Unit,
    onEnableElevationDipChanged: (Boolean) -> Unit,
    onArSphereRadiusChanged: (Float) -> Unit,
    onEnableArOcclusionChanged: (Boolean) -> Unit,
    onEnableAutoGroundDetectionChanged: (Boolean) -> Unit,
    onManualCameraHeightChanged: (Float) -> Unit,
    onSaveCustomApiKey: (String) -> Unit,
    onClearCustomApiKey: () -> Unit,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Logarithmic mapping for 0.5m .. 50,000m (log10(0.5) ≈ -0.301 .. log10(50000) ≈ 4.699)
    val minLog = log10(CoordinateMath.MIN_AR_SPHERE_RADIUS_METERS)
    val maxLog = log10(CoordinateMath.MAX_AR_SPHERE_RADIUS_METERS)
    val currentLog = log10(
        settings.arSphereRadiusMeters.coerceIn(
            CoordinateMath.MIN_AR_SPHERE_RADIUS_METERS,
            CoordinateMath.MAX_AR_SPHERE_RADIUS_METERS
        )
    )
    val dipDeg = SolarCalculator.calculateHorizonDipDeg(currentElevationMeters)

    var apiKeyInput by remember(apiKeyState.customKey) { mutableStateOf(apiKeyState.customKey) }
    var isApiKeyVisible by remember { mutableStateOf(false) }
    var showRestartPromptDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SpaceVoid)
            .navigationBarsPadding()
    ) {
        // Sub-header bar with Back button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SpaceSurface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onNavigateBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る", tint = TextPrimary)
            }
            Text(
                text = "設定",
                color = TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
        HorizontalDivider(color = SpaceBorder)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Timezone Setting
            SettingCard(title = "1. タイムゾーン設定") {
                TimezoneOptionRow(
                    title = "端末のシステム時刻を使用（既定）",
                    subtitle = "スマートフォンのシステム設定タイムゾーンで表示します",
                    selected = settings.timezoneMode == TimezoneMode.DEVICE_SYSTEM,
                    onClick = { onTimezoneModeChanged(TimezoneMode.DEVICE_SYSTEM) }
                )
                Spacer(modifier = Modifier.height(4.dp))
                TimezoneOptionRow(
                    title = "選択地点の現地タイムゾーンを使用",
                    subtitle = "海外や遠隔地をマップ選択した際、現地の標準時で計算・表示します",
                    selected = settings.timezoneMode == TimezoneMode.LOCATION_LOCAL,
                    onClick = { onTimezoneModeChanged(TimezoneMode.LOCATION_LOCAL) }
                )
            }

            // 2 & 3. Trajectory Display Settings
            SettingCard(title = "2. 軌道・基準ライン表示") {
                SettingSwitchRow(
                    title = "日没後の軌跡を表示",
                    subtitle = "地平線より下（夜間）の太陽移動軌跡も描画します（既定：非表示）",
                    checked = settings.showBelowHorizonPath,
                    onCheckedChange = onShowBelowHorizonChanged
                )
                HorizontalDivider(color = SpaceBorder, modifier = Modifier.padding(vertical = 8.dp))
                SettingSwitchRow(
                    title = "夏至・冬至の基準軌道ライン",
                    subtitle = "同地点の夏至（最高軌道）と冬至（最低軌道）を破線で表示します（既定：非表示）",
                    checked = settings.showSolsticePaths,
                    onCheckedChange = onShowSolsticePathsChanged
                )
            }

            // 4. Horizon Dip Correction
            SettingCard(title = "3. 天文計算・標高補正") {
                val dipSummary = String.format(
                    Locale.US,
                    "高所（山頂・展望台等）からの眼下水平線による日の出の早まりを計算に含めます（現在標高 %.0fm → 伏角 %.2f°）",
                    currentElevationMeters,
                    dipDeg
                )
                SettingSwitchRow(
                    title = "標高による地平線伏角補正",
                    subtitle = dipSummary,
                    checked = settings.enableElevationDipCorrection,
                    onCheckedChange = onEnableElevationDipChanged
                )
            }

            // 5. AR Sphere Radius & Occlusion
            SettingCard(title = "4. AR天球半径（投影距離）とオクルージョン") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("投影距離（天球半径 R）", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = formatDistanceMeters(settings.arSphereRadiusMeters),
                        color = SolarGold,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "0.5m（直径1mの室内テスト用）〜 50km（山頂・海）まで対数スケールで調整できます（0.5m〜10mは0.5m刻み）。どの距離でも太陽の視直径・軌道の太さは実際の視角と一致します。",
                    color = TextSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )

                Slider(
                    value = currentLog,
                    onValueChange = { logVal ->
                        val rawMeters = 10f.pow(logVal)
                        onArSphereRadiusChanged(CoordinateMath.quantizeArSphereRadiusMeters(rawMeters))
                    },
                    valueRange = minLog..maxLog,
                    colors = SliderDefaults.colors(
                        thumbColor = SolarGold,
                        activeTrackColor = SolarGold,
                        inactiveTrackColor = SpaceBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                // Quick presets (10m..50km, default 10km)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val presets = listOf(
                        20f to "20m",
                        100f to "100m",
                        1_000f to "1km",
                        10_000f to "10km",
                        50_000f to "50km"
                    )
                    presets.forEach { (meters, label) ->
                        val isSelected = kotlin.math.abs(settings.arSphereRadiusMeters - meters) / meters < 0.12f
                        BoxPresetChip(
                            label = label,
                            selected = isSelected,
                            onClick = { onArSphereRadiusChanged(meters) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                HorizontalDivider(color = SpaceBorder, modifier = Modifier.padding(vertical = 10.dp))

                SettingSwitchRow(
                    title = "遮蔽（オクルージョン）表示",
                    subtitle = "設定した天球半径より手前にある現実の建物・壁・山の稜線（ARCore DepthおよびGeospatial 3D地形）の裏側に太陽と軌道を隠します（既定：ON）",
                    checked = settings.enableArOcclusion,
                    onCheckedChange = onEnableArOcclusionChanged
                )
            }

            // 6. AR Ground Height Offset (ARCore Auto Floor Detection + Manual Eye Height Fallback)
            SettingCard(title = "5. AR地面高さ補正（目線の高さ）") {
                SettingSwitchRow(
                    title = "ARCoreによる実地面の自動認識",
                    subtitle = "水平面検出・深度情報からカメラの地上高を自動推定し、地平線リングや地上投影線を足元の実地面に接地させます。未検出時や超広角・高倍率ズーム時は下の目線高さを自動適用します（既定：ON）",
                    checked = settings.enableAutoGroundDetection,
                    onCheckedChange = onEnableAutoGroundDetectionChanged
                )

                HorizontalDivider(color = SpaceBorder, modifier = Modifier.padding(vertical = 8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (settings.enableAutoGroundDetection) {
                            "フォールバック目線高さ（スマホ構え高さ）"
                        } else {
                            "手動高さ指定（カメラの地上高）"
                        },
                        color = TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = String.format(Locale.US, "%.2f m", settings.manualCameraHeightMeters),
                        color = SolarGold,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "0.50m 〜 2.50m の範囲を 5cm 刻みで設定できます（既定：1.40m ＝ 立位でスマホを構える標準高さ）。",
                    color = TextSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )

                Slider(
                    value = settings.manualCameraHeightMeters.coerceIn(
                        CoordinateMath.MIN_CAMERA_HEIGHT_METERS,
                        CoordinateMath.MAX_CAMERA_HEIGHT_METERS
                    ),
                    onValueChange = { raw ->
                        onManualCameraHeightChanged(CoordinateMath.quantizeCameraHeightMeters(raw))
                    },
                    valueRange = CoordinateMath.MIN_CAMERA_HEIGHT_METERS..CoordinateMath.MAX_CAMERA_HEIGHT_METERS,
                    steps = 39, // (2.50 - 0.50) / 0.05 = 40 intervals -> 39 intermediate steps
                    colors = SliderDefaults.colors(
                        thumbColor = SolarGold,
                        activeTrackColor = SolarGold,
                        inactiveTrackColor = SpaceBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val heightPresets = listOf(
                        1.00f to "1.00m",
                        1.40f to "1.40m",
                        1.65f to "1.65m",
                        2.00f to "2.00m"
                    )
                    heightPresets.forEach { (h, label) ->
                        val isSelected = kotlin.math.abs(settings.manualCameraHeightMeters - h) < 0.025f
                        BoxPresetChip(
                            label = label,
                            selected = isSelected,
                            onClick = { onManualCameraHeightChanged(h) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // 6. In-App Google Maps API Key Management
            SettingCard(title = "6. Google Maps API キー設定") {
                val (statusText, statusColor) = when (apiKeyState.source) {
                    ApiKeySource.IN_APP_CUSTOM -> "アプリ内カスタムキー適用中（暗号化保存済）" to StatusGreen
                    ApiKeySource.BUILD_CONFIG -> "ビルド組込キー（local.properties）適用中" to SkyCyan
                    ApiKeySource.UNCONFIGURED -> "未設定（DUMMY_KEY）— キーを入力してください" to SunriseAmber
                }
                Text(
                    text = statusText,
                    color = statusColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "ご自身の Google Cloud API キーを安全に端末内へ暗号化保存できます（未入力時はビルド時キーを使用）。Google Cloud Console で Maps SDK for Android / Elevation API / Geocoding API / Time Zone API / ARCore API を有効化してください。",
                    color = TextSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("Google Maps API キー (AIza...)", fontSize = 12.sp, color = TextSecondary) },
                    singleLine = true,
                    visualTransformation = if (isApiKeyVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { isApiKeyVisible = !isApiKeyVisible }) {
                            Icon(
                                imageVector = if (isApiKeyVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (isApiKeyVisible) "キーを隠す" else "キーを表示",
                                tint = TextSecondary
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = SpaceSurfaceVariant,
                        unfocusedContainerColor = SpaceSurfaceVariant,
                        focusedBorderColor = SolarGold,
                        unfocusedBorderColor = SpaceBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            apiKeyInput = ""
                            onClearCustomApiKey()
                            runCatching { MapsInitializer.initialize(context.applicationContext) }
                            showRestartPromptDialog = true
                        },
                        enabled = apiKeyState.source == ApiKeySource.IN_APP_CUSTOM,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("削除（既定に戻す）", fontSize = 12.sp)
                    }

                    Button(
                        onClick = {
                            val trimmed = apiKeyInput.trim()
                            if (trimmed.isNotEmpty()) {
                                onSaveCustomApiKey(trimmed)
                                runCatching { MapsInitializer.initialize(context.applicationContext) }
                                showRestartPromptDialog = true
                            }
                        },
                        enabled = apiKeyInput.trim().isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SolarGold,
                            contentColor = Color(0xFF1A1200)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    if (showRestartPromptDialog) {
        AlertDialog(
            onDismissRequest = { showRestartPromptDialog = false },
            containerColor = SpaceSurface,
            title = {
                Text(
                    text = "APIキーを更新しました",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "標高・地名・タイムゾーン取得には即時反映されました。地図およびストリートビューへ新しいAPIキーを反映するためアプリを再起動してください。",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartPromptDialog = false
                        val restartIntent = context.packageManager
                            .getLaunchIntentForPackage(context.packageName)
                            ?.apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                            }
                        if (restartIntent != null) {
                            context.startActivity(restartIntent)
                            Runtime.getRuntime().exit(0)
                        }
                    }
                ) {
                    Text("今すぐ再起動", color = SolarGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestartPromptDialog = false }) {
                    Text("あとで", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SettingCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SpaceSurface)
            .border(1.dp, SpaceBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            color = SkyCyan,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(2.dp))
        content()
    }
}

@Composable
private fun TimezoneOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) SpaceSurfaceVariant else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = SolarGold, unselectedColor = TextSecondary)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(text = subtitle, color = TextSecondary, fontSize = 11.5.sp, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, color = TextSecondary, fontSize = 11.5.sp, lineHeight = 16.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF1A1200),
                checkedTrackColor = SolarGold,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SpaceSurfaceVariant
            )
        )
    }
}

@Composable
private fun BoxPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) SolarGold.copy(alpha = 0.2f) else SpaceSurfaceVariant)
            .border(1.dp, if (selected) SolarGold else SpaceBorder, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = if (selected) SolarGold else TextSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

fun formatDistanceMeters(meters: Float): String {
    return when {
        meters >= 1000f -> {
            val km = meters / 1000f
            if (km >= 10f) String.format(Locale.US, "%.0f km", km)
            else String.format(Locale.US, "%.1f km", km)
        }
        meters < 10f -> String.format(Locale.US, "%.1f m", meters)
        else -> String.format(Locale.US, "%.0f m", meters)
    }
}
