package com.jachai.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.provider.Settings;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.core.content.ContextCompat;

import com.jachai.app.R;

/**
 * A line chart for Insights: 7 days, 4–5 weeks or 12 months. A line reads a trend over a month or a year better than
 * bars do. One point per bucket on a smooth line that never dips below zero, a soft fill under it, light guide
 * lines, and the current period (today / this week / this month) marked with a large dot and its count.
 *
 * Fits narrow phones: when labels would collide only every 2nd or 3rd is drawn (the current one always is), and
 * counts are shown only where there's room (the current period and the peak always are).
 */
public class LineChart extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path area = new Path();
    private int[] counts = new int[0];
    private String[] labels = new String[0];
    // Point positions and curve slopes, sized in setData so drawing (every frame of the reveal) allocates nothing.
    private float[] px = new float[0], py = new float[0], slope = new float[0], tangent = new float[0];
    private int highlight = -1;
    private float progress = 1f;
    private ValueAnimator reveal;  // cancelled when new data arrives, so quick range taps don't fight
    private int fillTop = -1;  // the gradient is rebuilt when the chart's height changes
    private final int accent, surface, outline, textPrimary, textMuted;

    public LineChart(Context context, AttributeSet attrs) {
        super(context, attrs);
        accent = ContextCompat.getColor(context, R.color.accent);
        surface = ContextCompat.getColor(context, R.color.surface);
        outline = ContextCompat.getColor(context, R.color.outline);
        textPrimary = ContextCompat.getColor(context, R.color.text_primary);
        textMuted = ContextCompat.getColor(context, R.color.text_muted);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(dp(3));
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setColor(accent);
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(dp(1));
        grid.setColor(outline);
        text.setTextAlign(Paint.Align.CENTER);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** Oldest first. {@code highlightIndex}: the current period, or -1. */
    public void setData(int[] values, String[] bucketLabels, int highlightIndex, boolean animate) {
        counts = values.clone();
        int n = counts.length;
        px = new float[n];
        py = new float[n];
        slope = new float[n];
        tangent = new float[n];
        labels = bucketLabels.clone();
        highlight = highlightIndex;
        if (reveal != null) reveal.cancel();
        reveal = null;
        if (animate && animationsOn()) {
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f).setDuration(700);
            reveal = a;
            a.setInterpolator(new DecelerateInterpolator());
            a.addUpdateListener(v -> {
                progress = (float) v.getAnimatedValue();
                invalidate();
            });
            a.start();
        } else {
            progress = 1f;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, resolveSize(Math.round(dp(130) + sp(40)), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int n = counts.length;
        if (n == 0) return;
        float numberSize = sp(15), labelSize = sp(15);
        float top = numberSize + dp(14);
        float bottom = getHeight() - labelSize - dp(14);
        float h = bottom - top;
        int max = 1, peak = 0;
        for (int i = 0; i < n; i++) {
            if (counts[i] > max) max = counts[i];
            if (counts[i] > counts[peak]) peak = i;
        }

        // Points sit in the middle of equal slots, so the first and last labels stay inside the view.
        float slot = (float) getWidth() / n;
        float[] x = px, y = py;
        for (int i = 0; i < n; i++) {
            x[i] = slot * i + slot / 2;
            y[i] = bottom - h * counts[i] / max;
        }

        // Guide lines: baseline, half and top.
        for (int g = 0; g <= 2; g++) {
            float gy = bottom - h * g / 2f;
            grid.setAlpha(g == 0 ? 255 : 110);
            canvas.drawLine(0, gy, getWidth(), gy, grid);
        }

        buildPath(x, y);
        if (fillTop != Math.round(top)) {
            fillTop = Math.round(top);
            fill.setShader(new LinearGradient(0, top, 0, bottom, (accent & 0x00FFFFFF) | 0x55000000,
                    accent & 0x00FFFFFF, Shader.TileMode.CLAMP));
        }

        // Reveal left to right.
        int save = canvas.save();
        canvas.clipRect(0, 0, getWidth() * progress, getHeight());
        if (n > 1) {
            area.set(path);
            area.lineTo(x[n - 1], bottom);
            area.lineTo(x[0], bottom);
            area.close();
            canvas.drawPath(area, fill);
            canvas.drawPath(path, line);
        }
        for (int i = 0; i < n; i++) {
            boolean current = i == highlight;
            float r = current ? dp(7) : dp(4.5f);
            dot.setColor(accent);
            canvas.drawCircle(x[i], y[i], r, dot);
            dot.setColor(surface);
            canvas.drawCircle(x[i], y[i], current ? dp(3.5f) : dp(2), dot);
        }
        canvas.restoreToCount(save);

        // Counts above the points where they fit; the current period and the peak always get one.
        text.setTextSize(numberSize);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        boolean numbersFit = text.measureText(String.valueOf(max)) + dp(8) <= slot;
        for (int i = 0; i < n; i++) {
            if (x[i] > getWidth() * progress) break;
            boolean current = i == highlight;
            boolean show = counts[i] > 0 && (numbersFit || current || i == peak);
            if (!show && !(current && counts[i] == 0)) continue;
            text.setColor(current ? textPrimary : textMuted);
            // A dip (lower than its neighbours) gets its count underneath, so the line coming down
            // into it doesn't run through the number. Only when there is room above the baseline.
            boolean dip = (i == 0 || counts[i - 1] > counts[i]) && (i == n - 1 || counts[i + 1] > counts[i]);
            float below = y[i] + dp(10) + numberSize;
            float ty = dip && n > 1 && below <= bottom - dp(2) ? below : y[i] - dp(12);
            canvas.drawText(String.valueOf(counts[i]), x[i], ty, text);
        }

        // Every k-th label, so labels never overlap on a narrow screen or at large text sizes.
        text.setTextSize(labelSize);
        text.setTypeface(Typeface.DEFAULT);
        float widest = 0;
        for (String l : labels) widest = Math.max(widest, text.measureText(l));
        int labelStep = Math.max(1, (int) Math.ceil((widest + dp(6)) / slot));
        for (int i = 0; i < n && i < labels.length; i++) {
            boolean current = i == highlight;
            if (!current && (n - 1 - i) % labelStep != 0) continue;
            text.setTypeface(current ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            text.setColor(current ? textPrimary : textMuted);
            canvas.drawText(labels[i], x[i], getHeight() - dp(4), text);
        }
    }

    /**
     * Monotone cubic curve (Fritsch–Carlson): smooth, but it never overshoots between two points, so a week of
     * 0, 3, 0 doesn't draw a dip below zero or a peak above 3.
     */
    private void buildPath(float[] x, float[] y) {
        int n = x.length;
        path.reset();
        path.moveTo(x[0], y[0]);
        if (n < 2) return;
        float[] d = slope, m = tangent;
        for (int i = 0; i < n - 1; i++) d[i] = (y[i + 1] - y[i]) / (x[i + 1] - x[i]);
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) m[i] = d[i - 1] * d[i] <= 0 ? 0 : (d[i - 1] + d[i]) / 2;
        for (int i = 0; i < n - 1; i++) {
            if (d[i] == 0) {
                m[i] = 0;
                m[i + 1] = 0;
                continue;
            }
            float a = m[i] / d[i], b = m[i + 1] / d[i], s = a * a + b * b;
            if (s > 9) {
                float t = 3 / (float) Math.sqrt(s);
                m[i] = t * a * d[i];
                m[i + 1] = t * b * d[i];
            }
        }
        for (int i = 0; i < n - 1; i++) {
            float dx = (x[i + 1] - x[i]) / 3;
            path.cubicTo(x[i] + dx, y[i] + m[i] * dx, x[i + 1] - dx, y[i + 1] - m[i + 1] * dx, x[i + 1], y[i + 1]);
        }
    }

    private boolean animationsOn() {
        return Settings.Global.getFloat(getContext().getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }
}
