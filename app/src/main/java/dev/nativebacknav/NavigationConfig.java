package dev.nativebacknav;

import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

final class NavigationConfig {
    static final String TAG = "MiuiNativeBackNav";
    static final String PREFS = "navigation";
    static final String ENABLED = "enabled";
    static final String BOTTOM_GESTURES = "keep_bottom_gestures";
    static final String IDLE_DOTS = "idle_navigation_dots";
    static final String ICON_STYLE = "navigation_icon_style";
    static final String CALIBRATED_NAVIGATION = "calibrated_navigation";
    static final int ORIGINAL_ICONS = 0;
    static final int IDLE_DOT_ICONS = 1;
    static final int ALWAYS_DOT_ICONS = 2;
    static final String SYSTEM_UI = "com.android.systemui";
    static final String LAUNCHER = "com.miui.home";
    static final String RELEASE = "OS4.0.5.0.XOCCNXM";
    static final int THREE_BUTTON = 0;
    static final int GESTURAL = 2;

    private NavigationConfig() {}

    static int iconStyle(SharedPreferences preferences) {
        int previous = preferences.getBoolean(IDLE_DOTS, false) ? IDLE_DOT_ICONS : ORIGINAL_ICONS;
        try {
            return sanitizeIconStyle(preferences.getInt(ICON_STYLE, previous));
        } catch (ClassCastException ignored) {
            return previous;
        }
    }

    static int sanitizeIconStyle(int value) {
        return value >= ORIGINAL_ICONS && value <= ALWAYS_DOT_ICONS ? value : ORIGINAL_ICONS;
    }

    static SharedPreferences.Editor putIconStyle(SharedPreferences.Editor editor, int style) {
        int value = sanitizeIconStyle(style);
        return editor.putInt(ICON_STYLE, value).putBoolean(IDLE_DOTS, value == IDLE_DOT_ICONS);
    }

    static boolean isVerifiedRom() {
        return Build.VERSION.SDK_INT == 37 && "dada".equals(Build.DEVICE)
                && RELEASE.equals(Build.VERSION.INCREMENTAL);
    }

    static boolean isCandidateRom() {
        if (isVerifiedRom()) return true;
        return Build.VERSION.SDK_INT == 37 && "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER)
                && Build.VERSION.INCREMENTAL.matches("OS4\\..+");
    }

    static void reportUnavailable(String state, int attempts) {
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            try {
                Class<?> activityThread = Class.forName("android.app.ActivityThread");
                Object app = RomMembers.method(activityThread, "currentApplication").invoke(null);
                if (app instanceof android.app.Application application) {
                    RuntimeStatus.publishNavigation(application, state, null, null);
                } else if (attempts > 1) {
                    reportUnavailable(state, attempts - 1);
                }
            } catch (Exception | LinkageError error) {
                Log.w(TAG, "Could not report ROM compatibility", error);
            }
        }, 500);
    }
}
