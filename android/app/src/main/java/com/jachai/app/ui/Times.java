package com.jachai.app.ui;

import android.content.Context;
import android.text.format.DateUtils;

/** How the app says when something happens next, in the phone's current time zone and language. */
public final class Times {
    private Times() {}

    /** "8:07 PM" if it's later today, otherwise with the day too ("Dec 16, 8:07 PM"), so "tomorrow" is never hidden. */
    public static String nextFree(Context c, double epochSeconds) {
        long ms = (long) (epochSeconds * 1000);
        int flags = DateUtils.FORMAT_SHOW_TIME;
        if (!DateUtils.isToday(ms)) flags |= DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH;
        return DateUtils.formatDateTime(c, ms, flags);
    }
}
