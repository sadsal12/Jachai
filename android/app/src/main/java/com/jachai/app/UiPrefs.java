package com.jachai.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;

import java.util.ArrayList;
import java.util.List;

/**
 * On-device settings: appearance, alerts, notification choices, first-run state. Nothing here is sent to the server.
 * History lives in Room (data/), the session in account/Account.
 */
public final class UiPrefs {
    private static final String PREFS = "jachai_ui";
    private static final String KEY_THEME = "theme";
    private static final String KEY_TEXT_SIZE = "text_size";
    private static final String KEY_VIBRATE = "vibrate_on_fake";
    private static final String KEY_NOTIFY_WEEKLY = "notify_weekly";
    private static final String KEY_NOTIFY_PLAN = "notify_plan";
    private static final String KEY_ONBOARDED = "onboarded";
    private static final String KEY_READ_ALOUD = "read_aloud";
    private static final String KEY_ASKED_NOTIFY = "asked_notifications";

    // Stats from versions ≤ 0.4 (imported once into Room by CheckRepository.importLegacy).
    private static final String KEY_CHECKS = "stat_checks";
    private static final String KEY_FAKES = "stat_fakes";
    private static final String KEY_RECENT = "recent";
    private static final String KEY_DAYS = "day_counts";
    private static final String KEY_BASE_OWNER = "legacy_owner";
    private static final String KEY_BASE_CHECKS = "legacy_checks";
    private static final String KEY_BASE_FAKES = "legacy_fakes";

    public static final String THEME_SYSTEM = "system", THEME_LIGHT = "light", THEME_DARK = "dark";
    public static final int SIZE_SMALL = 0, SIZE_MEDIUM = 1, SIZE_LARGE = 2, SIZE_XLARGE = 3;
    private static final float[] FONT_SCALES = {0.9f, 1.0f, 1.15f, 1.3f};

    private UiPrefs() {}

    // ---------------------------------------------------------------- appearance

    public static String theme(Context c) {
        return prefs(c).getString(KEY_THEME, THEME_SYSTEM);
    }

    public static void setTheme(Context c, String theme) {
        prefs(c).edit().putString(KEY_THEME, theme).apply();
        applyTheme(theme);
    }

    static void applyTheme(String theme) {
        AppCompatDelegate.setDefaultNightMode(THEME_LIGHT.equals(theme) ? AppCompatDelegate.MODE_NIGHT_NO
                : THEME_DARK.equals(theme) ? AppCompatDelegate.MODE_NIGHT_YES
                : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
    }

    /** Defaults to Large: the app is built for older readers first. */
    public static int textSize(Context c) {
        return prefs(c).getInt(KEY_TEXT_SIZE, SIZE_LARGE);
    }

    public static void setTextSize(Context c, int size) {
        prefs(c).edit().putInt(KEY_TEXT_SIZE, size).apply();
    }

    public static float fontScale(Context c) {
        int size = textSize(c);
        return FONT_SCALES[size >= 0 && size < FONT_SCALES.length ? size : SIZE_LARGE];
    }

    // ---------------------------------------------------------------- alerts & notifications

    public static boolean vibrateOnFake(Context c) {
        return prefs(c).getBoolean(KEY_VIBRATE, true);
    }

    public static void setVibrateOnFake(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_VIBRATE, on).apply();
    }

    public static boolean notifyWeekly(Context c) {
        return prefs(c).getBoolean(KEY_NOTIFY_WEEKLY, true);
    }

    public static void setNotifyWeekly(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_NOTIFY_WEEKLY, on).apply();
    }

    public static boolean notifyPlan(Context c) {
        return prefs(c).getBoolean(KEY_NOTIFY_PLAN, true);
    }

    public static void setNotifyPlan(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_NOTIFY_PLAN, on).apply();
    }

    /** Read the verdict out loud automatically when it appears. */
    public static boolean readAloud(Context c) {
        return prefs(c).getBoolean(KEY_READ_ALOUD, false);
    }

    public static void setReadAloud(Context c, boolean on) {
        prefs(c).edit().putBoolean(KEY_READ_ALOUD, on).apply();
    }

    // ---------------------------------------------------------------- first run

    public static boolean onboarded(Context c) {
        return prefs(c).getBoolean(KEY_ONBOARDED, false);
    }

    public static void setOnboarded(Context c) {
        prefs(c).edit().putBoolean(KEY_ONBOARDED, true).apply();
    }

    /** True the first time only: the notification permission is asked once, then left to Settings. */
    public static boolean firstNotificationAsk(Context c) {
        if (prefs(c).getBoolean(KEY_ASKED_NOTIFY, false)) return false;
        prefs(c).edit().putBoolean(KEY_ASKED_NOTIFY, true).apply();
        return true;
    }

    // ---------------------------------------------------------------- stats from older versions

    /** Counters and recent rows kept by versions ≤ 0.4. */
    public static final class Legacy {
        public static final class Row {
            public final long time;
            public final boolean red;
            public final String kind;

            Row(long time, boolean red, String kind) {
                this.time = time;
                this.red = red;
                this.kind = kind;
            }
        }

        public final List<Row> recent = new ArrayList<>();
    }

    public static boolean hasLegacyStats(Context c) {
        return prefs(c).contains(KEY_CHECKS);
    }

    /**
     * Hands the old stats to {@code userId} exactly once: returns the recent rows to import and keeps the rest of
     * the counters as that account's all-time baseline. Null if already taken.
     */
    @Nullable
    public static synchronized Legacy takeLegacyStats(Context c, long userId) {
        SharedPreferences p = prefs(c);
        if (!p.contains(KEY_CHECKS)) return null;
        Legacy legacy = new Legacy();
        String raw = p.getString(KEY_RECENT, "");
        int recentFakes = 0;
        if (!raw.isEmpty()) {
            for (String entry : raw.split(";")) {
                String[] f = entry.split("\\|");
                if (f.length != 3) continue;
                try {
                    Legacy.Row row = new Legacy.Row(Long.parseLong(f[0]), "1".equals(f[1]), f[2]);
                    legacy.recent.add(row);
                    if (row.red) recentFakes++;
                } catch (NumberFormatException ignored) {
                    // skip a corrupt entry rather than lose the rest
                }
            }
        }
        int checks = Math.max(0, p.getInt(KEY_CHECKS, 0) - legacy.recent.size());
        int fakes = Math.max(0, Math.min(checks, p.getInt(KEY_FAKES, 0) - recentFakes));
        p.edit()
                .remove(KEY_CHECKS).remove(KEY_FAKES).remove(KEY_RECENT).remove(KEY_DAYS)
                .putLong(KEY_BASE_OWNER, userId).putInt(KEY_BASE_CHECKS, checks).putInt(KEY_BASE_FAKES, fakes)
                .apply();
        return legacy;
    }

    /** {checks, fakes} counted before history existed, for this account's all-time numbers. */
    public static int[] legacyBaseline(Context c, long userId) {
        SharedPreferences p = prefs(c);
        if (p.getLong(KEY_BASE_OWNER, -1) != userId) return new int[]{0, 0};
        return new int[]{p.getInt(KEY_BASE_CHECKS, 0), p.getInt(KEY_BASE_FAKES, 0)};
    }

    public static void clearLegacyBaseline(Context c, long userId) {
        SharedPreferences p = prefs(c);
        if (p.getLong(KEY_BASE_OWNER, -1) == userId) {
            p.edit().remove(KEY_BASE_OWNER).remove(KEY_BASE_CHECKS).remove(KEY_BASE_FAKES).apply();
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
