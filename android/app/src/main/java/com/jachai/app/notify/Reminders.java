package com.jachai.app.notify;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import com.jachai.app.api.ApiModels;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.concurrent.TimeUnit;

/**
 * Schedules local notifications. One-time work that reschedules itself, rather than periodic work, so the weekly
 * summary always lands on Sunday evening in the phone's current time zone, even after travelling.
 */
public final class Reminders {
    static final String WORK_WEEKLY = "weekly_summary";
    static final String WORK_PLAN_SOON = "plan_ending_soon";
    static final String WORK_PLAN_ENDED = "plan_ended";
    static final String KEY_EXPIRES = "expires_at";
    static final String KEY_TIER = "tier";
    private static final long TWO_DAYS_MS = TimeUnit.DAYS.toMillis(2);

    private Reminders() {}

    /** Next Sunday 19:00 local time (today, if it's Sunday before 19:00). */
    static long millisUntilNextSummary(ZonedDateTime now) {
        ZonedDateTime next = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).with(LocalTime.of(19, 0));
        if (!next.isAfter(now)) next = next.plusWeeks(1);
        return next.toInstant().toEpochMilli() - now.toInstant().toEpochMilli();
    }

    public static void scheduleWeekly(Context c) {
        long delay = millisUntilNextSummary(ZonedDateTime.now());
        WorkManager.getInstance(c).enqueueUniqueWork(WORK_WEEKLY, ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(WeeklySummaryWorker.class)
                        .setInitialDelay(delay, TimeUnit.MILLISECONDS).build());
    }

    /** Two days before a trial or Premium ends, and when it ends. Re-run whenever the plan is refreshed. */
    public static void schedulePlanReminders(Context c, @Nullable ApiModels.Entitlement e) {
        if (e == null || !e.unlimited || e.expiresAt == null) {
            cancelPlanReminders(c);
            return;
        }
        long expires = (long) (e.expiresAt * 1000);
        long now = System.currentTimeMillis();
        Data data = new Data.Builder().putLong(KEY_EXPIRES, expires).putString(KEY_TIER, e.tier).build();
        WorkManager wm = WorkManager.getInstance(c);
        if (expires - TWO_DAYS_MS > now) {
            wm.enqueueUniqueWork(WORK_PLAN_SOON, ExistingWorkPolicy.REPLACE,
                    new OneTimeWorkRequest.Builder(PlanReminderWorker.class).setInputData(data)
                            .setInitialDelay(expires - TWO_DAYS_MS - now, TimeUnit.MILLISECONDS).build());
        } else {
            wm.cancelUniqueWork(WORK_PLAN_SOON);
        }
        wm.enqueueUniqueWork(WORK_PLAN_ENDED, ExistingWorkPolicy.REPLACE,
                new OneTimeWorkRequest.Builder(PlanReminderWorker.class).setInputData(data)
                        .setInitialDelay(Math.max(0, expires - now) + TimeUnit.MINUTES.toMillis(1), TimeUnit.MILLISECONDS)
                        .build());
    }

    public static void cancelPlanReminders(Context c) {
        WorkManager wm = WorkManager.getInstance(c);
        wm.cancelUniqueWork(WORK_PLAN_SOON);
        wm.cancelUniqueWork(WORK_PLAN_ENDED);
    }
}
