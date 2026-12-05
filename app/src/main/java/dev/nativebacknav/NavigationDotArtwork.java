package dev.nativebacknav;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** Replaces only the visible artwork of the three native navigation buttons. */
final class NavigationDotArtwork {
    private static final long IDLE_MILLIS = 15_000L;
    private static final float DOT_RADIUS_DP = 3f;
    private static final float DOT_OPACITY = 0.65f;

    private final SystemNavigationBar navigation;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable showIdleDots = this::showIfIdle;
    private final Set<View> pressedButtons = new HashSet<>();
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Field iconPaint;
    private final Method tintColor;
    private final Field screenOn;
    private final Field transientShown;
    private final Field keyguardShowing;
    private int style = NavigationConfig.ORIGINAL_ICONS;
    private boolean available;
    private boolean dotsVisible;

    NavigationDotArtwork(XposedModule module, ClassLoader loader, SystemNavigationBar navigation)
            throws ReflectiveOperationException {
        this.navigation = navigation;
        String namespace = "com.android.systemui.navigationbar.views.";
        Class<?> controller = Class.forName(namespace + "NavigationBar", false, loader);
        Class<?> barView = Class.forName(namespace + "NavigationBarView", false, loader);
        Class<?> button = Class.forName(namespace + "buttons.KeyButtonView", false, loader);
        Class<?> drawable = Class.forName(namespace + "buttons.KeyButtonDrawable", false, loader);
        Class<?> wakefulness = Class.forName(controller.getName() + "$7", false, loader);
        Class<?> keyguard = Class.forName(controller.getName() + "$13", false, loader);
        iconPaint = RomMembers.field(drawable, "mIconPaint");
        tintColor = RomMembers.method(PorterDuffColorFilter.class, "getColor");
        screenOn = RomMembers.field(barView, "mScreenOn");
        transientShown = RomMembers.field(controller, "mTransientShown");
        keyguardShowing = RomMembers.field(barView, "mIsKeyguardShowing");
        Method draw = RomMembers.method(drawable, "draw", Canvas.class);
        Method accessibility = RomMembers.method(button, "performAccessibilityActionInternal", int.class, Bundle.class);
        Field wakefulnessOwner = RomMembers.field(wakefulness, "this$0");
        Field keyguardOwner = RomMembers.field(keyguard, "this$0");
        List<Method> barCallbacks = List.of(
                RomMembers.method(controller, "setWindowState", int.class, int.class, int.class),
                RomMembers.method(controller, "checkNavBarModes"));
        List<Method> wakeCallbacks = List.of(
                RomMembers.method(wakefulness, "onFinishedGoingToSleep"),
                RomMembers.method(wakefulness, "onStartedWakingUp"));
        Method keyguardCallback = RomMembers.method(keyguard, "onKeyguardShowingChanged");

        List<XposedInterface.HookHandle> hooks = new ArrayList<>();
        try {
            hooks.add(module.hook(draw).intercept(chain -> {
                if (dotsVisible && drawDot((Drawable) chain.getThisObject(), (Canvas) chain.getArg(0))) return null;
                return chain.proceed();
            }));
            hooks.add(module.hook(accessibility).intercept(chain -> {
                int action = (int) chain.getArg(0);
                if (style == NavigationConfig.IDLE_DOT_ICONS && (action == AccessibilityNodeInfo.ACTION_CLICK
                        || action == AccessibilityNodeInfo.ACTION_LONG_CLICK)
                        && navigation.isNativeButton((View) chain.getThisObject())) {
                    setDotsVisible(false);
                    scheduleIdle();
                }
                return chain.proceed();
            }));
            for (Method method : barCallbacks) hooks.add(observeState(module, method, null));
            for (Method method : wakeCallbacks) hooks.add(observeState(module, method, wakefulnessOwner));
            hooks.add(observeState(module, keyguardCallback, keyguardOwner));
        } catch (RuntimeException | LinkageError error) {
            for (XposedInterface.HookHandle hook : hooks) hook.unhook();
            throw error;
        }
    }

    private XposedInterface.HookHandle observeState(XposedModule module, Method method, Field owner) {
        return module.hook(method).intercept(chain -> {
            Object result = chain.proceed();
            Object source = chain.getThisObject();
            if (style != NavigationConfig.ORIGINAL_ICONS
                    && (owner == null ? source : owner.get(source)) == navigation.activeController()) refresh();
            return result;
        });
    }

    void setStyle(int style) {
        int next = NavigationConfig.sanitizeIconStyle(style);
        if (this.style == next) return;
        suspend();
        this.style = next;
        refresh();
    }

    void refresh() {
        try {
            if (!canShowDots()) {
                suspend();
                return;
            }
            if (style == NavigationConfig.ALWAYS_DOT_ICONS) {
                available = true;
                setDotsVisible(true);
                return;
            }
            boolean released = pressedButtons.removeIf(button -> !button.isShown());
            if (!available || released) {
                available = true;
                scheduleIdle();
            }
        } catch (ReflectiveOperationException error) {
            suspend();
            Log.w(NavigationConfig.TAG, "Could not update navigation idle state", error);
        }
    }

    void onButtonTouch(View button, MotionEvent event) {
        if (style != NavigationConfig.IDLE_DOT_ICONS) return;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                refresh();
                if (!available) return;
                pressedButtons.add(button);
                main.removeCallbacks(showIdleDots);
                setDotsVisible(false);
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pressedButtons.remove(button)) scheduleIdle();
            }
            default -> { }
        }
    }

    void suspend() {
        main.removeCallbacks(showIdleDots);
        available = false;
        pressedButtons.clear();
        setDotsVisible(false);
    }

    void dump(PrintWriter writer) {
        writer.println("  NativeBackNav dots style=" + style + " available=" + available
                + " dots=" + dotsVisible + " pressed=" + pressedButtons.size());
    }

    private void scheduleIdle() {
        main.removeCallbacks(showIdleDots);
        if (available && pressedButtons.isEmpty()) main.postDelayed(showIdleDots, IDLE_MILLIS);
    }

    private void showIfIdle() {
        refresh();
        if (available && pressedButtons.isEmpty()) setDotsVisible(true);
    }

    private void setDotsVisible(boolean visible) {
        if (dotsVisible == visible) return;
        dotsVisible = visible;
        navigation.invalidateNativeButtons();
    }

    private boolean canShowDots() throws IllegalAccessException {
        if (style == NavigationConfig.ORIGINAL_ICONS) return false;
        Object bar = navigation.activeController();
        View view = navigation.hybridView(bar);
        if (view == null || !view.isShown() || !screenOn.getBoolean(view)) return false;
        if (style == NavigationConfig.ALWAYS_DOT_ICONS) return true;
        return !transientShown.getBoolean(bar)
                && !Boolean.TRUE.equals(keyguardShowing.get(view))
                && navigation.canSampleAppearance(bar, view);
    }

    private boolean drawDot(Drawable drawable, Canvas canvas) throws ReflectiveOperationException {
        if (!canShowDots()) return false;
        View button = navigation.nativeButtonWithDrawable(drawable);
        if (button == null) return false;
        Rect bounds = drawable.getBounds();
        if (bounds.isEmpty()) return false;
        Paint original = (Paint) iconPaint.get(drawable);
        if (!(original.getColorFilter() instanceof PorterDuffColorFilter tint)) return false;
        int color = (int) tintColor.invoke(tint);
        dotPaint.setColor(color);
        dotPaint.setAlpha(Math.round(Color.alpha(color) * original.getAlpha() / 255f * DOT_OPACITY));
        float radius = Math.min(DOT_RADIUS_DP * button.getResources().getDisplayMetrics().density,
                Math.min(bounds.width(), bounds.height()) / 2f);
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, dotPaint);
        return true;
    }
}
