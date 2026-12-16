package com.jachai.app.ui;

import android.os.SystemClock;
import android.view.View;

/**
 * Ignores a second tap that lands within a second of the first, across all buttons using it. A double tap on
 * "Check" would otherwise open two result screens and send two checks.
 */
public final class SingleClick implements View.OnClickListener {
    private static final long WINDOW_MS = 1000;
    private static long lastClickAt;
    private final View.OnClickListener inner;

    private SingleClick(View.OnClickListener inner) {
        this.inner = inner;
    }

    public static SingleClick of(View.OnClickListener inner) {
        return new SingleClick(inner);
    }

    @Override
    public void onClick(View v) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastClickAt < WINDOW_MS) return;
        lastClickAt = now;
        inner.onClick(v);
    }
}
