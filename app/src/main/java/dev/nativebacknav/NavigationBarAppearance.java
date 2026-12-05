package dev.nativebacknav;

import android.graphics.Rect;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.View;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** Directs the stock compositor sampler to the visible buttons instead of the missing home handle. */
final class NavigationBarAppearance {
    private static final int MODE_TRANSPARENT = 0;
    private static final int MODE_SEMI_TRANSPARENT = 1;
    private static final int MODE_TRANSLUCENT = 2;
    private static final int MODE_LIGHTS_OUT_TRANSPARENT = 6;

    private final SystemNavigationBar navigation;
    private final Field callbackOwner;
    private final Field samplingHelper;
    private final Field samplingBounds;
    private final Field samplingEnabled;
    private final Field listenerRegistered;
    private final Field requestedBounds;
    private final Field windowHasBlurs;
    private final Field stopLayer;
    private final Field lastLuma;
    private final Field transitionMode;
    private final Field transientShown;
    private final Field keyguardShowing;
    private final Field screenOn;
    private final Method start;
    private final Method updateRect;
    private final Method dumpSampler;

    NavigationBarAppearance(XposedModule module, ClassLoader loader, SystemNavigationBar navigation)
            throws ReflectiveOperationException {
        this.navigation = navigation;
        String views = "com.android.systemui.navigationbar.views.";
        Class<?> controller = Class.forName(views + "NavigationBar", false, loader);
        Class<?> view = Class.forName(views + "NavigationBarView", false, loader);
        Class<?> callback = Class.forName(views + "NavigationBar$9", false, loader);
        callbackOwner = RomMembers.field(callback, "this$0");
        samplingHelper = RomMembers.field(controller, "mRegionSamplingHelper");
        samplingBounds = RomMembers.field(controller, "mSamplingBounds");
        transitionMode = RomMembers.field(controller, "mTransitionMode");
        transientShown = RomMembers.field(controller, "mTransientShown");
        keyguardShowing = RomMembers.field(view, "mIsKeyguardShowing");
        screenOn = RomMembers.field(view, "mScreenOn");
        Class<?> helper = samplingHelper.getType();
        samplingEnabled = RomMembers.field(helper, "mSamplingEnabled");
        listenerRegistered = RomMembers.field(helper, "mSamplingListenerRegistered");
        requestedBounds = RomMembers.field(helper, "mSamplingRequestBounds");
        windowHasBlurs = RomMembers.field(helper, "mWindowHasBlurs");
        stopLayer = RomMembers.field(helper, "mRegisteredStopLayer");
        lastLuma = RomMembers.field(helper, "mLastMedianLuma");
        start = RomMembers.method(helper, "start", Rect.class);
        updateRect = RomMembers.method(helper, "updateSamplingRect");
        dumpSampler = RomMembers.method(helper, "dump", String.class, PrintWriter.class);
        Method sampledRegion = RomMembers.method(callback, "getSampledRegion", View.class);
        Method darknessChanged = RomMembers.method(callback, "onRegionDarknessChanged", boolean.class);
        List<XposedInterface.HookHandle> hooks = new ArrayList<>();
        try {
            hooks.add(module.hook(sampledRegion).intercept(chain -> {
                Object bar = callbackOwner.get(chain.getThisObject());
                View navView = navigation.hybridView(bar);
                if (navView == null) return chain.proceed();
                Rect bounds = (Rect) samplingBounds.get(bar);
                if (canSample(bar, navView)) {
                    bounds.set(navigation.appearanceBounds(navView));
                } else {
                    bounds.setEmpty();
                }
                return bounds;
            }));
            hooks.add(module.hook(darknessChanged).intercept(chain -> {
                Object bar = callbackOwner.get(chain.getThisObject());
                View navView = navigation.hybridView(bar);
                if (navView == null) return chain.proceed();
                if (!canSample(bar, navView)) return null;
                return chain.proceed();
            }));
        } catch (RuntimeException | LinkageError error) {
            for (XposedInterface.HookHandle hook : hooks) hook.unhook();
            throw error;
        }
    }

    void refresh(Object bar) {
        try {
            View view = navigation.hybridView(bar);
            if (view == null || !view.isAttachedToWindow()) return;
            Object helper = samplingHelper.get(bar);
            Rect bounds = (Rect) samplingBounds.get(bar);
            if (!canSample(bar, view)) {
                updateRect.invoke(helper);
                return;
            }
            bounds.set(navigation.appearanceBounds(view));
            if (!bounds.isEmpty()
                    && (!samplingEnabled.getBoolean(helper) || !bounds.equals(requestedBounds.get(helper)))) {
                start.invoke(helper, bounds);
            }
        } catch (ReflectiveOperationException error) {
            Log.w(NavigationConfig.TAG, "Could not refresh navigation color sampling", error);
        }
    }

    void dump(Object bar, PrintWriter writer) throws ReflectiveOperationException {
        View view = navigation.hybridView(bar);
        if (view == null) return;
        writer.println("  NativeBackNav can sample=" + canSample(bar, view)
                + " bounds=" + samplingBounds.get(bar));
        dumpSampler.invoke(samplingHelper.get(bar), "  ", writer);
    }

    boolean hasSample(Object bar) throws IllegalAccessException {
        View view = navigation.hybridView(bar);
        if (view == null || !canSample(bar, view)) return false;
        Object helper = samplingHelper.get(bar);
        return samplingEnabled.getBoolean(helper) && !windowHasBlurs.getBoolean(helper)
                && listenerRegistered.getBoolean(helper)
                && stopLayer.get(helper) instanceof SurfaceControl surface && surface.isValid()
                && lastLuma.getFloat(helper) >= 0;
    }

    private boolean canSample(Object bar, View view) throws IllegalAccessException {
        if (!navigation.canSampleAppearance(bar, view) || !screenOn.getBoolean(view)
                || Boolean.TRUE.equals(keyguardShowing.get(view)) || transientShown.getBoolean(bar)) return false;
        int mode = transitionMode.getInt(bar);
        return mode == MODE_TRANSPARENT || mode == MODE_LIGHTS_OUT_TRANSPARENT || isTranslucent(bar);
    }

    private boolean isTranslucent(Object bar) throws IllegalAccessException {
        int mode = transitionMode.getInt(bar);
        return mode == MODE_SEMI_TRANSPARENT || mode == MODE_TRANSLUCENT;
    }
}
