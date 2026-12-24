package com.jachai.app.ui;

import android.annotation.SuppressLint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * A hidden gesture: hold a view still for 5 seconds to run an action. Used for the developer server menu on the
 * screens before login, where Settings can't be reached. A tap, a short press or a swipe does nothing.
 */
public final class SecretHold {
    public static final long HOLD_MS = 5000;

    private SecretHold() {}

    @SuppressLint("ClickableViewAccessibility")
    public static void attach(View view, Runnable action) {
        int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        Runnable fire = () -> {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            action.run();
        };
        float[] start = new float[2];
        view.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = ev.getRawX();
                    start[1] = ev.getRawY();
                    v.removeCallbacks(fire);
                    v.postDelayed(fire, HOLD_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(ev.getRawX() - start[0]) > slop || Math.abs(ev.getRawY() - start[1]) > slop) {
                        v.removeCallbacks(fire);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(fire);
                    return true;
                default:
                    return false;
            }
        });
    }
}
