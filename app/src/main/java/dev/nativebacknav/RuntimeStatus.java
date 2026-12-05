package dev.nativebacknav;

import android.content.ContentProvider;
import android.content.Context;
import android.content.ContentValues;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;

/** Lets the input service suppress bottom gestures only while SystemUI owns working buttons. */
public final class RuntimeStatus extends ContentProvider {
    static final Uri URI = Uri.parse("content://dev.nativebacknav.runtime");
    static final Uri APPEARANCE_URI = URI.buildUpon().appendPath("appearance").build();
    private static final String READ = "read";
    private static final String NAVIGATION = "navigation";
    private static final String INPUT = "input";
    private static final String PREFERENCES = "preferences";
    private static final String LEASE = "lease";
    private static final String BUTTON_BOUNDS = "button_bounds";
    private static final String BOTTOM_INSET_DELTA = "bottom_inset_delta";
    private static final String STATE = "state";
    private static final String SUPPRESSED = "suppressed";
    private static final String RELAY_AVAILABLE = "relay_available";
    private static final String RELAY_ACTIVE = "relay_active";
    private static final String CALIBRATION = "calibration";
    private static final String START_CALIBRATION = "start_calibration";
    private static final String GENERATION = "calibration_generation";
    private static final String CLASSIC = "classic_geometry";
    private static final String GESTURE = "gesture_geometry";
    private IBinder currentLease;
    private Rect buttonBounds;
    private int bottomInsetDelta;
    private String state = "waiting";
    private boolean inputReady;
    private boolean suppressed;
    private boolean relayAvailable;
    private boolean relayActive;

    @Override public boolean onCreate() { return true; }

    @Override public synchronized Bundle call(String method, String arg, Bundle extras) {
        int caller = Binder.getCallingUid();
        if (READ.equals(method)) {
            if (caller != Process.SYSTEM_UID && caller != Process.myUid()) {
                throw new SecurityException("Runtime state is private");
            }
            Bundle status = new Bundle();
            status.putBinder(LEASE, currentLease);
            status.putParcelable(BUTTON_BOUNDS, buttonBounds);
            status.putInt(BOTTOM_INSET_DELTA, bottomInsetDelta);
            status.putString(STATE, state);
            status.putBoolean(INPUT, inputReady);
            status.putBoolean(SUPPRESSED, suppressed);
            status.putBoolean(RELAY_AVAILABLE, relayAvailable);
            status.putBoolean(RELAY_ACTIVE, relayActive);
            SharedPreferences preferences = preferences();
            status.putLong(GENERATION, preferences.getLong(GENERATION, 0));
            status.putString(CLASSIC, preferences.getString(CLASSIC, ""));
            status.putString(GESTURE, preferences.getString(GESTURE, ""));
            status.putBoolean(NavigationConfig.ENABLED, preferences.getBoolean(NavigationConfig.ENABLED, false));
            status.putBoolean(NavigationConfig.BOTTOM_GESTURES,
                    preferences.getBoolean(NavigationConfig.BOTTOM_GESTURES, true));
            int style = NavigationConfig.iconStyle(preferences);
            status.putInt(NavigationConfig.ICON_STYLE, style);
            status.putBoolean(NavigationConfig.IDLE_DOTS, style == NavigationConfig.IDLE_DOT_ICONS);
            return status;
        }
        if (PREFERENCES.equals(method) && extras != null && caller == Process.myUid()) {
            SharedPreferences preferences = preferences();
            boolean enabled = extras.getBoolean(NavigationConfig.ENABLED);
            boolean keepBottom = extras.getBoolean(NavigationConfig.BOTTOM_GESTURES);
            boolean navigationChanged = enabled != preferences.getBoolean(NavigationConfig.ENABLED, false)
                    || keepBottom != preferences.getBoolean(NavigationConfig.BOTTOM_GESTURES, true);
            int existingStyle = NavigationConfig.iconStyle(preferences);
            int iconStyle = NavigationConfig.sanitizeIconStyle(extras.getInt(NavigationConfig.ICON_STYLE, existingStyle));
            boolean appearanceChanged = iconStyle != existingStyle;
            if (!navigationChanged && !appearanceChanged) return Bundle.EMPTY;
            SharedPreferences.Editor editor = preferences.edit().putBoolean(NavigationConfig.ENABLED, enabled)
                    .putBoolean(NavigationConfig.BOTTOM_GESTURES, keepBottom);
            NavigationConfig.putIconStyle(editor, iconStyle);
            if (!editor.commit()) {
                throw new IllegalStateException("Could not persist navigation preferences");
            }
            if (navigationChanged) notifyChange();
            if (appearanceChanged) getContext().getContentResolver().notifyChange(APPEARANCE_URI, null);
            return Bundle.EMPTY;
        }
        if (START_CALIBRATION.equals(method) && caller == Process.myUid()) {
            SharedPreferences preferences = preferences();
            if (preferences.getBoolean(NavigationConfig.ENABLED, false)) {
                throw new IllegalStateException("Disable hybrid navigation before measuring");
            }
            if (!preferences.edit().remove(CLASSIC).remove(GESTURE)
                    .putLong(GENERATION, preferences.getLong(GENERATION, 0) + 1).commit()) {
                throw new IllegalStateException("Could not start calibration");
            }
            notifyChange();
            return Bundle.EMPTY;
        }
        if (caller != Process.SYSTEM_UID) throw new SecurityException("System callbacks only");
        if (NAVIGATION.equals(method) && extras != null) {
            IBinder lease = extras.getBinder(LEASE);
            Rect bounds = extras.getParcelable(BUTTON_BOUNDS, Rect.class);
            int insetDelta = extras.getInt(BOTTOM_INSET_DELTA);
            String next = extras.getString(STATE, "waiting");
            if (lease == currentLease && next.equals(state) && insetDelta == bottomInsetDelta
                    && java.util.Objects.equals(bounds, buttonBounds)) return Bundle.EMPTY;
            if (lease != null && lease != currentLease) {
                try {
                    lease.linkToDeath(() -> clearLease(lease), 0);
                } catch (RemoteException exception) {
                    return Bundle.EMPTY;
                }
            }
            currentLease = lease;
            buttonBounds = bounds;
            bottomInsetDelta = insetDelta;
            state = next;
        } else if (INPUT.equals(method) && extras != null) {
            boolean nextReady = extras.getBoolean(INPUT);
            boolean nextSuppressed = extras.getBoolean(SUPPRESSED);
            boolean nextAvailable = extras.getBoolean(RELAY_AVAILABLE);
            boolean nextActive = extras.getBoolean(RELAY_ACTIVE);
            if (nextReady == inputReady && nextSuppressed == suppressed
                    && nextAvailable == relayAvailable && nextActive == relayActive) return Bundle.EMPTY;
            inputReady = nextReady;
            suppressed = nextSuppressed;
            relayAvailable = nextAvailable;
            relayActive = nextActive;
        } else if (CALIBRATION.equals(method) && extras != null && (CLASSIC.equals(arg) || GESTURE.equals(arg))) {
            SharedPreferences preferences = preferences();
            long generation = extras.getLong(GENERATION);
            if (generation == 0 || generation != preferences.getLong(GENERATION, 0)) return Bundle.EMPTY;
            // Confirm both modes in sequence, starting from unmodified classic navigation.
            if (GESTURE.equals(arg) && NavigationCalibration.decodeBars(preferences.getString(CLASSIC, "")) == null) {
                return Bundle.EMPTY;
            }
            String data = extras.getString(arg, "");
            if (data.equals(preferences.getString(arg, ""))) return Bundle.EMPTY;
            if (NavigationCalibration.decodeBars(data) == null
                    || !preferences.edit().putString(arg, data).commit()) {
                throw new IllegalStateException("Could not record stock navigation geometry");
            }
        } else {
            throw new IllegalArgumentException("Unknown runtime method");
        }
        notifyChange();
        return Bundle.EMPTY;
    }

    private synchronized void clearLease(IBinder lease) {
        if (lease != currentLease) return;
        currentLease = null;
        buttonBounds = null;
        bottomInsetDelta = 0;
        state = "waiting";
        notifyChange();
    }

    private void notifyChange() {
        Context context = getContext();
        if (context != null) context.getContentResolver().notifyChange(URI, null);
    }

    private SharedPreferences preferences() {
        return getContext().createDeviceProtectedStorageContext()
                .getSharedPreferences(NavigationConfig.PREFS, Context.MODE_PRIVATE);
    }

    static Bundle read(Context context) {
        Bundle status = context.getContentResolver().call(URI, READ, null, null);
        return status == null ? Bundle.EMPTY : status;
    }

    static IBinder lease(Bundle status) { return status.getBinder(LEASE); }
    static Rect buttonBounds(Bundle status) { return status.getParcelable(BUTTON_BOUNDS, Rect.class); }
    static int bottomInsetDelta(Bundle status) { return status.getInt(BOTTOM_INSET_DELTA); }
    static String state(Bundle status) { return status.getString(STATE, "waiting"); }
    static boolean inputReady(Bundle status) { return status.getBoolean(INPUT); }
    static boolean suppressed(Bundle status) { return status.getBoolean(SUPPRESSED); }
    static boolean relayAvailable(Bundle status) { return status.getBoolean(RELAY_AVAILABLE); }
    static boolean relayActive(Bundle status) { return status.getBoolean(RELAY_ACTIVE); }
    static long calibrationGeneration(Bundle status) { return status.getLong(GENERATION); }
    static String classicGeometry(Bundle status) { return status.getString(CLASSIC, ""); }
    static String gestureGeometry(Bundle status) { return status.getString(GESTURE, ""); }

    static NavigationCalibration calibration(Bundle status) {
        return NavigationCalibration.combine(classicGeometry(status), gestureGeometry(status));
    }

    static void startCalibration(Context context) {
        context.getContentResolver().call(URI, START_CALIBRATION, null, null);
    }

    static void publishCalibration(Context context, int mode, long generation, String data) {
        String field = mode == NavigationConfig.THREE_BUTTON ? CLASSIC : GESTURE;
        Bundle sample = new Bundle();
        sample.putLong(GENERATION, generation);
        sample.putString(field, data);
        context.getContentResolver().call(URI, CALIBRATION, field, sample);
    }

    static void publishPreferences(Context context, boolean enabled, boolean keepBottom, int iconStyle) {
        Bundle preferences = new Bundle();
        preferences.putBoolean(NavigationConfig.ENABLED, enabled);
        preferences.putBoolean(NavigationConfig.BOTTOM_GESTURES, keepBottom);
        preferences.putInt(NavigationConfig.ICON_STYLE, iconStyle);
        context.getContentResolver().call(URI, PREFERENCES, null, preferences);
    }

    static void publishNavigation(Context context, String state, IBinder lease, Rect bounds) {
        publishNavigation(context, state, lease, bounds, 0);
    }

    static void publishNavigation(Context context, String state, IBinder lease, Rect bounds, int insetDelta) {
        Bundle status = new Bundle();
        status.putString(STATE, state);
        status.putBinder(LEASE, lease);
        status.putParcelable(BUTTON_BOUNDS, bounds);
        status.putInt(BOTTOM_INSET_DELTA, insetDelta);
        context.getContentResolver().call(URI, NAVIGATION, null, status);
    }

    static void publishInput(Context context, boolean ready, boolean suppressed,
            boolean relayAvailable, boolean relayActive) {
        Bundle status = new Bundle();
        status.putBoolean(INPUT, ready);
        status.putBoolean(SUPPRESSED, suppressed);
        status.putBoolean(RELAY_AVAILABLE, relayAvailable);
        status.putBoolean(RELAY_ACTIVE, relayActive);
        context.getContentResolver().call(URI, INPUT, null, status);
    }

    @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
        throw new UnsupportedOperationException();
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
