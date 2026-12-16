package com.jachai.app;

import android.app.Application;

import com.jachai.app.notify.Notifications;
import com.jachai.app.notify.Reminders;

/** Applies the saved theme before the first screen draws, and sets up notification channels and the weekly summary. */
public class JachaiApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        UiPrefs.applyTheme(UiPrefs.theme(this));
        Notifications.createChannels(this);
        if (UiPrefs.notifyWeekly(this)) Reminders.scheduleWeekly(this);
    }
}
