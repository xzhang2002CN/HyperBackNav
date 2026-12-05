package dev.nativebacknav;

import android.graphics.Rect;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Trace;
import android.util.Log;
import android.view.Choreographer;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import io.github.libxposed.api.XposedModule;

/**
 * This ROM sometimes dispatches a bottom tap only to observer channels.
 * Recover that tap on the original visible button without claiming the pointer stream.
 */
final class NativeButtonTapFallback {
    private static final String MONITOR_NAME = "NativeBackNavButtons";
    private final SystemNavigationBar navigation;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Method getInputManager;
    private final Method monitorGestureInput;
    private final Method getInputChannel;
    private final Method disposeMonitor;
    private final Method disposeReceiver;
    private final Class<?> listener;
    private final Constructor<?> receiverConstructor;
    private final ButtonTapTracker tracker = new ButtonTapTracker();
    private final IBinder endpoint = LauncherTapRelay.endpoint(this::scheduleTap);
    private Object monitor;
    private Object receiver;
    private Rect navigationBounds;
    private int tapSlop;
    private long nativeDownTime = -1;
    private long nativeUpTime = -1;
    private long recoveredDownTime = -1;

    NativeButtonTapFallback(SystemNavigationBar navigation) throws ReflectiveOperationException {
        this.navigation = navigation;
        Class<?> manager = Class.forName("android.hardware.input.InputManagerGlobal");
        Class<?> inputMonitor = Class.forName("android.view.InputMonitor");
        Class<?> inputReceiver = Class.forName("android.view.InputEventReceiver");
        Class<?> inputChannel = Class.forName("android.view.InputChannel");
        String simpleReceiver = "android.view.BatchedInputEventReceiver$SimpleBatchedInputEventReceiver";
        Class<?> batched = Class.forName(simpleReceiver);
        listener = Class.forName(simpleReceiver + "$InputEventListener");
        getInputManager = RomMembers.method(manager, "getInstance");
        monitorGestureInput = RomMembers.method(manager, "monitorGestureInput", String.class, int.class);
        getInputChannel = RomMembers.method(inputMonitor, "getInputChannel");
        disposeMonitor = RomMembers.method(inputMonitor, "dispose");
        disposeReceiver = RomMembers.method(inputReceiver, "dispose");
        receiverConstructor = batched.getDeclaredConstructor(
                inputChannel, Looper.class, Choreographer.class, listener);
        receiverConstructor.setAccessible(true);
    }

    void install(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> frame = Class.forName("com.android.systemui.navigationbar.views.NavigationBarFrame", false, loader);
        Method dispatch = RomMembers.method(frame, "dispatchTouchEvent", MotionEvent.class);
        module.hook(dispatch).intercept(chain -> {
            MotionEvent event = (MotionEvent) chain.getArg(0);
            if (navigation.isCurrentFrame((View) chain.getThisObject())) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) nativeDownTime = event.getDownTime();
                if (event.getActionMasked() == MotionEvent.ACTION_UP) nativeUpTime = event.getDownTime();
            }
            return chain.proceed();
        });
    }

    Rect bounds() { return navigationBounds; }

    IBinder endpoint() { return endpoint; }

    void updateBounds(View view) {
        int[] origin = new int[2];
        view.getLocationOnScreen(origin);
        tapSlop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        navigationBounds = new Rect(origin[0], origin[1],
                origin[0] + view.getWidth(), origin[1] + view.getHeight());
        if (monitor != null) return;
        try {
            monitor = monitorGestureInput.invoke(getInputManager.invoke(null), MONITOR_NAME, Display.DEFAULT_DISPLAY);
            if (monitor == null) return;
            Object callback = Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{ listener },
                    (proxy, method, arguments) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "equals" -> proxy == arguments[0];
                                default -> MONITOR_NAME;
                            };
                        }
                        if (arguments[0] instanceof MotionEvent event
                                && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) trackTap(event);
                        return false;
                    });
            receiver = receiverConstructor.newInstance(getInputChannel.invoke(monitor),
                    Looper.getMainLooper(), Choreographer.getInstance(), callback);
            Log.i(NavigationConfig.TAG, "Navigation button tap monitor bound");
        } catch (Exception | LinkageError error) {
            Log.w(NavigationConfig.TAG, "Could not start the navigation button tap monitor", error);
            clearBounds();
        }
    }

    void clearBounds() {
        navigationBounds = null;
        tracker.reset();
        nativeDownTime = -1;
        nativeUpTime = -1;
        recoveredDownTime = -1;
        dispose(disposeReceiver, receiver);
        receiver = null;
        dispose(disposeMonitor, monitor);
        monitor = null;
    }

    private static void dispose(Method method, Object owner) {
        if (owner == null) return;
        try {
            method.invoke(owner);
        } catch (ReflectiveOperationException error) {
            Log.w(NavigationConfig.TAG, "Could not release the navigation button tap monitor", error);
        }
    }

    private void trackTap(MotionEvent event) {
        ButtonTapTracker.Tap tap = tracker.accept(event, navigationBounds, tapSlop);
        if (tap != null) scheduleTap(tap, null);
    }

    private void scheduleTap(ButtonTapTracker.Tap tap, IBinder receipt) {
        // Foreground delivery normally arrives first. Give its receiver one small scheduling
        // margin before deciding that the dispatcher sent this tap only to observers.
        if (!main.postDelayed(() -> recoverTap(tap, receipt), 8)) tap.close();
    }

    private void recoverTap(ButtonTapTracker.Tap tap, IBinder receipt) {
        try (tap) {
            MotionEvent down = tap.down();
            MotionEvent up = tap.up();
            long downTime = down.getDownTime();
            if (navigationBounds == null || (receipt == null && nativeDownTime == downTime)) return;
            View button = navigation.buttonAt(down.getRawX(), down.getRawY());
            if (button == null || navigation.buttonAt(up.getRawX(), up.getRawY()) != button) return;
            if (nativeUpTime == downTime || recoveredDownTime == downTime) {
                LauncherTapRelay.confirm(receipt);
                return;
            }
            int[] origin = new int[2];
            button.getLocationOnScreen(origin);
            down.setLocation(down.getRawX() - origin[0], down.getRawY() - origin[1]);
            up.setLocation(up.getRawX() - origin[0], up.getRawY() - origin[1]);
            Trace.beginSection("NativeBackNav: recover button tap");
            try {
                if (button.dispatchTouchEvent(down) && button.dispatchTouchEvent(up)) {
                    recoveredDownTime = downTime;
                    LauncherTapRelay.confirm(receipt);
                }
            } finally {
                Trace.endSection();
            }
        } catch (Exception error) {
            Log.w(NavigationConfig.TAG, "Stock button could not receive the recovered tap", error);
        }
    }
}
