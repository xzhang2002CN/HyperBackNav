package dev.nativebacknav

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperDropdown
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.extra.WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NavigationSettingsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName() == packageName) FrameworkConnection.register(this)
    }
}

class SettingsActivity : ComponentActivity() {
    private var runtime by mutableStateOf(Bundle.EMPTY)
    private var rootState by mutableStateOf("点击向 Root 管理器申请权限")
    private var rootBusy by mutableStateOf(false)
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { refreshRuntime() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        window.isNavigationBarContrastEnforced = false
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MiuixTheme(colors = if (dark) darkColorScheme() else lightColorScheme()) {
                SettingsPage(
                    runtime, rootState, rootBusy, ::performRootAction,
                    onChange = { key, checked ->
                        if (!FrameworkConnection.write(key, checked)) {
                            showSaveFailure()
                        }
                    },
                    onIconStyleChange = { style ->
                        if (!FrameworkConnection.writeIconStyle(style)) showSaveFailure()
                    },
                    onReadGeometry = {
                        runCatching { RuntimeStatus.startCalibration(this) }.onFailure { showSaveFailure() }
                    },
                    onOpenNavigation = ::openNavigationSettings,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(RuntimeStatus.URI, false, observer)
        FrameworkConnection.reconnect()
        refreshRuntime()
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(observer)
        super.onStop()
    }

    private fun refreshRuntime() {
        runtime = runCatching { RuntimeStatus.read(this) }.getOrDefault(Bundle.EMPTY)
    }

    private fun showSaveFailure() {
        Toast.makeText(this, "保存失败，请检查 LSPosed 连接", Toast.LENGTH_SHORT).show()
    }

    private fun openNavigationSettings() {
        val navigation = Intent().setClassName(NavigationConfig.LAUNCHER,
            "com.miui.home.recents.settings.NavigationBarTypeActivity")
        try {
            startActivity(navigation)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: SecurityException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun performRootAction(action: RootAction) {
        if (rootBusy) return
        rootBusy = true
        rootState = "等待 Root 授权或命令完成"
        thread(name = "NativeBackNav-root", isDaemon = true) {
            val success = runCatching {
                val process = ProcessBuilder("su", "-c", action.command).redirectErrorStream(true).start()
                if (!process.waitFor(40, TimeUnit.SECONDS)) {
                    process.destroy()
                    false
                } else {
                    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                    process.exitValue() == 0 && (action != RootAction.Authorize || output == "0")
                }
            }.getOrDefault(false)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                rootBusy = false
                rootState = if (success) "Root 已授权" else "操作未完成，请检查 Root 管理器"
                val message = if (success) action.success else rootState
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private enum class RootAction(val title: String, val command: String, val success: String, val confirmation: String) {
    Authorize("授权 Root", "id -u", "Root 已授权", ""),
    SystemUi("重启系统界面", "pidof com.android.systemui | xargs kill -TERM",
        "已请求重启系统界面", "状态栏和导航栏会短暂消失，随后由系统重新加载。"),
    Device("重启手机", "/system/bin/reboot", "已请求重启手机", "手机将立即重启，请先保存正在进行的操作。"),
}

@Composable
private fun SettingsPage(
    runtime: Bundle,
    rootState: String,
    rootBusy: Boolean,
    onRootAction: (RootAction) -> Unit,
    onChange: (String, Boolean) -> Unit,
    onIconStyleChange: (Int) -> Unit,
    onReadGeometry: () -> Unit,
    onOpenNavigation: () -> Unit,
) {
    var pendingRestart by remember { mutableStateOf<RootAction?>(null) }
    var reviewingCalibration by rememberSaveable { mutableStateOf(false) }
    val supported = NavigationConfig.isCandidateRom()
    val verified = NavigationConfig.isVerifiedRom()
    val config = FrameworkConnection.values
    val enabled = config?.enabled ?: false
    val keepBottom = config?.keepBottom ?: true
    val active = RuntimeStatus.state(runtime) == "active"
    val inputReady = RuntimeStatus.inputReady(runtime)
    val suppressed = RuntimeStatus.suppressed(runtime)
    val calibration = RuntimeStatus.calibration(runtime)
    // Existing users must still be able to disable an already enabled module after upgrading.
    val canOpenFeatures = calibration != null || enabled || active
    val showCalibration = supported && (reviewingCalibration || !canOpenFeatures)
    val compatible = verified || (calibration != null && inputReady
        && RuntimeStatus.relayAvailable(runtime) && RuntimeStatus.state(runtime) != "error")
    val status = when {
        !supported -> "需要小米设备、澎湃 OS 4 和 Android 17"
        config == null -> "等待 LSPosed 连接"
        RuntimeStatus.state(runtime) == "error" -> "导航接口检查未通过 · 使用系统导航"
        RuntimeStatus.state(runtime) == "needs_calibration" -> "校准已失效 · 请关闭主开关并重新读取"
        active && !enabled -> "三键仍在运行 · 待重启系统界面"
        active && !inputReady -> "三键已生效 · 底部手势监听未就绪"
        active && suppressed -> "三键与原生侧滑已启用 · 底部手势已关闭"
        active -> "三键与原生侧滑已启用 · 底部手势已保留"
        enabled -> "等待生效 · 请确认全面屏手势已开启并重启系统界面"
        else -> "使用系统导航"
    }
    BackHandler(enabled = reviewingCalibration && canOpenFeatures) { reviewingCalibration = false }
    Scaffold(
        topBar = { SmallTopAppBar(title = if (showCalibration) "读取原厂导航边界" else "原生侧滑与三键") },
        containerColor = MiuixTheme.colorScheme.surface,
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(insets)
                .consumeWindowInsets(insets)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(if (supported && !verified) "兼容性试用 · $status" else status,
                    modifier = Modifier.padding(16.dp), fontSize = 15.sp)
            }
            if (showCalibration) {
                CalibrationCard(
                    runtime, verified, enabled || active, config != null,
                    onRead = {
                        reviewingCalibration = true
                        onReadGeometry()
                    },
                    onOpenNavigation = onOpenNavigation,
                    onContinue = if (canOpenFeatures) ({ reviewingCalibration = false }) else null,
                )
            } else {
                if (supported) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperArrow(
                            title = "原厂导航边界",
                            summary = if (calibration != null) "查看已读取的边界" else "读取后可按本机布局适配",
                            onClick = { reviewingCalibration = true },
                        )
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperSwitch(
                        title = "启用三键与侧滑并用",
                        summary = "在全面屏手势模式下显示原生三键。修改后重启系统界面。",
                        checked = enabled,
                        enabled = supported && config != null && (enabled || compatible),
                        onCheckedChange = { onChange(NavigationConfig.ENABLED, it) },
                    )
                    SuperSwitch(
                        title = "保留底部手势",
                        summary = "控制底边上滑和横滑。左右侧滑返回继续由系统处理。",
                        checked = keepBottom,
                        enabled = supported && enabled && active && inputReady,
                        onCheckedChange = { onChange(NavigationConfig.BOTTOM_GESTURES, it) },
                    )
                    SuperDropdown(
                        items = listOf("原生图标", "闲时变三点", "始终三点"),
                        selectedIndex = config?.iconStyle ?: NavigationConfig.ORIGINAL_ICONS,
                        title = "三键样式",
                        summary = "闲时模式 15 秒后变成圆点，点按时恢复原图标。始终三点在按键可见时持续显示圆点。",
                        enabled = supported && config != null,
                        onSelectedIndexChange = onIconStyleChange,
                    )
                }
            }
            Card(modifier = Modifier.fillMaxWidth()) {
                SuperArrow(
                    title = RootAction.Authorize.title, summary = rootState,
                    enabled = !rootBusy, onClick = { onRootAction(RootAction.Authorize) },
                )
                SuperArrow(
                    title = RootAction.SystemUi.title, summary = "应用主开关设置",
                    enabled = !rootBusy, onClick = { pendingRestart = RootAction.SystemUi },
                )
                SuperArrow(
                    title = RootAction.Device.title, summary = "重新加载 LSPosed 作用域",
                    enabled = !rootBusy, onClick = { pendingRestart = RootAction.Device },
                )
            }
        }
        pendingRestart?.let { action ->
            WindowDialog(
                show = true, title = action.title, summary = action.confirmation,
                onDismissRequest = { pendingRestart = null },
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton("取消", { pendingRestart = null }, Modifier.weight(1f))
                    TextButton(
                        "重启", {
                            pendingRestart = null
                            onRootAction(action)
                        }, Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }
}

private object FrameworkConnection {
    data class Values(
        val enabled: Boolean,
        val keepBottom: Boolean,
        val iconStyle: Int,
    )

    var values by mutableStateOf<Values?>(null)
        private set
    private val main = Handler(Looper.getMainLooper())
    private var remote: SharedPreferences? = null
    private var context: Context? = null
    private var registered = false
    private var activeService: XposedService? = null

    fun register(context: Context) {
        if (registered) return
        registered = true
        this.context = context.applicationContext
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                main.post {
                    activeService = service
                    reconnect()
                }
            }

            override fun onServiceDied(service: XposedService) {
                main.post {
                    if (activeService === service) {
                        activeService = null
                        remote = null
                        refresh()
                    }
                }
            }
        })
    }

    fun reconnect() {
        if (remote == null) {
            remote = activeService?.let { service ->
                runCatching {
                    require(service.apiVersion >= 102)
                    service.getRemotePreferences(NavigationConfig.PREFS)
                }.getOrNull()
            }
        }
        refresh()
    }

    fun write(key: String, value: Boolean): Boolean {
        val prefs = remote ?: return false
        val saved = runCatching {
            val editor = prefs.edit().putBoolean(key, value)
            if (key == NavigationConfig.ENABLED && value) {
                val app = context ?: return false
                val status = RuntimeStatus.read(app)
                val geometry = RuntimeStatus.calibration(status)
                if (!NavigationConfig.isVerifiedRom() && (geometry == null || !RuntimeStatus.inputReady(status)
                        || !RuntimeStatus.relayAvailable(status) || RuntimeStatus.state(status) == "error")) return false
                editor.putString(NavigationConfig.CALIBRATED_NAVIGATION, geometry?.encode())
            }
            editor.commit()
        }.getOrDefault(false)
        return refresh() && saved
    }

    fun writeIconStyle(style: Int): Boolean {
        val prefs = remote ?: return false
        val saved = runCatching { NavigationConfig.putIconStyle(prefs.edit(), style).commit() }.getOrDefault(false)
        return refresh() && saved
    }

    private fun refresh(): Boolean {
        values = remote?.let {
            runCatching {
                Values(it.getBoolean(NavigationConfig.ENABLED, false),
                    it.getBoolean(NavigationConfig.BOTTOM_GESTURES, true),
                    NavigationConfig.iconStyle(it))
            }.getOrNull()
        }
        val current = values ?: return false
        val app = context ?: return false
        return runCatching {
            RuntimeStatus.publishPreferences(app, current.enabled, current.keepBottom, current.iconStyle)
        }.isSuccess
    }
}
