package dev.nativebacknav;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.ViewConfiguration;

/** Recognizes an unmoved, single-finger tap in the visible navigation frame. */
final class ButtonTapTracker {
    record Tap(MotionEvent down, MotionEvent up) implements AutoCloseable {
        @Override public void close() {
            down.recycle();
            up.recycle();
        }
    }

    private MotionEvent pendingDown;

    Tap accept(MotionEvent event, Rect bounds, int slop) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            if (bounds != null && bounds.contains((int) event.getRawX(), (int) event.getRawY())) {
                pendingDown = MotionEvent.obtainNoHistory(event);
            }
            return null;
        }
        if (pendingDown == null) return null;
        if (bounds == null || event.getPointerCount() != 1
                || (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP)
                || event.getDownTime() != pendingDown.getDownTime()
                || event.getEventTime() - pendingDown.getDownTime() >= ViewConfiguration.getLongPressTimeout()
                || movedTooFar(event, slop)) {
            reset();
            return null;
        }
        if (action != MotionEvent.ACTION_UP) return null;
        Tap tap = new Tap(pendingDown, MotionEvent.obtainNoHistory(event));
        pendingDown = null;
        return tap;
    }

    void reset() {
        if (pendingDown == null) return;
        pendingDown.recycle();
        pendingDown = null;
    }

    private boolean movedTooFar(MotionEvent event, int slop) {
        float startX = pendingDown.getRawX();
        float startY = pendingDown.getRawY();
        if (outsideSlop(event.getRawX() - startX, event.getRawY() - startY, slop)) return true;
        float offsetX = event.getRawX() - event.getX() - startX;
        float offsetY = event.getRawY() - event.getY() - startY;
        for (int i = 0; i < event.getHistorySize(); i++) {
            if (outsideSlop(event.getHistoricalX(i) + offsetX, event.getHistoricalY(i) + offsetY, slop)) return true;
        }
        return false;
    }

    private static boolean outsideSlop(float dx, float dy, int slop) {
        return dx * dx + dy * dy > slop * slop;
    }
}
