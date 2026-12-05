package dev.nativebacknav;

import android.content.SharedPreferences;
import android.util.Log;

import io.github.libxposed.api.XposedModule;

public final class NavigationModule extends XposedModule {
    private boolean systemUi;
    private boolean installed;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        if (!NavigationConfig.isCandidateRom()) return;
        systemUi = !param.isSystemServer() && NavigationConfig.SYSTEM_UI.equals(param.getProcessName());
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!systemUi || installed || !NavigationConfig.SYSTEM_UI.equals(param.getPackageName())) return;
        installed = true;
        try {
            SharedPreferences preferences = getRemotePreferences(NavigationConfig.PREFS);
            NavigationCalibration calibration = NavigationCalibration.decode(
                    preferences.getString(NavigationConfig.CALIBRATED_NAVIGATION, null));
            boolean requested = preferences.getBoolean(NavigationConfig.ENABLED, false);
            boolean enabled = requested && (NavigationConfig.isVerifiedRom() || calibration != null);
            SystemNavigationBar.install(this, param.getClassLoader(), enabled, calibration, requested && !enabled);
        } catch (Exception | LinkageError error) {
            Log.e(NavigationConfig.TAG, "SystemUI profile stayed inactive", error);
            NavigationConfig.reportUnavailable("error", 20);
        }
    }

    @Override public void onSystemServerStarting(SystemServerStartingParam param) {
        if (!NavigationConfig.isCandidateRom()) return;
        try {
            BottomGestureMonitor.install(this, param.getClassLoader());
        } catch (Exception | LinkageError error) {
            Log.e(NavigationConfig.TAG, "Bottom gestures left enabled", error);
        }
    }
}
