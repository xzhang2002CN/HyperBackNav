package dev.nativebacknav;

import android.graphics.Rect;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.view.WindowManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/** Keep the MIUI keyboard clipboard aligned with the keyboard when the nav inset grows. */
final class ClipboardPanelLayout {
    private record Correction(IBinder lease, Rect navigation, int extraInset) {}
    private volatile Correction correction;

    ClipboardPanelLayout(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> layout = Class.forName("android.view.WindowLayout", false, loader);
        Class<?> state = Class.forName("android.view.InsetsState", false, loader);
        Class<?> frames = Class.forName("android.window.ClientWindowFrames", false, loader);
        Method compute = RomMembers.method(layout, "computeFrames", WindowManager.LayoutParams.class,
                state, Rect.class, Rect.class, int.class, int.class, int.class, int.class, float.class, frames);
        Field frame = RomMembers.field(frames, "frame");
        Field attachedFrame = RomMembers.field(frames, "attachedFrame");
        module.hook(compute).intercept(chain -> {
            Object result = chain.proceed();
            Correction current = correction;
            if (current == null) return result;
            WindowManager.LayoutParams attrs = (WindowManager.LayoutParams) chain.getArg(0);
            if (!"com.miui.phrase".equals(attrs.packageName)
                    || attrs.type != WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                    || attrs.width != WindowManager.LayoutParams.MATCH_PARENT || attrs.height <= 0
                    || (attrs.gravity & Gravity.VERTICAL_GRAVITY_MASK) != Gravity.BOTTOM
                    || !attrs.getTitle().toString().startsWith("PopupWindow:")) return result;
            Rect display = (Rect) chain.getArg(3);
            Object out = chain.getArg(9);
            Rect panel = (Rect) frame.get(out);
            Rect parent = (Rect) attachedFrame.get(out);
            if (!current.lease().isBinderAlive() || parent == null
                    || display.width() != current.navigation().width()
                    || display.bottom != current.navigation().bottom
                    || panel.width() != display.width()
                    || panel.bottom != current.navigation().top
                    || panel.height() <= current.extraInset()) return result;
            int requested = Math.round(attrs.height * (float) chain.getArg(8));
            // The popup retains its original requested size and is shifted upward by the bar inset.
            // Let its list remeasure in the shorter window, with the bottom still above the keys.
            panel.top = Math.max(panel.top, panel.bottom - requested + current.extraInset());
            return result;
        });
    }

    void update(Bundle status) {
        IBinder lease = RuntimeStatus.lease(status);
        Rect bounds = RuntimeStatus.buttonBounds(status);
        int extraInset = RuntimeStatus.bottomInsetDelta(status);
        correction = status.getBoolean(NavigationConfig.ENABLED, false) && lease != null
                && bounds != null && extraInset > 0 ? new Correction(lease, bounds, extraInset) : null;
    }
}
