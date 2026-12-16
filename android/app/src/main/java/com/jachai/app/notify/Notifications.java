package com.jachai.app.notify;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.jachai.app.R;

/** Notification channels and a single safe "post" that respects the user's system-level choice. */
public final class Notifications {
    public static final String CHANNEL_SUMMARY = "summary";
    public static final String CHANNEL_PLAN = "plan";
    static final int ID_SUMMARY = 101, ID_PLAN_SOON = 102, ID_PLAN_ENDED = 103;

    private Notifications() {}

    public static void createChannels(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_SUMMARY,
                c.getString(R.string.channel_summary), NotificationManager.IMPORTANCE_DEFAULT));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_PLAN,
                c.getString(R.string.channel_plan), NotificationManager.IMPORTANCE_DEFAULT));
    }

    /** True when the system lets us post (Android 13+ also needs the runtime permission). */
    public static boolean allowed(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return NotificationManagerCompat.from(c).areNotificationsEnabled();
    }

    @SuppressWarnings("MissingPermission")  // checked by allowed()
    static void post(Context c, int id, String channel, String title, String text, Intent tap) {
        if (!allowed(c)) return;
        PendingIntent pi = PendingIntent.getActivity(c, id, tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        NotificationManagerCompat.from(c).notify(id, new NotificationCompat.Builder(c, channel)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build());
    }
}
