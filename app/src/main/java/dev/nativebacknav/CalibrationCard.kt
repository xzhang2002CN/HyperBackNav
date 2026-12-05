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
    val message = when {
        state == "error" -> "此 ROM 的 SystemUI 接口检查未通过"
        profile != null && (usable || verified) -> "已读取四个方向的导航边界"
        profile != null -> "已读取导航边界，等待底部手势监听和三键点按转发通过检查"
        classic != null && gesture != null -> "两种导航的布局不兼容，继续使用系统导航"
        state == "geometry_error" -> "未能读取原厂窗口和留白，请切换系统导航方式后重试"
        usingHybrid -> "关闭主开关并重启系统界面后，可重新读取原厂尺寸"
        !connected -> "在 LSPosed 启用模块并选择系统界面、系统框架，然后重启手机"
        classic != null -> "第 2 步　在系统导航方式中切换到全面屏手势，再返回这里"
        measuring -> "第 1 步　在系统导航方式中切换到经典导航，再返回这里"
        else -> "依次切换经典导航和全面屏手势，读取本机尺寸后进入功能设置"
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(message, modifier = Modifier.padding(16.dp), fontSize = 15.sp)
        if (profile != null) GeometryPreview(profile)
        if (onContinue != null) {
            SuperArrow(title = if (profile != null) "进入功能设置" else "返回功能设置", onClick = onContinue)
        }
        if (measuring && profile == null && connected && !usingHybrid && state != "error") {
            SuperArrow(title = "打开系统导航设置", onClick = onOpenNavigation)
        }
        SuperArrow(
            title = if (measuring || profile != null) "重新读取" else "开始读取",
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
                Text(if (rotation == 0) "竖屏" else "横屏", fontSize = 14.sp)
                Text("三键 $frameDp dp · 留白 $insetDp dp\n手势带 $gestureDp dp", fontSize = 12.sp)
            }
        }
    }
}
