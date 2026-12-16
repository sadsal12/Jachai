package com.jachai.app.notify;

import android.content.Context;
import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.jachai.app.MainActivity;
import com.jachai.app.R;
import com.jachai.app.UiPrefs;
import com.jachai.app.account.Account;
import com.jachai.app.data.CheckEntity;
import com.jachai.app.data.CheckRepository;

import java.util.List;
import java.util.concurrent.TimeUnit;

/** Sunday evening: "This week you checked 12 messages. 3 were fake." Skipped in a week with no checks. */
public class WeeklySummaryWorker extends Worker {
    public WeeklySummaryWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        try {
            long userId = Account.userId(c);
            if (UiPrefs.notifyWeekly(c) && userId >= 0) {
                long since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7);
                List<CheckEntity> week = CheckRepository.sinceBlocking(c, userId, since);
                int fakes = 0;
                for (CheckEntity e : week) if (e.isRed()) fakes++;
                if (!week.isEmpty()) {
                    String checked = c.getResources().getQuantityString(R.plurals.summary_checked, week.size(), week.size());
                    String text = fakes == 0 ? c.getString(R.string.summary_no_fakes, checked)
                            : c.getString(R.string.summary_fakes, checked,
                            c.getResources().getQuantityString(R.plurals.summary_fake_count, fakes, fakes));
                    Notifications.post(c, Notifications.ID_SUMMARY, Notifications.CHANNEL_SUMMARY,
                            c.getString(R.string.summary_title), text,
                            new Intent(c, MainActivity.class).putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_PROFILE));
                }
            }
        } finally {
            Reminders.scheduleWeekly(c);  // always line up next Sunday, even if this one had nothing to say
        }
        return Result.success();
    }
}
