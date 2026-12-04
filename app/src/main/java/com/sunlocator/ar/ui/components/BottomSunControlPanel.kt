package com.sunlocator.ar.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sunlocator.ar.domain.model.CardVisibility
import com.sunlocator.ar.domain.model.DailySunData
import com.sunlocator.ar.domain.model.DayCondition
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceSurfaceVariant
import com.sunlocator.ar.ui.theme.SunriseAmber
import com.sunlocator.ar.ui.theme.SunsetCoral
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Shared Bottom Data Cards & 24h Time Slider (3D Compass & AR Views) per spec section 2.5:
 * - Left-to-right 3 cards: Sunrise | Current Position | Sunset
 * - Single-tap toggles display ON/OFF for that element
 * - Long-press jumps time to Sunrise / Solar Noon / Sunset
 * - Direct Date & Time picker + 24-hour continuous slider
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun BottomSunControlPanel(
    dailySun: DailySunData,
    selectedDate: LocalDate,
    selectedTime: LocalTime,
    visibility: CardVisibility,
    onToggleSunrise: () -> Unit,
    onToggleCurrentSun: () -> Unit,
    onToggleSunset: () -> Unit,
    onJumpToSunrise: () -> Unit,
    onJumpToSolarNoon: () -> Unit,
    onJumpToSunset: () -> Unit,
    onDateSelected: (LocalDate) -> Unit,
    onTimeSelected: (LocalTime) -> Unit,
    onSliderMinutesChanged: (Int) -> Unit,
    onResetToNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val dateFmt = remember { DateTimeFormatter.ofPattern("yyyy/MM/dd") }

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val sunriseTimeText = dailySun.sunrise?.instant?.atZone(dailySun.zoneId)?.toLocalTime()?.format(timeFmt)
        ?: when (dailySun.dayCondition) {
            DayCondition.MIDNIGHT_SUN -> "白夜"
            DayCondition.POLAR_NIGHT -> "極夜"
            else -> "--:--"
        }
    val sunriseAzText = dailySun.sunrise?.let {
        String.format(Locale.US, "方位 %.1f°", it.azimuthDeg)
    } ?: "方位 --"

    val currentAzText = String.format(Locale.US, "方位 %.1f°", dailySun.currentSun.azimuthDeg)
    val currentAltText = String.format(Locale.US, "高度 %+.1f°", dailySun.currentSun.apparentAltitudeDeg)
    val shadowText = dailySun.currentSun.shadowRatio?.let { ratio ->
        if (ratio > 99.9) "影 >99x" else String.format(Locale.US, "影 %.2fx", ratio)
    } ?: "影 --"

    val sunsetTimeText = dailySun.sunset?.instant?.atZone(dailySun.zoneId)?.toLocalTime()?.format(timeFmt)
        ?: when (dailySun.dayCondition) {
            DayCondition.MIDNIGHT_SUN -> "白夜"
            DayCondition.POLAR_NIGHT -> "極夜"
            else -> "--:--"
        }
    val sunsetAzText = dailySun.sunset?.let {
        String.format(Locale.US, "方位 %.1f°", it.azimuthDeg)
    } ?: "方位 --"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(SpaceSurface.copy(alpha = 0.92f))
            .border(width = 0.5.dp, color = SpaceBorder)
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        // 3 Interactive Data Cards (Sunrise | Current Position | Sunset)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SunDataCard(
                title = "日の出",
                primaryValue = sunriseTimeText,
                secondaryValue = sunriseAzText,
                tertiaryValue = "長押し: 日の出",
                accentColor = SunriseAmber,
                isVisible = visibility.showSunrise,
                onTap = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleSunrise()
                },
                onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onJumpToSunrise()
                },
                modifier = Modifier.weight(1f)
            )

            SunDataCard(
                title = "現在の位置",
                primaryValue = currentAltText,
                secondaryValue = currentAzText,
                tertiaryValue = "$shadowText ・ 長押し:南中",
                accentColor = SolarGold,
                isVisible = visibility.showCurrentSun,
                onTap = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleCurrentSun()
                },
                onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onJumpToSolarNoon()
                },
                modifier = Modifier.weight(1.22f)
            )

            SunDataCard(
                title = "日の入り",
                primaryValue = sunsetTimeText,
                secondaryValue = sunsetAzText,
                tertiaryValue = "長押し: 日の入",
                accentColor = SunsetCoral,
                isVisible = visibility.showSunset,
                onTap = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleSunset()
                },
                onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onJumpToSunset()
                },
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(7.dp))

        // Direct Date / Time Pickers + Now shortcut
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DateTimeChip(
                    icon = Icons.Default.CalendarMonth,
                    label = selectedDate.format(dateFmt),
                    onClick = { showDatePicker = true }
                )
                DateTimeChip(
                    icon = Icons.Default.AccessTime,
                    label = selectedTime.format(timeFmt),
                    onClick = { showTimePicker = true }
                )
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(SpaceSurfaceVariant)
                    .border(1.dp, SkyCyan.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onResetToNow()
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = null,
                    tint = SkyCyan,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "現在時刻",
                    color = SkyCyan,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 24-Hour Continuous Time Slider
        val minutesOfDay = selectedTime.hour * 60 + selectedTime.minute
        Slider(
            value = minutesOfDay.toFloat(),
            onValueChange = { onSliderMinutesChanged(it.toInt()) },
            valueRange = 0f..1439f,
            colors = SliderDefaults.colors(
                thumbColor = SolarGold,
                activeTrackColor = SolarGold,
                inactiveTrackColor = SpaceBorder
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("0:00", "6:00", "12:00", "18:00", "24:00").forEach { tick ->
                Text(text = tick, color = TextSecondary, fontSize = 9.5.sp)
            }
        }
    }

    if (showDatePicker) {
        val initialMillis = selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val picked = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            onDateSelected(picked)
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("決定", color = SolarGold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("キャンセル", color = TextSecondary)
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = selectedTime.hour,
            initialMinute = selectedTime.minute,
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            containerColor = SpaceSurface,
            title = { Text("時刻を指定", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onTimeSelected(LocalTime.of(timePickerState.hour, timePickerState.minute))
                        showTimePicker = false
                    }
                ) {
                    Text("決定", color = SolarGold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text("キャンセル", color = TextSecondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SunDataCard(
    title: String,
    primaryValue: String,
    secondaryValue: String,
    tertiaryValue: String,
    accentColor: Color,
    isVisible: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (isVisible) accentColor.copy(alpha = 0.85f) else SpaceBorder
    val bgColor = if (isVisible) SpaceSurfaceVariant else SpaceSurface.copy(alpha = 0.6f)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(1.2.dp, borderColor, RoundedCornerShape(10.dp))
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress
            )
            .alpha(if (isVisible) 1f else 0.48f)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            color = accentColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = primaryValue,
            color = TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = secondaryValue,
            color = TextSecondary,
            fontSize = 10.sp,
            maxLines = 1
        )
        Text(
            text = tertiaryValue,
            color = TextSecondary.copy(alpha = 0.85f),
            fontSize = 9.sp,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun DateTimeChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(SpaceSurfaceVariant)
            .border(1.dp, SpaceBorder, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SolarGold,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
