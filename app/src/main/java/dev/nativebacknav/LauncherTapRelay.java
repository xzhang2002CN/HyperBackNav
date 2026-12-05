package dev.nativebacknav;

import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;

import java.lang.reflect.Method;
import java.util.ArrayDeque;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** Uses the ROM's existing WMS pointer listener, which continues receiving input after pilfer. */
final class LauncherTapRelay {
    private static final int TAP = IBinder.FIRST_CALL_TRANSACTION;
    private static final int HANDLED = IBinder.FIRST_CALL_TRANSACTION;
    private static final long REPLAY_WINDOW_MS = 550;

    interface Receiver {
        void onTap(ButtonTapTracker.Tap tap, IBinder receipt);
    }

    static IBinder endpoint(Receiver receiver) {
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                if (code != TAP) return super.onTransact(code, data, reply, flags);
                if (Binder.getCallingUid() != Process.SYSTEM_UID) return false;
                MotionEvent down = MotionEvent.CREATOR.createFromParcel(data);
                MotionEvent up = MotionEvent.CREATOR.createFromParcel(data);
                receiver.onTap(new ButtonTapTracker.Tap(down, up), data.readStrongBinder());
                return true;
            }
        };
    }

    static void confirm(IBinder receipt) {
        if (receipt == null) return;
        Parcel data = Parcel.obtain();
        try {
            receipt.transact(HANDLED, data, null, IBinder.FLAG_ONEWAY);
        } catch (RemoteException error) {
            Log.w(NavigationConfig.TAG, "Navigation tap relay receipt expired", error);
        } finally {
            data.recycle();
        }
    }

    private record Target(IBinder endpoint, Rect bounds, int slop, int launcherUid) {}
    private record HandledTap(float x, float y, long releaseTime, Target target) {}

    private final ButtonTapTracker tracker = new ButtonTapTracker();
    private final ArrayDeque<HandledTap> handled = new ArrayDeque<>();
    private final Method eventId;
    private final Method eventDisplay;
    private volatile Target target;
    private Target trackedTarget;
    private long ignoredReplayDown = -1;

    LauncherTapRelay(XposedModule module, ClassLoader loader, Class<?> inputService)
            throws ReflectiveOperationException {
        Class<?> dispatcher = Class.forName("com.android.server.wm.PointerEventDispatcher", false, loader);
        Method onInput = RomMembers.method(dispatcher, "onInputEvent", InputEvent.class);
        Method inject = RomMembers.method(inputService, "injectInputEventToTarget",
                InputEvent.class, int.class, int.class, boolean.class, String[].class);
        eventId = RomMembers.method(InputEvent.class, "getId");
        eventDisplay = RomMembers.method(InputEvent.class, "getDisplayId");
        XposedInterface.HookHandle pointer = module.hook(onInput).intercept(chain -> {
            if (chain.getArg(0) instanceof MotionEvent event) observe(event);
            return chain.proceed();
        });
        try {
            module.hook(inject).intercept(chain -> {
                try {
                    if (chain.getArg(0) instanceof MotionEvent event && skipLauncherReplay(event)) return true;
                } catch (ReflectiveOperationException error) {
                    Log.w(NavigationConfig.TAG, "Kept original launcher replay", error);
                }
                return chain.proceed();
            });
        } catch (RuntimeException | LinkageError error) {
            pointer.unhook();
            throw error;
        }
    }

    void update(Bundle state, int launcherUid, int slop, boolean enabled) {
        IBinder endpoint = RuntimeStatus.lease(state);
        Rect bounds = RuntimeStatus.buttonBounds(state);
        Target next = enabled && launcherUid >= 0 && endpoint != null && bounds != null && !bounds.isEmpty()
                ? new Target(endpoint, bounds, slop, launcherUid) : null;
        if (!java.util.Objects.equals(next, target)) target = next;
    }

    boolean active() { return target != null && target.endpoint().isBinderAlive(); }

    private void observe(MotionEvent event) {
        Target active = target;
        if (active != trackedTarget) {
            tracker.reset();
            trackedTarget = active;
        }
        if (active == null || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return;
        try {
            if ((int) eventDisplay.invoke(event) != Display.DEFAULT_DISPLAY) return;
            // The InputReader origin occupies the high two bits with the value zero.
            if ((eventId.invoke(event) instanceof Integer id) && (id >>> 30) == 0) {
                ButtonTapTracker.Tap tap = tracker.accept(event, active.bounds(), active.slop());
                if (tap != null) relay(active, tap);
            }
        } catch (Exception | LinkageError error) {
            tracker.reset();
            Log.w(NavigationConfig.TAG, "Navigation tap relay unavailable", error);
        }
    }

    private void relay(Target active, ButtonTapTracker.Tap tap) throws RemoteException {
        try (tap) {
            MotionEvent down = tap.down();
            HandledTap dispatched = new HandledTap(down.getRawX(), down.getRawY(), tap.up().getEventTime(), active);
            IBinder receipt = new Binder() {
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                        throws RemoteException {
                    if (code != HANDLED) return super.onTransact(code, data, reply, flags);
                    if (Binder.getCallingUid() != Process.SYSTEM_UID || target != active) return false;
                    synchronized (handled) {
                        if (handled.size() == 8) handled.removeFirst();
                        handled.addLast(dispatched);
                    }
                    return true;
                }
            };
            Parcel data = Parcel.obtain();
            try {
                down.writeToParcel(data, 0);
                tap.up().writeToParcel(data, 0);
                data.writeStrongBinder(receipt);
                active.endpoint().transact(TAP, data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }
    }

    private boolean skipLauncherReplay(MotionEvent event) throws ReflectiveOperationException {
        Target active = target;
        if (active == null || Binder.getCallingUid() != active.launcherUid()
                || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                || (int) eventDisplay.invoke(event) > Display.DEFAULT_DISPLAY
                || event.getPointerCount() != 1) return false;
        synchronized (handled) {
            int action = event.getActionMasked();
            if (action != MotionEvent.ACTION_DOWN) {
                if (event.getDownTime() != ignoredReplayDown) return false;
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) ignoredReplayDown = -1;
                return true;
            }
            ignoredReplayDown = -1;
            // MiuiHome replays a tap only after waiting for another bottom gesture. Match the
            // one-finger stream against an already handled physical tap in the same navbar.
            long now = SystemClock.uptimeMillis();
            var iterator = handled.iterator();
            while (iterator.hasNext()) {
                HandledTap previous = iterator.next();
                if (previous.target() != active || now - previous.releaseTime() > REPLAY_WINDOW_MS) {
                    iterator.remove();
                } else if (Math.abs(event.getRawX() - previous.x()) <= active.slop()
                        && Math.abs(event.getRawY() - previous.y()) <= active.slop()) {
                    iterator.remove();
                    ignoredReplayDown = event.getDownTime();
                    Log.d(NavigationConfig.TAG, "Ignored MiuiHome's already handled button tap");
                    return true;
                }
            }
        }
        return false;
    }
}
