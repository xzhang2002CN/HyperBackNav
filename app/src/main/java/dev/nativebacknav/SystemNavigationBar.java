package dev.nativebacknav;

import android.app.KeyguardManager;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.drawable.Drawable;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ImageView;

import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Executor;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** Selects the OEM three-button branches only for the default display's local navigation view. */
final class SystemNavigationBar {
    private static final String NAVIGATION = "com.android.systemui.navigationbar.views.";
    private static final int TOUCHABLE_INSETS_FRAME = 0;
    private static final int TOUCHABLE_INSETS_REGION = 3;
    private static final int APPEARANCE_LIGHT_STATUS_BARS = 8;
    private static final Executor STATUS = Executors.newSingleThreadExecutor();
    private final Field displayId;
    private final Field controllerMode;
    private final Field controllerView;
    private final Field inflaterMode;
    private final Field viewMode;
    private final Field insetsProviders;
    private final Method insetType;
    private final Method getInsetSize;
    private final Method insetSize;
    private final Method insetFlags;
    private final Method getBack;
    private final Method getHome;
    private final Method getRecents;
    private final Field currentButton;
    private final Field imeVisible;
    private final Field navBarHelper;
    private final Field imeDrawsNavBar;
    private final Field navbarFlags;
    private final Field showSwipeUpUi;
    private final Field controllerLightBar;
    private final Field lightBarMode;
    private final Field navigationLight;
    private final Field forceDarkForScrim;
    private final Field barAppearance;
    private final Field transitionMode;
    private final Field keyguardShowing;
    private final Method touchableInsets;
    private final Field touchableRegion;
    private final Method addInsetsListener;
    private final Method removeInsetsListener;
    private final Method setWindowInsets;
    private final Method getViewRoot;
    private final Field rootWindow;
    private final Object insetsListener;
    private final Method attach;
    private final Method detach;
    private final Method layout;
    private final Method navIcons;
    private final Method homeDrawable;
    private final Method updateStates;
    private final Method updateNavigationColors;
    private final Method barAttributesChanged;
    private final Method dumpNavigation;
    private final Method navParams;
    private final Method imeWindowStatus;
    private final Method isImeVisible;
    private final Method modeChanged;
    private final Method keyTouch;
    private final Method shouldShowSwipeUpUi;
    private final Field navigationWindowState;
    private final boolean enabled;
    private final boolean needsCalibration;
    private final NavigationCalibration calibration;
    private final int[] gestureThickness = new int[NavigationCalibration.ROTATIONS];
    private final int[] gestureEdge = new int[NavigationCalibration.ROTATIONS];
    private final int[] bottomInsetDelta = new int[NavigationCalibration.ROTATIONS];
    private final IBinder lease = new Binder();
    private final List<Method> nativeButtons;
    private final List<XposedInterface.HookHandle> hooks = new ArrayList<>();
    private boolean committed;
    private boolean keyboardReportedVisible;
    private Object attachedBar;
    private View observedView;
    private View.OnLayoutChangeListener layoutListener;
    private String lastStatus;
    private Rect lastBounds;
    private int lastInsetDelta;
    private NativeButtonTapFallback tapFallback;
    private NavigationBarAppearance appearance;
    private NavigationDotArtwork dotArtwork;
    private ContentObserver appearanceObserver;
    private ContentObserver runtimeObserver;
    private boolean launcherForeground;
    private boolean relayActive;
    private Region launcherTouchRegion;
    private long lastCalibrationGeneration;
    private String lastCalibrationSample;
    private int lastCalibrationMode = -1;
    private final ThreadLocal<Boolean> classicKeyFeedback = new ThreadLocal<>();

    static void install(XposedModule module, ClassLoader loader, boolean enabled,
            NavigationCalibration calibration, boolean needsCalibration) throws Exception {
        SystemNavigationBar bar = new SystemNavigationBar(loader, enabled, calibration, needsCalibration);
        try {
            if (enabled && !NavigationConfig.isVerifiedRom()) {
                bar.tapFallback = new NativeButtonTapFallback(bar);
                bar.tapFallback.install(module, loader);
            }
            bar.installHooks(module);
            bar.committed = true;
            if (enabled) {
                try {
                    bar.appearance = new NavigationBarAppearance(module, loader, bar);
                } catch (Exception | LinkageError error) {
                    Log.w(NavigationConfig.TAG, "Kept original navigation appearance", error);
                }
                try {
                    bar.dotArtwork = new NavigationDotArtwork(module, loader, bar);
                } catch (Exception | LinkageError error) {
                    Log.w(NavigationConfig.TAG, "Navigation dot artwork unavailable", error);
                }
                if (bar.tapFallback == null) {
                    try {
                        bar.tapFallback = new NativeButtonTapFallback(bar);
                        bar.tapFallback.install(module, loader);
                    } catch (Exception | LinkageError error) {
                        bar.tapFallback = null;
                        Log.w(NavigationConfig.TAG, "Missed bottom-tap recovery unavailable", error);
                    }
                }
            }
            Log.i(NavigationConfig.TAG, "SystemUI profile ready; configured=" + enabled);
        } catch (RuntimeException | LinkageError error) {
            for (XposedInterface.HookHandle hook : bar.hooks) hook.unhook();
            throw error;
        }
    }

    private SystemNavigationBar(ClassLoader loader, boolean enabled,
            NavigationCalibration calibration, boolean needsCalibration) throws ReflectiveOperationException {
        this.enabled = enabled;
        this.calibration = calibration;
        this.needsCalibration = needsCalibration;
        Class<?> controller = Class.forName(NAVIGATION + "NavigationBar", false, loader);
        Class<?> inflater = Class.forName(NAVIGATION + "NavigationBarInflaterView", false, loader);
        Class<?> view = Class.forName(NAVIGATION + "NavigationBarView", false, loader);
        Class<?> lightBar = Class.forName("com.android.systemui.statusbar.phone.LightBarControllerImpl", false, loader);
        Class<?> button = Class.forName(NAVIGATION + "buttons.KeyButtonView", false, loader);
        Class<?> launcherProxy = Class.forName("com.android.systemui.LauncherProxyService", false, loader);
        Class<?> insetsInfo = Class.forName("android.view.ViewTreeObserver$InternalInsetsInfo");
        Class<?> insetsCallback = Class.forName("android.view.ViewTreeObserver$OnComputeInternalInsetsListener");
        Class<?> windowSession = Class.forName("android.view.IWindowSession$Stub$Proxy");
        Class<?> window = Class.forName("android.view.IWindow");
        Class<?> viewRoot = Class.forName("android.view.ViewRootImpl");
        Class<?> provider = Class.forName("android.view.InsetsFrameProvider");
        Class<?> appearanceRegion = Class.forName("[Lcom.android.internal.view.AppearanceRegion;");
        Class<?> letterboxDetails = Class.forName("[Lcom.android.internal.statusbar.LetterboxDetails;");
        displayId = RomMembers.field(controller, "mDisplayId");
        controllerMode = RomMembers.field(controller, "mNavBarMode");
        controllerView = RomMembers.field(controller, "mView");
        inflaterMode = RomMembers.field(inflater, "mNavBarMode");
        viewMode = RomMembers.field(view, "mNavBarMode");
        imeVisible = RomMembers.field(controller, "mImeVisible");
        navBarHelper = RomMembers.field(controller, "mNavBarHelper");
        imeDrawsNavBar = RomMembers.field(view, "mImeDrawsImeNavBar");
        navbarFlags = RomMembers.field(view, "mNavbarFlags");
        showSwipeUpUi = RomMembers.field(view, "mShowSwipeUpUi");
        controllerLightBar = RomMembers.field(controller, "mLightBarController");
        navigationWindowState = RomMembers.field(controller, "mNavigationBarWindowState");
        lightBarMode = RomMembers.field(lightBar, "mNavigationMode");
        navigationLight = RomMembers.field(lightBar, "mNavigationLight");
        forceDarkForScrim = RomMembers.field(lightBar, "mForceDarkForScrim");
        barAppearance = RomMembers.field(controller, "mAppearance");
        transitionMode = RomMembers.field(controller, "mTransitionMode");
        keyguardShowing = RomMembers.field(view, "mIsKeyguardShowing");
        touchableInsets = RomMembers.method(insetsInfo, "setTouchableInsets", int.class);
        touchableRegion = RomMembers.field(insetsInfo, "touchableRegion");
        addInsetsListener = RomMembers.method(ViewTreeObserver.class, "addOnComputeInternalInsetsListener", insetsCallback);
        removeInsetsListener = RomMembers.method(ViewTreeObserver.class, "removeOnComputeInternalInsetsListener", insetsCallback);
        setWindowInsets = RomMembers.method(windowSession, "setInsets", window, int.class, Rect.class, Rect.class, Region.class);
        getViewRoot = RomMembers.method(View.class, "getViewRootImpl");
        rootWindow = RomMembers.field(viewRoot, "mWindow");
        insetsListener = Proxy.newProxyInstance(insetsCallback.getClassLoader(), new Class<?>[] {insetsCallback},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> NavigationConfig.TAG;
                    default -> {
                        try {
                            if (eligibleController(attachedBar)) updateTouchableInsets(attachedBar, args[0]);
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            Log.w(NavigationConfig.TAG, "Could not adjust navigation touch insets", error);
                        }
                        yield null;
                    }
                });
        attach = RomMembers.method(controller, "onViewAttached");
        detach = RomMembers.method(controller, "onViewDetached");
        layout = RomMembers.method(inflater, "getDefaultLayout");
        navIcons = RomMembers.method(view, "updateNavButtonIcons");
        homeDrawable = RomMembers.method(view, "getHomeDrawable");
        updateStates = RomMembers.method(view, "updateStates");
        updateNavigationColors = RomMembers.method(lightBar, "updateNavigation");
        barAttributesChanged = RomMembers.method(controller, "onSystemBarAttributesChanged", int.class,
                int.class, appearanceRegion, boolean.class, int.class, int.class, String.class, letterboxDetails);
        dumpNavigation = RomMembers.method(view, "dump", PrintWriter.class);
        navParams = RomMembers.method(controller, "getBarLayoutParamsForRotation", int.class);
        imeWindowStatus = RomMembers.method(controller, "setImeWindowStatus",
                int.class, int.class, int.class, boolean.class);
        isImeVisible = RomMembers.method(navBarHelper.getType(), "isImeVisible", int.class);
        modeChanged = RomMembers.method(controller, "setNavBarMode", int.class);
        keyTouch = RomMembers.method(button, "onTouchEvent", MotionEvent.class);
        shouldShowSwipeUpUi = RomMembers.method(launcherProxy, "shouldShowSwipeUpUI");
        insetsProviders = RomMembers.field(WindowManager.LayoutParams.class, "providedInsets");
        insetType = RomMembers.method(provider, "getType");
        getInsetSize = RomMembers.method(provider, "getInsetsSize");
        insetSize = RomMembers.method(provider, "setInsetsSize", Insets.class);
        insetFlags = RomMembers.method(provider, "setFlags", int.class, int.class);
        getBack = RomMembers.method(view, "getBackButton");
        getHome = RomMembers.method(view, "getHomeButton");
        getRecents = RomMembers.method(view, "getRecentsButton");
        nativeButtons = List.of(getBack, getHome, getRecents);
        currentButton = RomMembers.field(getBack.getReturnType(), "mCurrentView");
    }

    private void installHooks(XposedModule module) {
        hooks.add(module.hook(attach).intercept(chain -> {
            Object result = chain.proceed();
            Object controller = chain.getThisObject();
            if (committed && displayId.getInt(controller) == Display.DEFAULT_DISPLAY) observe(controller);
            return result;
        }));
        hooks.add(module.hook(detach).intercept(chain -> {
            if (chain.getThisObject() == attachedBar) {
                if (layoutListener != null) observedView.removeOnLayoutChangeListener(layoutListener);
                if (tapFallback != null) tapFallback.clearBounds();
                stopObservingAppearance();
                stopObservingRuntime();
                stopObservingInsets();
                if (dotArtwork != null) dotArtwork.suspend();
                publish(observedView.getContext(), "waiting");
                attachedBar = null;
                observedView = null;
                layoutListener = null;
                launcherTouchRegion = null;
            }
            return chain.proceed();
        }));
        hooks.add(module.hook(modeChanged).intercept(chain -> {
            Object result = chain.proceed();
            if (chain.getThisObject() == attachedBar && observedView != null) {
                View view = observedView;
                view.post(() -> {
                    checkButtons(view);
                    readRuntime(view);
                });
            }
            return result;
        }));
        if (!enabled) return;
        hooks.add(module.hook(layout).intercept(chain -> {
            View view = (View) chain.getThisObject();
            if (!eligible(view, inflaterMode)) return chain.proceed();
            Object value = localThreeButton(chain, view, inflaterMode);
            if (value instanceof String buttons && buttons.contains("home")
                    && buttons.contains("recent") && buttons.contains("back")) return buttons;
            int resource = view.getResources().getIdentifier("config_navBarLayout", "string", NavigationConfig.SYSTEM_UI);
            if (resource != 0) return view.getResources().getString(resource);
            return value;
        }));
        hooks.add(module.hook(navIcons).intercept(chain -> {
            View view = (View) chain.getThisObject();
            if (!eligible(view, viewMode)) return chain.proceed();
            return useClassicHomeUi(chain, view, true);
        }));
        for (Method method : List.of(homeDrawable, updateStates)) {
            hooks.add(module.hook(method).intercept(chain -> {
                View view = (View) chain.getThisObject();
                if (!eligible(view, viewMode)) return chain.proceed();
                return useClassicHomeUi(chain, view, false);
            }));
        }
        hooks.add(module.hook(updateNavigationColors).intercept(chain -> {
            Object lightBar = chain.getThisObject();
            if (!eligibleController(attachedBar) || controllerLightBar.get(attachedBar) != lightBar) {
                return chain.proceed();
            }
            if (appearance != null && appearance.hasSample(attachedBar)) return null;
            boolean originalDarkIcons = navigationLight.getBoolean(lightBar);
            if (!originalDarkIcons && preferDarkButtons(lightBar)) navigationLight.setBoolean(lightBar, true);
            try {
                return localThreeButton(chain, lightBar, lightBarMode);
            } finally {
                navigationLight.setBoolean(lightBar, originalDarkIcons);
            }
        }));
        hooks.add(module.hook(barAttributesChanged).intercept(chain -> {
            Object result = chain.proceed();
            Object controller = chain.getThisObject();
            if (displayId.getInt(controller) == Display.DEFAULT_DISPLAY) {
                boolean launcher = NavigationConfig.LAUNCHER.equals(chain.getArg(6));
                if (launcher != launcherForeground) {
                    launcherForeground = launcher;
                    View view = (View) controllerView.get(controller);
                    if (view != null) view.requestLayout();
                }
            }
            if (hybridView(controller) != null) {
                if (appearance != null) appearance.refresh(controller);
                Object lightBar = controllerLightBar.get(controller);
                if (lightBar != null) updateNavigationColors.invoke(lightBar);
            }
            return result;
        }));
        hooks.add(module.hook(dumpNavigation).intercept(chain -> {
            Object result = chain.proceed();
            if (chain.getThisObject() == observedView && attachedBar != null) {
                PrintWriter writer = (PrintWriter) chain.getArg(0);
                writer.println("  NativeBackNav appearance profile=" + (appearance != null));
                writer.println("  NativeBackNav launcher=" + launcherForeground + " tap relay=" + relayActive
                        + " launcherTouchable=" + launcherTouchRegion + " calibrated=" + (calibration != null)
                        + " strip=" + launcherGestureStrip(attachedBar, observedView)
                        + " ime=" + keyboardVisible(attachedBar, observedView));
                if (appearance != null) appearance.dump(attachedBar, writer);
                if (dotArtwork != null) dotArtwork.dump(writer);
            }
            return result;
        }));
        hooks.add(module.hook(shouldShowSwipeUpUi).intercept(chain ->
                Boolean.TRUE.equals(classicKeyFeedback.get()) ? false : chain.proceed()));
        hooks.add(module.hook(keyTouch).intercept(chain -> {
            View button = (View) chain.getThisObject();
            if (attachedBar == null || !eligibleController(attachedBar) || observedView == null
                    || !isNativeButton(button)) return chain.proceed();
            if (dotArtwork != null) dotArtwork.onButtonTouch(button, (MotionEvent) chain.getArg(0));
            classicKeyFeedback.set(true);
            try {
                return chain.proceed();
            } finally {
                classicKeyFeedback.remove();
            }
        }));
        hooks.add(module.hook(navParams).intercept(chain -> {
            Object controller = chain.getThisObject();
            WindowManager.LayoutParams params = (WindowManager.LayoutParams) chain.proceed();
            View view = (View) controllerView.get(controller);
            int rotation = (int) chain.getArg(0);
            if (view != null && eligibleController(controller) && rotation >= 0
                    && rotation < NavigationCalibration.ROTATIONS) {
                int edge = NavigationCalibration.edge(params);
                gestureEdge[rotation] = edge;
                gestureThickness[rotation] = edge == 0 ? 0 : NavigationCalibration.thickness(params, edge);
                extendToNativeButtonSize(view, params, rotation, edge);
            }
            return params;
        }));
        hooks.add(module.hook(setWindowInsets).intercept(chain -> {
            // ViewRoot may union a SurfaceControl touchable region after all inset listeners.
            View view = observedView;
            if (!launcherForeground || view == null || !eligibleController(attachedBar)) return chain.proceed();
            Object root = getViewRoot.invoke(view);
            if (root == null || rootWindow.get(root) != chain.getArg(0)) return chain.proceed();
            Rect strip = launcherGestureStrip(attachedBar, view);
            if (strip == null) return chain.proceed();
            Region published = (Region) chain.getArg(4);
            View frame = view.getRootView();
            Region touch = (int) chain.getArg(1) == TOUCHABLE_INSETS_REGION && published != null
                    ? new Region(published) : new Region(0, 0, frame.getWidth(), frame.getHeight());
            touch.op(strip, Region.Op.DIFFERENCE);
            launcherTouchRegion = touch;
            return chain.proceed(new Object[] {chain.getArg(0), TOUCHABLE_INSETS_REGION,
                    chain.getArg(2), chain.getArg(3), touch});
        }));
        hooks.add(module.hook(imeWindowStatus).intercept(chain -> {
            Object result = chain.proceed();
            Object controller = chain.getThisObject();
            if (displayId.getInt(controller) != Display.DEFAULT_DISPLAY
                    || (int) chain.getArg(0) != Display.DEFAULT_DISPLAY) return result;
            // The China ROM skips updating NavigationBar.mImeVisible in gesture mode.
            boolean showing = (boolean) isImeVisible.invoke(navBarHelper.get(controller), chain.getArg(1));
            if (showing != keyboardReportedVisible) {
                keyboardReportedVisible = showing;
                View view = (View) controllerView.get(controller);
                if (view != null && eligibleController(controller)) {
                    view.requestLayout();
                    if (appearance != null) appearance.refresh(controller);
                    if (dotArtwork != null) dotArtwork.refresh();
                    Object lightBar = controllerLightBar.get(controller);
                    if (lightBar != null) updateNavigationColors.invoke(lightBar);
                }
            }
            return result;
        }));
    }

    private void updateTouchableInsets(Object controller, Object info) throws ReflectiveOperationException {
        View view = (View) controllerView.get(controller);
        if (view == null) return;
        launcherTouchRegion = null;
        if (!keyboardVisible(controller, view)) {
            Rect strip = launcherGestureStrip(controller, view);
            if (strip != null) {
                View frame = view.getRootView();
                Region touch = new Region(0, 0, frame.getWidth(), frame.getHeight());
                touch.op(strip, Region.Op.DIFFERENCE);
                ((Region) touchableRegion.get(info)).set(touch);
                touchableInsets.invoke(info, TOUCHABLE_INSETS_REGION);
                launcherTouchRegion = touch;
                return;
            }
            touchableInsets.invoke(info, TOUCHABLE_INSETS_FRAME);
            return;
        }
        if (imeOwnsNavigationBar(view)) return;

        // The MIUI keyboard has its own controls in the otherwise empty ends of this frame.
        Region buttons = new Region();
        int[] origin = new int[2];
        for (Method dispatcher : nativeButtons) {
            View button = touchableButton(dispatcher, view);
            if (button == null) continue;
            button.getLocationInWindow(origin);
            buttons.union(new Rect(origin[0], origin[1],
                    origin[0] + button.getWidth(), origin[1] + button.getHeight()));
        }
        ((Region) touchableRegion.get(info)).set(buttons);
        touchableInsets.invoke(info, TOUCHABLE_INSETS_REGION);
    }

    private Rect launcherGestureStrip(Object controller, View view) throws IllegalAccessException {
        Display display = view.getDisplay();
        if (!launcherForeground || !relayActive || tapFallback == null || tapFallback.bounds() == null
                || display == null || !view.isShown() || navigationWindowState.getInt(controller) != 0
                || keyboardVisible(controller, view)) return null;
        KeyguardManager keyguard = view.getContext().getSystemService(KeyguardManager.class);
        if (keyguard == null || keyguard.isKeyguardLocked()) return null;
        int rotation = display.getRotation();
        int size = gestureThickness[rotation];
        int edge = gestureEdge[rotation];
        if (calibration != null) {
            NavigationCalibration.Bar stock = calibration.gesture[rotation];
            edge = stock.edge();
            size = stock.scaled(stock.frame(), view.getResources().getDisplayMetrics().densityDpi);
        }
        if (size <= 0) return null;
        View root = view.getRootView();
        Rect frame = new Rect(0, 0, root.getWidth(), root.getHeight());
        Rect strip = new Rect(frame);
        switch (edge) {
            case Gravity.BOTTOM -> strip.top = frame.bottom - size;
            case Gravity.LEFT -> strip.right = size;
            case Gravity.RIGHT -> strip.left = frame.right - size;
            default -> { return null; }
        }
        return strip;
    }

    private boolean keyboardVisible(Object controller, View view) throws IllegalAccessException {
        WindowInsets insets = view.getRootWindowInsets();
        return keyboardReportedVisible || imeVisible.getBoolean(controller)
                || (insets != null && insets.isVisible(WindowInsets.Type.ime()));
    }

    private boolean imeOwnsNavigationBar(View view) throws IllegalAccessException {
        return imeDrawsNavBar.getBoolean(view) && (navbarFlags.getInt(view) & 2) != 0;
    }

    private boolean preferDarkButtons(Object lightBar) throws IllegalAccessException {
        View view = hybridView(attachedBar);
        return view != null && canSampleAppearance(attachedBar, view)
                && transitionMode.getInt(attachedBar) == 0
                && !Boolean.TRUE.equals(keyguardShowing.get(view))
                && !forceDarkForScrim.getBoolean(lightBar)
                && (barAppearance.getInt(attachedBar) & APPEARANCE_LIGHT_STATUS_BARS) != 0;
    }

    private boolean eligible(View view, Field mode) throws IllegalAccessException {
        Display display = view.getDisplay();
        if (display == null) display = view.getContext().getDisplay();
        return committed && display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY
                && mode.getInt(view) == NavigationConfig.GESTURAL;
    }

    private boolean eligibleController(Object controller) throws IllegalAccessException {
        return committed && controller != null && displayId.getInt(controller) == Display.DEFAULT_DISPLAY
                && controllerMode.getInt(controller) == NavigationConfig.GESTURAL;
    }

    private static Object localThreeButton(XposedInterface.Chain chain, Object owner, Field mode) throws Throwable {
        int actual = mode.getInt(owner);
        mode.setInt(owner, NavigationConfig.THREE_BUTTON);
        try {
            return chain.proceed();
        } finally {
            mode.setInt(owner, actual);
        }
    }

    private Object useClassicHomeUi(XposedInterface.Chain chain, View view, boolean classicMode) throws Throwable {
        boolean actual = showSwipeUpUi.getBoolean(view);
        showSwipeUpUi.setBoolean(view, false);
        try {
            return classicMode ? localThreeButton(chain, view, viewMode) : chain.proceed();
        } finally {
            showSwipeUpUi.setBoolean(view, actual);
        }
    }

    private void extendToNativeButtonSize(View view, WindowManager.LayoutParams params,
            int rotation, int edge) throws ReflectiveOperationException {
        bottomInsetDelta[rotation] = 0;
        if (edge == 0) return;
        int density = view.getResources().getDisplayMetrics().densityDpi;
        NavigationCalibration.Bar stock = calibration == null ? null : calibration.classic[rotation];
        if (stock == null || calibration.gesture[rotation].edge() != edge) {
            if (!NavigationConfig.isVerifiedRom()) return;
            // On the verified ROM the button width resource also measures the stock frame and inset.
            int widthId = view.getResources().getIdentifier("navigation_bar_width", "dimen", "android");
            if (widthId == 0) return;
            int size = view.getResources().getDimensionPixelSize(widthId);
            stock = new NavigationCalibration.Bar(edge, size, size, NavigationCalibration.USE_FRAME, density);
        }
        if (edge == Gravity.BOTTOM) params.height = stock.scaled(stock.frame(), density);
        else params.width = stock.scaled(stock.frame(), density);
        Object[] providers = (Object[]) insetsProviders.get(params);
        if (providers == null) return;
        for (Object provider : providers) {
            int type = (int) insetType.invoke(provider);
            if (type == WindowInsets.Type.navigationBars()) {
                int stockInset = stock.scaled(stock.navigation(), density);
                if (edge == Gravity.BOTTOM) {
                    Insets original = (Insets) getInsetSize.invoke(provider);
                    int nativeInset = original == null ? gestureThickness[rotation] : original.bottom;
                    int hybridInset = stockInset < 0 ? params.height : stockInset;
                    bottomInsetDelta[rotation] = Math.max(0, hybridInset - nativeInset);
                }
                insetSize.invoke(provider, NavigationCalibration.onEdge(stockInset, edge));
                insetFlags.invoke(provider, 0, 1);
            } else if (type == WindowInsets.Type.tappableElement() && stock.tappable() != NavigationCalibration.ABSENT) {
                insetSize.invoke(provider, NavigationCalibration.onEdge(stock.scaled(stock.tappable(), density), edge));
            }
        }
    }

    private NavigationCalibration.Bar readStockBar(Object controller, int rotation, int density)
            throws ReflectiveOperationException {
        WindowManager.LayoutParams params = (WindowManager.LayoutParams) navParams.invoke(controller, rotation);
        int edge = NavigationCalibration.edge(params);
        int navigation = NavigationCalibration.ABSENT;
        int tappable = NavigationCalibration.ABSENT;
        Object[] providers = (Object[]) insetsProviders.get(params);
        if (providers != null && edge != 0) {
            for (Object provider : providers) {
                int type = (int) insetType.invoke(provider);
                if (type == WindowInsets.Type.navigationBars()) {
                    navigation = NavigationCalibration.onEdge((Insets) getInsetSize.invoke(provider), edge);
                } else if (type == WindowInsets.Type.tappableElement()) {
                    tappable = NavigationCalibration.onEdge((Insets) getInsetSize.invoke(provider), edge);
                }
            }
        }
        return new NavigationCalibration.Bar(edge, NavigationCalibration.thickness(params, edge),
                navigation, tappable, density);
    }

    private void observe(Object controller) throws ReflectiveOperationException {
        View view = (View) controllerView.get(controller);
        if (view == null) return;
        boolean newView = view != observedView;
        if (layoutListener != null) observedView.removeOnLayoutChangeListener(layoutListener);
        if (newView) {
            stopObservingAppearance();
            stopObservingRuntime();
            stopObservingInsets();
            if (dotArtwork != null) dotArtwork.suspend();
        }
        attachedBar = controller;
        observedView = view;
        if (enabled && newView) addInsetsListener.invoke(view.getViewTreeObserver(), insetsListener);
        observeAppearance(view);
        observeRuntime(view);
        layoutListener = (changed, a, b, c, d, e, f, g, h) -> checkButtons(changed);
        view.addOnLayoutChangeListener(layoutListener);
        view.post(() -> {
            checkButtons(view);
            try {
                if (eligibleController(controller) && controllerLightBar.get(controller) != null) {
                    updateNavigationColors.invoke(controllerLightBar.get(controller));
                }
            } catch (ReflectiveOperationException error) {
                Log.w(NavigationConfig.TAG, "Could not refresh the stock button tint", error);
            }
        });
    }

    private void observeRuntime(View view) {
        if (runtimeObserver != null) return;
        runtimeObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) { readRuntime(view); }
        };
        view.getContext().getContentResolver().registerContentObserver(RuntimeStatus.URI, false, runtimeObserver);
        readRuntime(view);
    }

    private void stopObservingInsets() throws ReflectiveOperationException {
        if (!enabled || observedView == null) return;
        ViewTreeObserver observer = observedView.getViewTreeObserver();
        if (observer.isAlive()) removeInsetsListener.invoke(observer, insetsListener);
    }

    private void stopObservingRuntime() {
        if (runtimeObserver == null || observedView == null) return;
        observedView.getContext().getContentResolver().unregisterContentObserver(runtimeObserver);
        runtimeObserver = null;
    }

    private void readRuntime(View view) {
        Context context = view.getContext();
        STATUS.execute(() -> {
            try {
                Bundle status = RuntimeStatus.read(context);
                view.post(() -> {
                    if (view != observedView) return;
                    boolean armed = RuntimeStatus.relayActive(status)
                            && status.getBoolean(NavigationConfig.BOTTOM_GESTURES, true);
                    if (relayActive != armed) {
                        relayActive = armed;
                        view.requestLayout();
                    }
                    long generation = RuntimeStatus.calibrationGeneration(status);
                    if (generation != 0 && !status.getBoolean(NavigationConfig.ENABLED, false)) {
                        sampleStockGeometry(view, status, generation);
                    }
                });
            } catch (RuntimeException error) {
                Log.w(NavigationConfig.TAG, "Could not read navigation runtime state", error);
            }
        });
    }

    private void sampleStockGeometry(View view, Bundle status, long generation) {
        try {
            int mode = controllerMode.getInt(attachedBar);
            if ((mode != NavigationConfig.THREE_BUTTON && mode != NavigationConfig.GESTURAL)
                    || (enabled && mode == NavigationConfig.GESTURAL)
                    || Settings.Secure.getInt(view.getContext().getContentResolver(), "navigation_mode", -1) != mode
                    || (mode == NavigationConfig.GESTURAL && NavigationCalibration.decodeBars(
                            RuntimeStatus.classicGeometry(status)) == null)) return;
            int density = view.getResources().getDisplayMetrics().densityDpi;
            NavigationCalibration.Bar[] bars = new NavigationCalibration.Bar[NavigationCalibration.ROTATIONS];
            for (int rotation = 0; rotation < bars.length; rotation++) {
                bars[rotation] = readStockBar(attachedBar, rotation, density);
            }
            String sample = NavigationCalibration.encodeBars(bars);
            if (generation == lastCalibrationGeneration && mode == lastCalibrationMode
                    && sample.equals(lastCalibrationSample)) return;
            lastCalibrationGeneration = generation;
            lastCalibrationMode = mode;
            lastCalibrationSample = sample;
            STATUS.execute(() -> {
                try {
                    RuntimeStatus.publishCalibration(view.getContext(), mode, generation, sample);
                } catch (RuntimeException error) {
                    Log.w(NavigationConfig.TAG, "Could not publish measured navigation geometry", error);
                }
            });
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(NavigationConfig.TAG, "Stock navigation geometry is unavailable", error);
            publish(view.getContext(), "geometry_error");
        }
    }

    private void observeAppearance(View view) {
        if (appearanceObserver != null || dotArtwork == null) return;
        Handler main = new Handler(Looper.getMainLooper());
        Context context = view.getContext();
        ContentObserver observer = new ContentObserver(main) {
            @Override public void onChange(boolean selfChange) {
                STATUS.execute(() -> {
                    try {
                        Bundle prefs = RuntimeStatus.read(context);
                        main.post(() -> {
                            if (appearanceObserver != this) return;
                            if (dotArtwork != null) {
                                int previous = prefs.getBoolean(NavigationConfig.IDLE_DOTS)
                                        ? NavigationConfig.IDLE_DOT_ICONS : NavigationConfig.ORIGINAL_ICONS;
                                dotArtwork.setStyle(prefs.getInt(NavigationConfig.ICON_STYLE, previous));
                            }
                        });
                    } catch (RuntimeException error) {
                        Log.w(NavigationConfig.TAG, "Could not read navigation appearance preferences", error);
                    }
                });
            }
        };
        try {
            context.getContentResolver().registerContentObserver(RuntimeStatus.APPEARANCE_URI, false, observer);
            appearanceObserver = observer;
            observer.onChange(false);
        } catch (RuntimeException error) {
            Log.w(NavigationConfig.TAG, "Could not observe navigation appearance preferences", error);
        }
    }

    private void stopObservingAppearance() {
        if (appearanceObserver == null || observedView == null) return;
        observedView.getContext().getContentResolver().unregisterContentObserver(appearanceObserver);
        appearanceObserver = null;
    }

    private void checkButtons(View view) {
        if (view != observedView || attachedBar == null) return;
        if (dotArtwork != null) dotArtwork.refresh();
        try {
            if (!enabled) {
                publish(view.getContext(), needsCalibration ? "needs_calibration" : "inactive");
            } else if (!eligibleController(attachedBar)) {
                if (tapFallback != null) tapFallback.clearBounds();
                publish(view.getContext(), "waiting");
            } else if (view.getWidth() > 0
                    && hasButton(getBack, view) && hasButton(getHome, view) && hasButton(getRecents, view)) {
                if (tapFallback != null) tapFallback.updateBounds(view);
                if (appearance != null) appearance.refresh(attachedBar);
                publish(view.getContext(), "active");
            } else if (view.getWidth() > 0) {
                if (tapFallback != null) tapFallback.clearBounds();
                publish(view.getContext(), "waiting");
            }
        } catch (Exception error) {
            Log.e(NavigationConfig.TAG, "Cannot verify navigation buttons", error);
            publish(view.getContext(), "error");
        }
    }

    private boolean hasButton(Method button, View view) throws Exception {
        return currentButton.get(button.invoke(view)) instanceof View;
    }

    boolean isNativeButton(View candidate) throws ReflectiveOperationException {
        if (observedView == null) return false;
        for (Method dispatcher : nativeButtons) {
            if (currentButton.get(dispatcher.invoke(observedView)) == candidate) return true;
        }
        return false;
    }

    View nativeButtonWithDrawable(Drawable drawable) throws ReflectiveOperationException {
        if (observedView == null) return null;
        for (Method dispatcher : nativeButtons) {
            if (touchableButton(dispatcher, observedView) instanceof ImageView button
                    && button.getDrawable() == drawable) return button;
        }
        return null;
    }

    void invalidateNativeButtons() {
        if (observedView == null) return;
        try {
            for (Method dispatcher : nativeButtons) {
                if (currentButton.get(dispatcher.invoke(observedView)) instanceof View button) button.invalidate();
            }
        } catch (ReflectiveOperationException error) {
            Log.w(NavigationConfig.TAG, "Could not refresh native button artwork", error);
        }
    }

    private View touchableButton(Method dispatcher, View navigationView) throws ReflectiveOperationException {
        Object candidate = currentButton.get(dispatcher.invoke(navigationView));
        if (candidate instanceof View button && button.isShown()
                && button.isEnabled() && button.isClickable()) return button;
        return null;
    }

    Object activeController() { return attachedBar; }

    View hybridView(Object controller) throws IllegalAccessException {
        return controller == attachedBar && eligibleController(controller) ? observedView : null;
    }

    boolean canSampleAppearance(Object controller, View view) throws IllegalAccessException {
        return view.isShown() && navigationWindowState.getInt(controller) == 0
                && !keyboardVisible(controller, view);
    }

    Rect appearanceBounds(View view) throws ReflectiveOperationException {
        Rect bounds = new Rect();
        int[] origin = new int[2];
        for (Method dispatcher : nativeButtons) {
            View button = touchableButton(dispatcher, view);
            if (button == null) continue;
            button.getLocationOnScreen(origin);
            bounds.union(origin[0], origin[1], origin[0] + button.getWidth(), origin[1] + button.getHeight());
        }
        return bounds;
    }

    View buttonAt(float x, float y) throws ReflectiveOperationException {
        View view = observedView;
        Object controller = attachedBar;
        if (view == null || !eligibleController(controller) || !view.isShown()
                || navigationWindowState.getInt(controller) != 0
                || imeOwnsNavigationBar(view)) return null;
        int[] origin = new int[2];
        for (Method dispatcher : nativeButtons) {
            View button = touchableButton(dispatcher, view);
            if (button == null) continue;
            button.getLocationOnScreen(origin);
            if (x >= origin[0] && x < origin[0] + button.getWidth()
                    && y >= origin[1] && y < origin[1] + button.getHeight()) return button;
        }
        return null;
    }

    boolean isCurrentFrame(View frame) {
        return observedView != null && observedView.getRootView() == frame;
    }

    private void publish(Context context, String state) {
        boolean active = "active".equals(state);
        Rect bounds = active && tapFallback != null ? tapFallback.bounds() : null;
        Display currentDisplay = observedView == null ? null : observedView.getDisplay();
        int insetDelta = active && currentDisplay != null ? bottomInsetDelta[currentDisplay.getRotation()] : 0;
        if (state.equals(lastStatus) && java.util.Objects.equals(bounds, lastBounds) && insetDelta == lastInsetDelta) return;
        lastStatus = state;
        lastBounds = bounds;
        lastInsetDelta = insetDelta;
        IBinder activeLease = active ? (tapFallback != null ? tapFallback.endpoint() : lease) : null;
        STATUS.execute(() -> {
            try {
                RuntimeStatus.publishNavigation(context, state, activeLease, bounds, insetDelta);
                Log.i(NavigationConfig.TAG, "SystemUI navigation=" + state);
            } catch (RuntimeException error) {
                Log.w(NavigationConfig.TAG, "Runtime state could not be published", error);
            }
        });
    }
}
