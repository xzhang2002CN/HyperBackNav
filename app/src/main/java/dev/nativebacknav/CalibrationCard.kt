package dev.nativebacknav

import android.os.Bundle
import android.view.Gravity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun CalibrationCard(
    runtime: Bundle,
    verified: Boolean,
    usingHybrid: Boolean,
    connected: Boolean,
    returningToFeatures: Boolean,
    onRead: () -> Unit,
    onOpenNavigation: () -> Unit,
    onContinue: (() -> Unit)?,
) {
    val measuring = RuntimeStatus.calibrationGeneration(runtime) > 0L
    val classic = NavigationCalibration.decodeBars(RuntimeStatus.classicGeometry(runtime))
    val gesture = NavigationCalibration.decodeBars(RuntimeStatus.gestureGeometry(runtime))
    val profile = RuntimeStatus.calibration(runtime)
    val state = RuntimeStatus.state(runtime)
    val usable = RuntimeStatus.inputReady(runtime) && RuntimeStatus.relayAvailable(runtime)
    val message = stringResource(when {
        state == "error" -> R.string.calibration_unsupported
        profile != null && (usable || verified) -> R.string.calibration_read
        profile != null -> R.string.calibration_waiting_input
        classic != null && gesture != null -> R.string.calibration_layout_mismatch
        state == "geometry_error" -> R.string.calibration_read_failed
        usingHybrid -> R.string.calibration_disable_first
        !connected -> R.string.calibration_waiting_scopes
        classic != null -> R.string.calibration_step_gesture
        measuring -> R.string.calibration_step_buttons
        else -> R.string.calibration_intro
    })
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(message, modifier = Modifier.padding(16.dp), fontSize = 15.sp)
        if (profile != null) GeometryPreview(profile)
        if (onContinue != null) {
            SuperArrow(
                title = stringResource(if (returningToFeatures) R.string.calibration_return
                    else R.string.calibration_continue),
                onClick = onContinue,
            )
        }
        if (measuring && profile == null && connected && !usingHybrid && state != "error") {
            SuperArrow(title = stringResource(R.string.calibration_open_navigation), onClick = onOpenNavigation)
        }
        SuperArrow(
            title = stringResource(if (measuring || profile != null) R.string.calibration_restart
                else R.string.calibration_start),
            enabled = connected && !usingHybrid && state != "error",
            onClick = onRead,
        )
    }
}

@Composable
private fun GeometryPreview(profile: NavigationCalibration) {
    val outline = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.35f)
    val frameColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.30f)
    val gestureColor = MiuixTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        for (rotation in 0..1) {
            val classic = profile.classic[rotation]
            val gesture = profile.gesture[rotation]
            val inset = if (classic.navigation() < 0) classic.frame() else classic.navigation()
            val frameDp = classic.scaled(classic.frame(), 160)
            val insetDp = classic.scaled(inset, 160)
            val gestureDp = gesture.scaled(gesture.frame(), 160)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Canvas(Modifier.fillMaxWidth().height(44.dp)) {
                    val phone = Size(
                        if (rotation == 0) size.height * .48f else minOf(size.width, size.height * 1.8f),
                        if (rotation == 0) size.height - 2.dp.toPx() else size.height * .53f,
                    )
                    val start = Offset((size.width - phone.width) / 2, (size.height - phone.height) / 2)
                    fun band(dp: Int, color: Color) {
                        val thickness = (dp * .16f).dp.toPx().coerceAtMost(minOf(phone.width, phone.height) / 2)
                        when (gesture.edge()) {
                            Gravity.LEFT -> drawRect(color, start, Size(thickness, phone.height))
                            Gravity.RIGHT -> drawRect(color, start.copy(x = start.x + phone.width - thickness),
                                Size(thickness, phone.height))
                            else -> drawRect(color, start.copy(y = start.y + phone.height - thickness),
                                Size(phone.width, thickness))
                        }
                    }
                    band(frameDp, frameColor)
                    band(gestureDp, gestureColor)
                    drawRect(outline, start, phone, style = Stroke(width = 1.dp.toPx()))
                }
                Text(stringResource(if (rotation == 0) R.string.calibration_portrait
                    else R.string.calibration_landscape), fontSize = 14.sp)
                Text(stringResource(R.string.calibration_geometry, frameDp, insetDp, gestureDp), fontSize = 12.sp)
            }
        }
    }
}
