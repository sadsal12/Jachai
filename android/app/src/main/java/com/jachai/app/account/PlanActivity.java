package com.jachai.app.account;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.jachai.app.ui.Times;
import com.jachai.app.BaseActivity;
import com.jachai.app.Insets;
import com.jachai.app.MainActivity;
import com.jachai.app.Net;
import com.jachai.app.R;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiError;
import com.jachai.app.api.ApiModels;
import com.jachai.app.ui.SingleClick;

import java.text.NumberFormat;
import java.util.Date;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Choose a plan at sign-up, and the paywall everywhere else. Premium is bought on the payment gateway page (a browser
 * tab); its result comes back through PayReturnActivity, and is always confirmed by asking our server.
 */
public class PlanActivity extends BaseActivity {
    public static final String EXTRA_REASON = "reason";
    public static final String EXTRA_NEXT_FREE_AT = "next_free_at";
    static final String EXTRA_PAY_STATUS = "pay_status";
    static final String EXTRA_TRAN_ID = "tran_id";
    public static final int REASON_UPGRADE = 0, REASON_SIGNUP = 1, REASON_QUOTA = 2, REASON_BUBBLE = 3,
            REASON_INSIGHTS = 4, REASON_RENEW = 5;
    private static final String PREFS = "jachai_pay", KEY_PENDING = "pending_tran";
    static final double PRICE_MONTHLY = 149, PRICE_YEARLY = 1200;

    private int reason;
    private static final String STATE_CHOSEN = "chosen";

    private TextView title, subtitle, status, resultText;
    private View resultCard, progress, trialNote, featuresHeading, features, payMethods;
    private ImageView resultIcon;
    private MaterialButton trial, free, done, buy;
    private View monthly, yearly;
    private boolean busy;
    private String chosen = "yearly";

    public static Intent intent(Context c, int reason) {
        return new Intent(c, PlanActivity.class).putExtra(EXTRA_REASON, reason);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_plan);
        Insets.padForSystemBars(findViewById(R.id.scroll));
        reason = getIntent().getIntExtra(EXTRA_REASON, REASON_UPGRADE);

        title = findViewById(R.id.plan_title);
        subtitle = findViewById(R.id.plan_subtitle);
        status = findViewById(R.id.plan_status);
        buy = findViewById(R.id.btn_buy);
        payMethods = findViewById(R.id.pay_methods);
        resultCard = findViewById(R.id.result_card);
        resultText = findViewById(R.id.result_text);
        resultIcon = findViewById(R.id.result_icon);
        progress = findViewById(R.id.progress);
        trial = findViewById(R.id.btn_trial);
        trialNote = findViewById(R.id.trial_note);
        free = findViewById(R.id.btn_free);
        done = findViewById(R.id.btn_done);
        monthly = findViewById(R.id.card_monthly);
        yearly = findViewById(R.id.card_yearly);
        featuresHeading = findViewById(R.id.features_heading);
        features = findViewById(R.id.features);

        View back = findViewById(R.id.btn_back);
        back.setVisibility(reason == REASON_SIGNUP ? View.GONE : View.VISIBLE);
        back.setOnClickListener(v -> finish());
        trial.setOnClickListener(SingleClick.of(v -> choose("trial")));
        free.setOnClickListener(SingleClick.of(v -> choose("free")));
        done.setOnClickListener(v -> leave());
        // Tap a plan to choose it, then one Pay button: no payment starts from a stray tap on a card.
        if (savedInstanceState != null) chosen = savedInstanceState.getString(STATE_CHOSEN, chosen);
        monthly.setOnClickListener(v -> choosePlan("monthly"));
        yearly.setOnClickListener(v -> choosePlan("yearly"));
        buy.setOnClickListener(SingleClick.of(v -> pay(chosen)));

        NumberFormat n = NumberFormat.getIntegerInstance();
        ((TextView) findViewById(R.id.price_monthly)).setText(getString(R.string.price_fmt, n.format(PRICE_MONTHLY)));
        ((TextView) findViewById(R.id.price_yearly)).setText(getString(R.string.price_fmt, n.format(PRICE_YEARLY)));
        ((TextView) findViewById(R.id.yearly_save)).setText(getString(R.string.plan_yearly_save,
                n.format(PRICE_MONTHLY * 12 - PRICE_YEARLY)));
        addFeatures();
        choosePlan(chosen);

        render(Account.entitlement(this));
        Account.refresh(this, (me, error) -> {
            if (!isFinishing() && me != null) render(me.entitlement);
        });
        handlePayReturn(getIntent());
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_CHOSEN, chosen);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handlePayReturn(intent);
    }

    /** Back from the payment tab without the return link (e.g. pressed Back): ask the server how it went. */
    @Override
    protected void onResume() {
        super.onResume();
        String pending = pendingTran();
        if (pending != null && !busy && !getIntent().hasExtra(EXTRA_PAY_STATUS)) checkPayment(pending, null);
    }

    // ---------------------------------------------------------------- screen

    private void addFeatures() {
        LinearLayout list = findViewById(R.id.features);
        int[] texts = {R.string.feature_unlimited, R.string.feature_bubble, R.string.feature_insights, R.string.feature_family};
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int text : texts) {
            View row = inflater.inflate(R.layout.item_feature_row, list, false);
            ((TextView) row.findViewById(R.id.feature_text)).setText(text);
            list.addView(row);
        }
    }

    private void choosePlan(String plan) {
        chosen = plan;
        boolean yearlyChosen = "yearly".equals(plan);
        yearly.setSelected(yearlyChosen);
        monthly.setSelected(!yearlyChosen);
        NumberFormat n = NumberFormat.getIntegerInstance();
        String monthlyCd = getString(R.string.cd_plan_monthly, n.format(PRICE_MONTHLY));
        String yearlyCd = getString(R.string.cd_plan_yearly, n.format(PRICE_YEARLY));
        monthly.setContentDescription(yearlyChosen ? monthlyCd : getString(R.string.cd_plan_selected, monthlyCd));
        yearly.setContentDescription(yearlyChosen ? getString(R.string.cd_plan_selected, yearlyCd) : yearlyCd);
        buy.setText(getString(R.string.pay_btn_fmt, getString(R.string.price_fmt,
                n.format(yearlyChosen ? PRICE_YEARLY : PRICE_MONTHLY))));
    }

    private void render(@Nullable ApiModels.Entitlement e) {
        int titleRes, subRes;
        switch (reason) {
            case REASON_SIGNUP: titleRes = R.string.plan_title_signup; subRes = R.string.plan_sub_signup; break;
            case REASON_QUOTA: titleRes = R.string.plan_title_quota; subRes = 0; break;
            case REASON_BUBBLE: titleRes = R.string.plan_title_bubble; subRes = R.string.plan_sub_bubble; break;
            case REASON_INSIGHTS: titleRes = R.string.plan_title_insights; subRes = R.string.plan_sub_insights; break;
            case REASON_RENEW: titleRes = R.string.plan_title_renew; subRes = R.string.plan_sub_renew; break;
            default: titleRes = R.string.plan_title_upgrade; subRes = R.string.plan_sub_upgrade;
        }
        title.setText(titleRes);
        if (reason == REASON_QUOTA) {
            double nextFree = getIntent().getDoubleExtra(EXTRA_NEXT_FREE_AT, e != null && e.nextFreeAt != null ? e.nextFreeAt : 0);
            subtitle.setText(nextFree > 0
                    ? getString(R.string.plan_sub_quota, Times.nextFree(this, nextFree))
                    : getString(R.string.plan_sub_quota_plain));
        } else {
            subtitle.setText(subRes);
        }

        boolean unlimited = e != null && e.unlimited;
        boolean trialOk = e == null || (e.trialAvailable && !unlimited);
        if (reason == REASON_SIGNUP && !trialOk) subtitle.setText(R.string.plan_sub_signup_no_trial);
        trial.setVisibility(trialOk ? View.VISIBLE : View.GONE);
        trialNote.setVisibility(trialOk ? View.VISIBLE : View.GONE);
        free.setVisibility(reason == REASON_SIGNUP ? View.VISIBLE : View.GONE);

        if (e != null && e.expiresAt != null && !ApiModels.Entitlement.FREE.equals(e.tier)) {
            String date = DateFormat.getMediumDateFormat(this).format(new Date((long) (e.expiresAt * 1000)));
            int res = ApiModels.Entitlement.TRIAL.equals(e.tier) ? R.string.status_trial_until
                    : ApiModels.Entitlement.PREMIUM.equals(e.tier) ? R.string.status_premium_until
                    : R.string.status_expired_on;
            status.setText(getString(res, date));
            status.setVisibility(View.VISIBLE);
        } else {
            status.setVisibility(View.GONE);
        }
    }

    // ---------------------------------------------------------------- free / trial

    private void choose(String plan) {
        if (!Net.isOnline(this)) {
            showResult(false, getString(R.string.err_offline));
            return;
        }
        setBusy(true);
        ApiClient.get(this).choosePlan(new ApiModels.PlanRequest(plan)).enqueue(new Callback<ApiModels.PlanResult>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.PlanResult> call, @NonNull Response<ApiModels.PlanResult> response) {
                if (isFinishing()) return;
                setBusy(false);
                if (response.isSuccessful() && response.body() != null) {
                    markPlanChosen(plan);
                    Account.saveEntitlement(PlanActivity.this, response.body().entitlement);
                    if ("free".equals(plan)) {
                        leave();
                        return;
                    }
                    render(response.body().entitlement);
                    showResult(true, getString(R.string.trial_started, endDate(response.body().entitlement)));
                } else {
                    ApiError e = ApiError.from(response);
                    showResult(false, e.message(PlanActivity.this));
                    if (e.is("trial_used")) Account.refresh(PlanActivity.this, (me, err) -> {
                        if (me != null) render(me.entitlement);
                    });
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.PlanResult> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                setBusy(false);
                showResult(false, ApiError.from(t).message(PlanActivity.this));
            }
        });
    }

    private void markPlanChosen(String plan) {
        ApiModels.Me me = Account.cached(this);
        if (me != null && me.user != null && me.user.planChosen == null) {
            me.user.planChosen = plan;
            Account.save(this, me);
        }
    }

    // ---------------------------------------------------------------- paid

    private void pay(String plan) {
        if (!Net.isOnline(this)) {
            showResult(false, getString(R.string.err_offline));
            return;
        }
        resultCard.setVisibility(View.GONE);
        setBusy(true);
        ApiClient.get(this).payInit(new ApiModels.PlanRequest(plan)).enqueue(new Callback<ApiModels.PayInit>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.PayInit> call, @NonNull Response<ApiModels.PayInit> response) {
                if (isFinishing()) return;
                setBusy(false);
                ApiModels.PayInit init = response.body();
                if (!response.isSuccessful() || init == null || init.gatewayUrl == null) {
                    showResult(false, ApiError.from(response).message(PlanActivity.this));
                    return;
                }
                prefs().edit().putString(KEY_PENDING, init.tranId).apply();
                try {
                    new CustomTabsIntent.Builder().setShowTitle(true).build()
                            .launchUrl(PlanActivity.this, Uri.parse(init.gatewayUrl));
                } catch (ActivityNotFoundException e) {
                    showResult(false, getString(R.string.err_no_browser));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.PayInit> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                setBusy(false);
                showResult(false, ApiError.from(t).message(PlanActivity.this));
            }
        });
    }

    private void handlePayReturn(Intent intent) {
        String status = intent.getStringExtra(EXTRA_PAY_STATUS);
        if (status == null) return;
        String tran = intent.getStringExtra(EXTRA_TRAN_ID);
        intent.removeExtra(EXTRA_PAY_STATUS);
        if (tran == null || tran.isEmpty()) tran = pendingTran();
        if (tran == null) {
            if (!"success".equals(status)) showResult(false, getString(
                    "cancelled".equals(status) ? R.string.pay_cancelled : R.string.pay_failed));
            return;
        }
        checkPayment(tran, status);
    }

    /** The browser's word is only a hint: the server's validated status decides what we show. */
    private void checkPayment(String tranId, @Nullable String hint) {
        setBusy(true);
        ApiClient.get(this).payStatus(tranId).enqueue(new Callback<ApiModels.PaymentStatus>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.PaymentStatus> call, @NonNull Response<ApiModels.PaymentStatus> response) {
                if (isFinishing()) return;
                setBusy(false);
                ApiModels.PaymentStatus ps = response.body();
                if (!response.isSuccessful() || ps == null || ps.payment == null) {
                    if (hint != null) showResult(false, getString(R.string.pay_unknown));
                    return;
                }
                String s = ps.payment.status;
                if (!"pending".equals(s)) prefs().edit().remove(KEY_PENDING).apply();
                if (ps.entitlement != null) {
                    Account.saveEntitlement(PlanActivity.this, ps.entitlement);
                    render(ps.entitlement);
                }
                if ("paid".equals(s)) {
                    markPlanChosen(ps.payment.plan);
                    showResult(true, getString(R.string.pay_success, endDate(ps.entitlement)));
                } else if ("cancelled".equals(s)) {
                    showResult(false, getString(R.string.pay_cancelled));
                } else if ("pending".equals(s)) {
                    // Came back without paying, or the gateway is still confirming.
                    if (hint != null) showResult(false, getString(R.string.pay_pending));
                } else {
                    showResult(false, getString(R.string.pay_failed));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.PaymentStatus> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                setBusy(false);
                showResult(false, getString(R.string.pay_check_offline));
            }
        });
    }

    // ---------------------------------------------------------------- helpers

    private String endDate(@Nullable ApiModels.Entitlement e) {
        if (e == null || e.expiresAt == null) return "";
        return DateFormat.getMediumDateFormat(this).format(new Date((long) (e.expiresAt * 1000)));
    }

    private void showResult(boolean ok, String message) {
        resultText.setText(message);
        resultIcon.setImageResource(ok ? R.drawable.ic_check_circle : R.drawable.ic_warning);
        resultIcon.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(this, ok ? R.color.status_ok : R.color.status_bad)));
        resultCard.setVisibility(View.VISIBLE);
        done.setVisibility(ok ? View.VISIBLE : View.GONE);
        // After a successful purchase or trial the offers are noise; leave only "Continue".
        int offers = ok ? View.GONE : View.VISIBLE;
        monthly.setVisibility(offers);
        yearly.setVisibility(offers);
        buy.setVisibility(offers);
        payMethods.setVisibility(offers);
        featuresHeading.setVisibility(offers);
        features.setVisibility(offers);
        if (ok) {
            trial.setVisibility(View.GONE);
            trialNote.setVisibility(View.GONE);
            free.setVisibility(View.GONE);
        }
        resultCard.requestFocus();
        findViewById(R.id.scroll).post(() -> findViewById(R.id.scroll).scrollTo(0, 0));
    }

    private void leave() {
        if (reason == REASON_SIGNUP) {
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        }
        finish();
    }

    private void setBusy(boolean b) {
        busy = b;
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
        trial.setEnabled(!b);
        free.setEnabled(!b);
        monthly.setEnabled(!b);
        yearly.setEnabled(!b);
        buy.setEnabled(!b);
    }

    @Nullable
    private String pendingTran() {
        return prefs().getString(KEY_PENDING, null);
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }
}
