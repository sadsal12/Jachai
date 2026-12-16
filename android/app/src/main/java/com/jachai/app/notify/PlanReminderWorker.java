package com.jachai.app.notify;

import android.content.Context;
import android.content.Intent;
import android.text.format.DateFormat;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.jachai.app.R;
import com.jachai.app.UiPrefs;
import com.jachai.app.account.Account;
import com.jachai.app.account.PlanActivity;
import com.jachai.app.api.ApiModels;

import java.util.Date;

/** "Your free trial ends on Friday" / "Your Premium has ended". Silent if the plan was renewed meanwhile. */
public class PlanReminderWorker extends Worker {
    public PlanReminderWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context c = getApplicationContext();
        long expires = getInputData().getLong(Reminders.KEY_EXPIRES, 0);
        boolean trial = ApiModels.Entitlement.TRIAL.equals(getInputData().getString(Reminders.KEY_TIER));
        ApiModels.Entitlement now = Account.entitlement(c);
        boolean stillSame = now != null && now.expiresAt != null && Math.abs((long) (now.expiresAt * 1000) - expires) < 1000;
        if (!UiPrefs.notifyPlan(c) || !Account.isSignedIn(c) || !stillSame) return Result.success();

        boolean ended = System.currentTimeMillis() >= expires;
        String date = DateFormat.getMediumDateFormat(c).format(new Date(expires));
        String title = c.getString(ended ? (trial ? R.string.plan_trial_ended_title : R.string.plan_ended_title)
                : (trial ? R.string.plan_trial_soon_title : R.string.plan_soon_title));
        String text = ended ? c.getString(R.string.plan_ended_text) : c.getString(R.string.plan_soon_text, date);
        Notifications.post(c, ended ? Notifications.ID_PLAN_ENDED : Notifications.ID_PLAN_SOON,
                Notifications.CHANNEL_PLAN, title, text,
                PlanActivity.intent(c, PlanActivity.REASON_RENEW));
        return Result.success();
    }
}
