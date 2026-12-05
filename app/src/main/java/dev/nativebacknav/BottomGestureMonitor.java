package dev.nativebacknav;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.SurfaceControl;
import android.view.ViewConfiguration;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;

import io.github.libxposed.api.XposedModule;

/** Controls only the default display's original MiuiHome swipe-up spy surface. */
final class BottomGestureMonitor {
    private static final String MONITOR_NAME = "[Gesture Monitor] swipe-up";
    private static final int DISCOVERY_ATTEMPTS = 180;
    private final Class<?> inputService;
    private final Field contextField;
    private final Field monitorsField;
    private final Field surfaceField;
    private final Field handleField;
    private final Field nameField;
    private final Field uidField;
    private final Field displayField;
    private final Method findService;
    private final Method showSurface;
    private final Method hideSurface;
    private final Method monitorGestureInput;
    private final Handler worker;
    private final Runnable refresh = this::refresh;
    private final Runnable discover = this::discover;
    private int remainingAttempts = DISCOVERY_ATTEMPTS;
    private Object service;
    private Context context;
    private SurfaceControl surface;
    private boolean hidden;
    private int launcherUid = -1;
    private LauncherTapRelay tapRelay;
    private ClipboardPanelLayout clipboardPanel;

    static void install(XposedModule module, ClassLoader loader)
            throws ReflectiveOperationException {
        BottomGestureMonitor monitor = new BottomGestureMonitor(loader);
        try {
            monitor.tapRelay = new LauncherTapRelay(module, loader, monitor.inputService);
        } catch (Exception | LinkageError error) {
            Log.w(NavigationConfig.TAG, "Kept original launcher tap timing", error);
        }
        try {
            monitor.clipboardPanel = new ClipboardPanelLayout(module, loader);
        } catch (Exception | LinkageError error) {
            Log.w(NavigationConfig.TAG, "Kept original clipboard panel layout", error);
        }
        monitor.worker.post(monitor.discover);
        module.hook(monitor.monitorGestureInput).intercept(chain -> {
            Object result = chain.proceed();
            if (result != null && MONITOR_NAME.equals(chain.getArg(1))
                    && (int) chain.getArg(3) == Display.DEFAULT_DISPLAY) {
                Object service = chain.getThisObject();
                monitor.worker.post(() -> {
                    monitor.service = service;
                    monitor.discover();
                });
            }
            return result;
        });
        Log.i(NavigationConfig.TAG, "System framework profile ready");
    }

    private BottomGestureMonitor(ClassLoader loader) throws ReflectiveOperationException {
        inputService = Class.forName("com.android.server.input.InputManagerService", false, loader);
        Class<?> monitor = Class.forName("com.android.server.input.GestureMonitorSpyWindow", false, loader);
        Class<?> serviceManager = Class.forName("android.os.ServiceManager");
        findService = RomMembers.method(serviceManager, "checkService", String.class);
        monitorGestureInput = RomMembers.method(inputService, "createSpyWindowGestureMonitor",
                IBinder.class, String.class, SurfaceControl.class, int.class, int.class, int.class);
        contextField = RomMembers.field(inputService, "mContext");
        monitorsField = RomMembers.field(inputService, "mInputMonitors");
        surfaceField = RomMembers.field(monitor, "mInputSurface");
        handleField = RomMembers.field(monitor, "mWindowHandle");
        Class<?> handle = handleField.getType();
        nameField = RomMembers.field(handle, "name");
        uidField = RomMembers.field(handle, "ownerUid");
        displayField = RomMembers.field(handle, "displayId");
        showSurface = RomMembers.method(SurfaceControl.Transaction.class, "show", SurfaceControl.class);
        hideSurface = RomMembers.method(SurfaceControl.Transaction.class, "hide", SurfaceControl.class);
        HandlerThread thread = new HandlerThread(NavigationConfig.TAG);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    private void discover() {
        worker.removeCallbacks(discover);
        try {
            if (service == null) service = findService.invoke(null, "input");
            if (inputService.isInstance(service)) {
                Context candidate = (Context) contextField.get(service);
                SurfaceControl next = findLauncherSurface(service, candidate);
                if (next != null) {
                    if (surface != next) {
                        restore();
                        surface = next;
                        hidden = false;
                    }
                    if (context == null) connect(candidate);
                    refresh();
                    if (surface.isValid()) return;
                }
            } else {
                service = null;
            }
        } catch (Exception | LinkageError error) {
            restore();
            if (remainingAttempts == DISCOVERY_ATTEMPTS || remainingAttempts == 1) {
                Log.w(NavigationConfig.TAG, "Could not match MiuiHome's bottom gesture window", error);
            }
        }
        if (remainingAttempts-- > 0) worker.postDelayed(discover, 1_000);
    }

    private SurfaceControl findLauncherSurface(Object service, Context candidate) throws ReflectiveOperationException {
        Map<?, ?> registered = (Map<?, ?>) monitorsField.get(service);
        Object[] snapshot;
        synchronized (registered) {
            snapshot = registered.values().toArray();
        }
        SurfaceControl match = null;
        int matchUid = -1;
        for (Object monitor : snapshot) {
            Object handle = handleField.get(monitor);
            if (handle == null || !MONITOR_NAME.equals(nameField.get(handle))
                    || displayField.getInt(handle) != Display.DEFAULT_DISPLAY) continue;
            String[] owners = candidate.getPackageManager().getPackagesForUid(uidField.getInt(handle));
            if (owners == null || !Arrays.asList(owners).contains(NavigationConfig.LAUNCHER)) continue;
            SurfaceControl next = (SurfaceControl) surfaceField.get(monitor);
            if (next == null || !next.isValid()) continue;
            if (match != null && match != next) return null;
            match = next;
            matchUid = uidField.getInt(handle);
        }
        launcherUid = matchUid;
        return match;
    }

    private void connect(Context candidate) {
        context = candidate;
        ContentObserver observer = new ContentObserver(worker) {
            @Override public void onChange(boolean selfChange) { scheduleRefresh(); }
        };
        context.getContentResolver().registerContentObserver(RuntimeStatus.URI, false, observer);
        context.getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor("navigation_mode"), false, observer);
    }

    private void scheduleRefresh() {
        worker.removeCallbacks(refresh);
        worker.post(refresh);
    }

    private void refresh() {
        if (context == null) return;
        try {
            boolean ready = surface != null && surface.isValid();
            Bundle state = RuntimeStatus.read(context);
            if (clipboardPanel != null) clipboardPanel.update(state);
            boolean suppress = ready && state.getBoolean(NavigationConfig.ENABLED, false)
                    && !state.getBoolean(NavigationConfig.BOTTOM_GESTURES, true)
                    && Settings.Secure.getInt(context.getContentResolver(), "navigation_mode", -1)
                    == NavigationConfig.GESTURAL;
            if (suppress) {
                IBinder lease = RuntimeStatus.lease(state);
                suppress = lease != null && lease.isBinderAlive();
            }
            if (ready && suppress != hidden) setHidden(suppress);
            if (tapRelay != null) {
                tapRelay.update(state, launcherUid, ViewConfiguration.get(context).getScaledTouchSlop(),
                        ready && !hidden && state.getBoolean(NavigationConfig.ENABLED, false)
                                && !suppress);
            }
            RuntimeStatus.publishInput(context, ready, ready && hidden,
                    tapRelay != null, tapRelay != null && tapRelay.active());
        } catch (Exception | LinkageError error) {
            if (tapRelay != null) tapRelay.update(Bundle.EMPTY, -1, 0, false);
            if (clipboardPanel != null) clipboardPanel.update(Bundle.EMPTY);
            Log.w(NavigationConfig.TAG, "Could not apply bottom gesture state", error);
            restore();
            try {
                RuntimeStatus.publishInput(context, false, false, false, false);
            } catch (RuntimeException ignored) {
                // The provider may be restarting. Keep the original gesture monitor visible.
            }
        }
    }

    private void setHidden(boolean hide) throws ReflectiveOperationException {
        try (SurfaceControl.Transaction transaction = new SurfaceControl.Transaction()) {
            (hide ? hideSurface : showSurface).invoke(transaction, surface);
            transaction.apply();
        }
        hidden = hide;
        Log.i(NavigationConfig.TAG, "MiuiHome bottom gesture monitor=" + (hide ? "paused" : "active"));
    }

    private void restore() {
        if (!hidden || surface == null || !surface.isValid()) return;
        try {
            setHidden(false);
        } catch (Exception error) {
            Log.w(NavigationConfig.TAG, "Could not restore the original bottom gesture surface", error);
        }
    }
}
