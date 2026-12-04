package com.sunlocator.ar.ui.components

import android.hardware.SensorManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sunlocator.ar.domain.model.DeviceOrientation
import com.sunlocator.ar.ui.theme.CompassRed
import com.sunlocator.ar.ui.theme.SkyCyan
import com.sunlocator.ar.ui.theme.SolarGold
import com.sunlocator.ar.ui.theme.SpaceBorder
import com.sunlocator.ar.ui.theme.SpaceSurface
import com.sunlocator.ar.ui.theme.SpaceSurfaceVariant
import com.sunlocator.ar.ui.theme.StatusGreen
import com.sunlocator.ar.ui.theme.SunriseAmber
import com.sunlocator.ar.ui.theme.TextPrimary
import com.sunlocator.ar.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compass Calibration Screen launched via 3-finger long press on 3D Compass View (spec 2.2).
 * Displays live magnetic sensor accuracy, magnetic field intensity (uT), geomagnetic declination,
 * and an animated Figure-8 calibration motion guide.
 */
@Composable
fun CompassCalibrationDialog(
    orientation: DeviceOrientation,
    onResetSensors: () -> Unit,
    onDismiss: () -> Unit
) {
    val (accuracyLabel, accuracyColor) = when (orientation.compassAccuracy) {
        SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> "高精度（良好）" to StatusGreen
        SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "中精度（補正推奨）" to SolarGold
        SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "低精度（8の字補正が必要）" to SunriseAmber
        else -> "不安定（磁気干渉あり）" to CompassRed
    }

    val uT = orientation.magneticFieldMicroTesla
    val isFieldNormal = uT in 25f..65f

    val infiniteTransition = rememberInfiniteTransition(label = "figure8")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SpaceSurface,
        title = {
            Text(
                text = "コンパス キャリブレーション",
                color = TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Status summary box
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SpaceSurfaceVariant, RoundedCornerShape(10.dp))
                        .border(1.dp, accuracyColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("磁気センサー精度", color = TextSecondary, fontSize = 12.sp)
                        Text(accuracyLabel, color = accuracyColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("磁場強度", color = TextSecondary, fontSize = 12.sp)
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.1f µT (%s)",
                                uT,
                                if (isFieldNormal) "正常" else "磁気干渉注意"
                            ),
                            color = if (isFieldNormal) StatusGreen else SunriseAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("適用中の地磁気偏角", color = TextSecondary, fontSize = 12.sp)
                        Text(
                            text = String.format(Locale.US, "%+.2f° (真北補正済)", orientation.magneticDeclinationDeg),
                            color = SkyCyan,
                            fontSize = 12.sp
                        )
                    }
                }

                // Animated Figure-8 trajectory guide
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .background(Color(0xFF0A101D), RoundedCornerShape(10.dp))
                        .border(1.dp, SpaceBorder, RoundedCornerShape(10.dp))
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val rx = size.width * 0.34f
                    val ry = size.height * 0.32f

                    val path = Path()
                    val steps = 80
                    for (i in 0..steps) {
                        val t = (i.toFloat() / steps) * (2.0 * PI).toFloat()
                        val px = cx + rx * sin(t)
                        val py = cy + ry * sin(t) * cos(t) * 2f
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    drawPath(
                        path = path,
                        color = SkyCyan.copy(alpha = 0.45f),
                        style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                    )

                    // Animated moving dot representing phone motion
                    val dotX = cx + rx * sin(phase)
                    val dotY = cy + ry * sin(phase) * cos(phase) * 2f
                    drawCircle(color = SolarGold.copy(alpha = 0.3f), radius = 14.dp.toPx(), center = Offset(dotX, dotY))
                    drawCircle(color = SolarGold, radius = 7.dp.toPx(), center = Offset(dotX, dotY))
                }

                Text(
                    text = "鉄骨や磁石・電子機器から離れ、スマートフォンを大きく8の字（∞）に数回ゆっくりと回転させてください。",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完了", color = SolarGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onResetSensors) {
                Text("センサー再初期化", color = SkyCyan)
            }
        }
    )
}
