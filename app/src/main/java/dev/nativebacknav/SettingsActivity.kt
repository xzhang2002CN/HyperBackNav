package dev.nativebacknav

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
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
import androidx.annotation.StringRes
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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

private const val PROJECT_REPOSITORY = "xzhang2002CN/MiuiNativeBackNav"

class NavigationSettingsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName() == packageName) FrameworkConnection.register(this)
    }
}

class SettingsActivity : ComponentActivity() {
    private var runtime by mutableStateOf(Bundle.EMPTY)
    private var rootState by mutableIntStateOf(R.string.root_permission_prompt)
    private var rootBusy by mutableStateOf(false)
    private val launcherEntry by lazy { ComponentName(this, "$packageName.LauncherActivity") }
    private var launcherIconHidden by mutableStateOf(false)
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
                    launcherIconHidden = launcherIconHidden,
                    onHideLauncherIcon = ::changeLauncherIconVisibility,
                    onOpenProject = ::openProject,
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

    override fun onResume() {
        super.onResume()
        refreshLauncherIcon()
    }

    private fun refreshRuntime() {
        runtime = runCatching { RuntimeStatus.read(this) }.getOrDefault(Bundle.EMPTY)
    }

    private fun showSaveFailure() {
        Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show()
    }

    private fun refreshLauncherIcon() {
        launcherIconHidden = packageManager.getComponentEnabledSetting(launcherEntry) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    private fun changeLauncherIconVisibility(hidden: Boolean) {
        val state = if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        runCatching {
            packageManager.setComponentEnabledSetting(launcherEntry, state, PackageManager.DONT_KILL_APP)
            refreshLauncherIcon()
        }.onFailure {
            Toast.makeText(this, R.string.launcher_icon_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openProject() {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$PROJECT_REPOSITORY")))
        }.onFailure {
            Toast.makeText(this, R.string.open_project_failed, Toast.LENGTH_SHORT).show()
        }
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
        rootState = R.string.root_waiting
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
                rootState = if (success) R.string.root_granted else R.string.root_failed
                val message = if (success) action.success else rootState
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private enum class RootAction(
    @StringRes val title: Int,
    val command: String,
    @StringRes val success: Int,
    @StringRes val confirmation: Int = 0,
) {
    Authorize(R.string.root_authorize, "id -u", R.string.root_granted),
    SystemUi(R.string.systemui_restart, "pidof com.android.systemui | xargs kill -TERM",
        R.string.systemui_restart_requested, R.string.systemui_restart_confirmation),
    Device(R.string.device_restart, "/system/bin/reboot",
        R.string.device_restart_requested, R.string.device_restart_confirmation),
}

@Composable
private fun SettingsPage(
    runtime: Bundle,
    @StringRes rootState: Int,
    rootBusy: Boolean,
    onRootAction: (RootAction) -> Unit,
    launcherIconHidden: Boolean,
    onHideLauncherIcon: (Boolean) -> Unit,
    onOpenProject: () -> Unit,
    onChange: (String, Boolean) -> Unit,
    onIconStyleChange: (Int) -> Unit,
    onReadGeometry: () -> Unit,
    onOpenNavigation: () -> Unit,
) {
    var pendingRestart by remember { mutableStateOf<RootAction?>(null) }
    var reviewingCalibration by rememberSaveable { mutableStateOf(false) }
    var finishingCalibration by rememberSaveable { mutableStateOf(false) }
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
    val showCalibration = supported && (reviewingCalibration || finishingCalibration || !canOpenFeatures)
    val closeCalibration = {
        reviewingCalibration = false
        finishingCalibration = false
    }
    val compatible = verified || (calibration != null && inputReady
        && RuntimeStatus.relayAvailable(runtime) && RuntimeStatus.state(runtime) != "error")
    val status = stringResource(when {
        !supported -> R.string.status_unsupported
        config == null -> R.string.status_waiting
        RuntimeStatus.state(runtime) == "error" -> R.string.status_incompatible
        RuntimeStatus.state(runtime) == "needs_calibration" -> R.string.status_needs_calibration
        active && !enabled -> R.string.status_pending_disable
        active && !inputReady -> R.string.status_input_waiting
        active && suppressed -> R.string.status_bottom_disabled
        active -> R.string.status_bottom_enabled
        enabled -> R.string.status_pending_enable
        else -> R.string.status_system_navigation
    })
    BackHandler(enabled = showCalibration && canOpenFeatures, onBack = closeCalibration)
    Scaffold(
        topBar = {
            SmallTopAppBar(title = stringResource(if (showCalibration) R.string.nav_calibration_title else R.string.app_name))
        },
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
            if (showCalibration) {
                CalibrationCard(
                    runtime, verified, enabled || active, config != null,
                    returningToFeatures = reviewingCalibration,
                    onRead = {
                        if (!reviewingCalibration) finishingCalibration = true
                        onReadGeometry()
                    },
                    onOpenNavigation = onOpenNavigation,
                    onContinue = closeCalibration.takeIf { canOpenFeatures },
                )
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (supported && !verified) stringResource(R.string.status_trial, status) else status,
                        modifier = Modifier.padding(16.dp),
                        fontSize = 15.sp,
                    )
                }
                if (supported) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperArrow(
                            title = stringResource(R.string.nav_calibration),
                            summary = stringResource(if (calibration != null) R.string.nav_calibration_view
                                else R.string.nav_calibration_description),
                            onClick = { reviewingCalibration = true },
                        )
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperSwitch(
                        title = stringResource(R.string.feature_enable),
                        summary = stringResource(R.string.feature_enable_description),
                        checked = enabled,
                        enabled = supported && config != null && (enabled || compatible),
                        onCheckedChange = { onChange(NavigationConfig.ENABLED, it) },
                    )
                    SuperSwitch(
                        title = stringResource(R.string.feature_keep_bottom),
                        summary = stringResource(R.string.feature_keep_bottom_description),
                        checked = keepBottom,
                        enabled = supported && enabled && active && inputReady,
                        onCheckedChange = { onChange(NavigationConfig.BOTTOM_GESTURES, it) },
                    )
                    SuperDropdown(
                        items = listOf(
                            stringResource(R.string.feature_style_original),
                            stringResource(R.string.feature_style_idle),
                            stringResource(R.string.feature_style_always),
                        ),
                        selectedIndex = config?.iconStyle ?: NavigationConfig.ORIGINAL_ICONS,
                        title = stringResource(R.string.feature_icon_style),
                        summary = stringResource(R.string.feature_icon_style_description),
                        enabled = supported && config != null,
                        onSelectedIndexChange = onIconStyleChange,
                    )
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperArrow(
                        title = stringResource(RootAction.Authorize.title), summary = stringResource(rootState),
                        enabled = !rootBusy, onClick = { onRootAction(RootAction.Authorize) },
                    )
                    SuperArrow(
                        title = stringResource(RootAction.SystemUi.title),
                        summary = stringResource(R.string.systemui_restart_description),
                        enabled = !rootBusy, onClick = { pendingRestart = RootAction.SystemUi },
                    )
                    SuperArrow(
                        title = stringResource(RootAction.Device.title),
                        summary = stringResource(R.string.device_restart_description),
                        enabled = !rootBusy, onClick = { pendingRestart = RootAction.Device },
                    )
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    SuperSwitch(
                        title = stringResource(R.string.launcher_icon_hide),
                        summary = stringResource(R.string.launcher_icon_description),
                        checked = launcherIconHidden,
                        onCheckedChange = onHideLauncherIcon,
                    )
                    SuperArrow(
                        title = stringResource(R.string.project_homepage),
                        summary = PROJECT_REPOSITORY,
                        onClick = onOpenProject,
                    )
                }
            }
        }
        pendingRestart?.let { action ->
            WindowDialog(
                show = true, title = stringResource(action.title), summary = stringResource(action.confirmation),
                onDismissRequest = { pendingRestart = null },
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(stringResource(R.string.action_cancel), { pendingRestart = null }, Modifier.weight(1f))
                    TextButton(
                        stringResource(R.string.action_restart), {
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
