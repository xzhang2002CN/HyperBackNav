package dev.nativebacknav;

import android.graphics.Insets;
import android.os.Build;
import android.view.Gravity;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Stock SystemUI geometry in physical pixels at the density at which it was measured. */
final class NavigationCalibration {
    static final int ROTATIONS = 4;
    static final int USE_FRAME = -1;
    static final int ABSENT = -2;

    record Bar(int edge, int frame, int navigation, int tappable, int density) {
        Bar {
            if ((edge != Gravity.BOTTOM && edge != Gravity.LEFT && edge != Gravity.RIGHT)
                    || frame <= 0 || navigation < USE_FRAME || tappable < ABSENT || density <= 0) {
                throw new IllegalArgumentException("Invalid stock navigation geometry");
            }
        }

        int scaled(int value, int targetDensity) {
            return value < 0 ? value : Math.round((float) value * targetDensity / density);
        }
    }

    final Bar[] classic;
    final Bar[] gesture;

    private NavigationCalibration(Bar[] classic, Bar[] gesture) {
        this.classic = classic;
        this.gesture = gesture;
    }

    static NavigationCalibration combine(String classic, String gesture) {
        Bar[] buttons = decodeBars(classic);
        Bar[] gestures = decodeBars(gesture);
        if (buttons == null || gestures == null) return null;
        for (int rotation = 0; rotation < ROTATIONS; rotation++) {
            Bar classicBar = buttons[rotation];
            Bar gestureBar = gestures[rotation];
            if (classicBar.frame() <= gestureBar.scaled(gestureBar.frame(), classicBar.density())) return null;
        }
        return new NavigationCalibration(buttons, gestures);
    }

    static String encodeBars(Bar[] bars) {
        JSONArray rotations = new JSONArray();
        for (Bar bar : bars) {
            rotations.put(new JSONArray().put(bar.edge()).put(bar.frame()).put(bar.navigation())
                    .put(bar.tappable()).put(bar.density()));
        }
        try {
            return new JSONObject().put("build", Build.FINGERPRINT).put("rotations", rotations).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Bar[] decodeBars(String encoded) {
        if (encoded == null || encoded.isEmpty()) return null;
        try {
            JSONObject snapshot = new JSONObject(encoded);
            if (!Build.FINGERPRINT.equals(snapshot.getString("build"))) return null;
            JSONArray rotations = snapshot.getJSONArray("rotations");
            if (rotations.length() != ROTATIONS) return null;
            Bar[] bars = new Bar[ROTATIONS];
            for (int rotation = 0; rotation < ROTATIONS; rotation++) {
                JSONArray bar = rotations.getJSONArray(rotation);
                bars[rotation] = new Bar(bar.getInt(0), bar.getInt(1), bar.getInt(2),
                        bar.getInt(3), bar.getInt(4));
            }
            return bars;
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    String encode() {
        return encodeBars(classic) + "\n" + encodeBars(gesture);
    }

    static NavigationCalibration decode(String encoded) {
        if (encoded == null) return null;
        int separator = encoded.indexOf('\n');
        return separator < 0 ? null : combine(encoded.substring(0, separator), encoded.substring(separator + 1));
    }

    static int edge(WindowManager.LayoutParams params) {
        int horizontal = params.gravity & Gravity.HORIZONTAL_GRAVITY_MASK;
        if ((params.gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM && params.height > 0) {
            return Gravity.BOTTOM;
        }
        return params.width > 0 && (horizontal == Gravity.LEFT || horizontal == Gravity.RIGHT) ? horizontal : 0;
    }

    static int thickness(WindowManager.LayoutParams params, int edge) {
        return edge == Gravity.BOTTOM ? params.height : params.width;
    }

    static int onEdge(Insets insets, int edge) {
        if (insets == null) return USE_FRAME;
        return switch (edge) {
            case Gravity.BOTTOM -> insets.bottom;
            case Gravity.LEFT -> insets.left;
            case Gravity.RIGHT -> insets.right;
            default -> throw new IllegalArgumentException("Invalid navigation edge");
        };
    }

    static Insets onEdge(int inset, int edge) {
        if (inset < 0) return null;
        return switch (edge) {
            case Gravity.BOTTOM -> Insets.of(0, 0, 0, inset);
            case Gravity.LEFT -> Insets.of(inset, 0, 0, 0);
            case Gravity.RIGHT -> Insets.of(0, 0, inset, 0);
            default -> throw new IllegalArgumentException("Invalid navigation edge");
        };
    }
}
