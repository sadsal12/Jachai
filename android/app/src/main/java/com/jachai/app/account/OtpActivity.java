package com.jachai.app.account;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.gson.Gson;
import com.jachai.app.BaseActivity;
import com.jachai.app.Insets;
import com.jachai.app.MainActivity;
import com.jachai.app.Net;
import com.jachai.app.R;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiError;
import com.jachai.app.api.ApiModels;
import com.jachai.app.data.CheckRepository;
import com.jachai.app.ui.SingleClick;

import java.util.Map;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Enter the 6-digit code. Only the channel that was used is shown: SMS for a phone sign-up or log-in, email for an
 * email one. Checks itself as soon as the code is typed; Android's keyboard can fill an SMS code.
 */
public class OtpActivity extends BaseActivity {
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_REQUEST = "request";
    public static final String EXTRA_SENT = "sent";
    public static final String EXTRA_IDENTIFIER = "identifier";
    public static final int MODE_SIGNUP = 0, MODE_LOGIN = 1, MODE_DELETE = 2;
    private static final String STATE_SMS_UNTIL = "sms_until", STATE_EMAIL_UNTIL = "email_until";
    private static final Gson GSON = new Gson();

    private int mode;
    @Nullable private ApiModels.SignupRequest signup;  // sign-up only
    private String identifier;                         // log-in only
    private boolean needsSms, needsEmail;
    private String devSms, devEmail;

    private View smsGroup, emailGroup, progress;
    private TextView smsSentTo, emailSentTo, devBanner, formError;
    private TextInputLayout smsLayout, emailLayout;
    private TextInputEditText smsCode, emailCode;
    private MaterialButton verify, resendSms, resendEmail, useEmail;
    private CountDownTimer smsTimer, emailTimer;
    private long smsResendAt, emailResendAt;
    private String lastAutoSubmitted = "";
    private boolean busy;

    /** Account deletion: confirm with a fresh code first. */
    public static Intent forDelete(Context c, ApiModels.CodeSent sent) {
        return new Intent(c, OtpActivity.class).putExtra(EXTRA_MODE, MODE_DELETE).putExtra(EXTRA_SENT, GSON.toJson(sent));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_otp);
        Insets.padForSystemBars(findViewById(R.id.scroll));

        smsGroup = findViewById(R.id.sms_group);
        emailGroup = findViewById(R.id.email_group);
        progress = findViewById(R.id.progress);
        smsSentTo = findViewById(R.id.sms_sent_to);
        emailSentTo = findViewById(R.id.email_sent_to);
        devBanner = findViewById(R.id.dev_banner);
        formError = findViewById(R.id.form_error);
        smsLayout = findViewById(R.id.sms_code_layout);
        emailLayout = findViewById(R.id.email_code_layout);
        smsCode = findViewById(R.id.sms_code);
        emailCode = findViewById(R.id.email_code);
        verify = findViewById(R.id.btn_verify);
        resendSms = findViewById(R.id.btn_resend_sms);
        resendEmail = findViewById(R.id.btn_resend_email);
        useEmail = findViewById(R.id.btn_use_email);

        mode = getIntent().getIntExtra(EXTRA_MODE, MODE_LOGIN);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        verify.setOnClickListener(SingleClick.of(v -> submit()));
        resendSms.setOnClickListener(SingleClick.of(v -> resend("sms")));
        resendEmail.setOnClickListener(SingleClick.of(v -> resend("email")));
        useEmail.setOnClickListener(SingleClick.of(v -> resend("email")));
        devBanner.setOnClickListener(v -> {
            if (devSms != null) smsCode.setText(devSms);
            if (devEmail != null) emailCode.setText(devEmail);
        });
        TextWatcher auto = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                autoSubmit();
            }
        };
        smsCode.addTextChangedListener(auto);
        emailCode.addTextChangedListener(auto);

        if (mode == MODE_SIGNUP) {
            signup = GSON.fromJson(getIntent().getStringExtra(EXTRA_REQUEST), ApiModels.SignupRequest.class);
            showSignupSent(GSON.fromJson(getIntent().getStringExtra(EXTRA_SENT), ApiModels.SignupStarted.class), true);
        } else {
            identifier = getIntent().getStringExtra(EXTRA_IDENTIFIER);
            ((TextView) findViewById(R.id.otp_title)).setText(mode == MODE_DELETE ? R.string.otp_title_delete : R.string.otp_title);
            if (mode == MODE_DELETE) verify.setText(R.string.btn_delete_confirm);
            showSingleSent(GSON.fromJson(getIntent().getStringExtra(EXTRA_SENT), ApiModels.CodeSent.class));
        }
        if (savedInstanceState != null) {
            smsResendAt = savedInstanceState.getLong(STATE_SMS_UNTIL);
            emailResendAt = savedInstanceState.getLong(STATE_EMAIL_UNTIL);
            startTimers();
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putLong(STATE_SMS_UNTIL, smsResendAt);
        outState.putLong(STATE_EMAIL_UNTIL, emailResendAt);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (smsTimer != null) smsTimer.cancel();
        if (emailTimer != null) emailTimer.cancel();
    }

    // ---------------------------------------------------------------- what was sent

    private void showSignupSent(ApiModels.SignupStarted started, boolean first) {
        Map<String, ApiModels.CodeSent> sent = started.sent;
        ApiModels.CodeSent sms = sent != null ? sent.get("sms") : null;
        ApiModels.CodeSent mail = sent != null ? sent.get("email") : null;
        if (first) {
            needsSms = started.channels != null && started.channels.contains("sms");
            needsEmail = started.channels == null || started.channels.contains("email");
        }
        long resendAt = System.currentTimeMillis() + Math.max(1, started.resendAfter) * 1000L;
        if (sms != null) {
            smsSentTo.setText(getString(R.string.otp_sent_sms, sms.sentTo));
            devSms = sms.devCode;
            smsResendAt = resendAt;
        }
        if (mail != null) {
            emailSentTo.setText(getString(R.string.otp_sent_email, mail.sentTo));
            devEmail = mail.devCode;
            emailResendAt = resendAt;
        }
        smsGroup.setVisibility(needsSms ? View.VISIBLE : View.GONE);
        emailGroup.setVisibility(needsEmail ? View.VISIBLE : View.GONE);
        showTip();
        showDevBanner();
        startTimers();
        (needsSms ? smsCode : emailCode).requestFocus();
    }

    /** Log-in / deletion: one code, by SMS or email. */
    private void showSingleSent(ApiModels.CodeSent sent) {
        boolean sms = "sms".equals(sent.channel);
        needsSms = sms;
        needsEmail = !sms;
        long resendAt = System.currentTimeMillis() + Math.max(1, sent.resendAfter) * 1000L;
        if (sms) {
            smsSentTo.setText(getString(R.string.otp_sent_sms, sent.sentTo));
            devSms = sent.devCode;
            devEmail = null;
            smsResendAt = resendAt;
        } else {
            emailSentTo.setText(getString(R.string.otp_sent_email, sent.sentTo));
            devEmail = sent.devCode;
            devSms = null;
            emailResendAt = resendAt;
        }
        smsGroup.setVisibility(sms ? View.VISIBLE : View.GONE);
        emailGroup.setVisibility(sms ? View.GONE : View.VISIBLE);
        // A text that never arrives is the most common sign-in problem: offer email right there.
        useEmail.setVisibility(sms && mode == MODE_LOGIN ? View.VISIBLE : View.GONE);
        showTip();
        showDevBanner();
        startTimers();
        (sms ? smsCode : emailCode).requestFocus();
    }

    private void showTip() {
        ((TextView) findViewById(R.id.otp_tip)).setText(needsEmail ? R.string.otp_tip_email : R.string.otp_tip);
    }

    private void showDevBanner() {
        String code = devSms != null ? devSms : devEmail;
        if (code == null) {
            devBanner.setVisibility(View.GONE);
            return;
        }
        String both = devSms != null && devEmail != null && !devSms.equals(devEmail)
                ? getString(R.string.dev_codes_both, devSms, devEmail) : getString(R.string.dev_code, code);
        devBanner.setText(both);
        devBanner.setVisibility(View.VISIBLE);
    }

    private void startTimers() {
        smsTimer = restartTimer(smsTimer, resendSms, smsResendAt);
        emailTimer = restartTimer(emailTimer, resendEmail, emailResendAt);
    }

    private CountDownTimer restartTimer(@Nullable CountDownTimer old, MaterialButton button, long until) {
        if (old != null) old.cancel();
        long left = until - System.currentTimeMillis();
        if (left <= 0) {
            button.setEnabled(true);
            button.setText(R.string.btn_resend);
            return null;
        }
        button.setEnabled(false);
        CountDownTimer t = new CountDownTimer(left, 1000) {
            @Override
            public void onTick(long ms) {
                long s = (ms + 999) / 1000;
                button.setText(getString(R.string.btn_resend_in, s / 60, s % 60));
            }

            @Override
            public void onFinish() {
                button.setEnabled(true);
                button.setText(R.string.btn_resend);
            }
        };
        t.start();
        return t;
    }

    // ---------------------------------------------------------------- resend

    private void resend(String channel) {
        if (!Net.isOnline(this)) {
            showError(getString(R.string.err_offline));
            return;
        }
        formError.setVisibility(View.GONE);
        setBusy(true);
        if (mode == MODE_SIGNUP && signup != null) {
            ApiClient.get(this).signupResend(signup, channel).enqueue(new Callback<ApiModels.SignupStarted>() {
                @Override
                public void onResponse(@NonNull Call<ApiModels.SignupStarted> call,
                                       @NonNull Response<ApiModels.SignupStarted> response) {
                    if (isFinishing()) return;
                    setBusy(false);
                    if (response.isSuccessful() && response.body() != null) {
                        showSignupSent(response.body(), false);
                        Toast.makeText(OtpActivity.this, R.string.toast_code_sent, Toast.LENGTH_SHORT).show();
                    } else {
                        showError(ApiError.from(response).message(OtpActivity.this));
                    }
                }

                @Override
                public void onFailure(@NonNull Call<ApiModels.SignupStarted> call, @NonNull Throwable t) {
                    onNetworkFailure(t);
                }
            });
            return;
        }
        Call<ApiModels.CodeSent> call = mode == MODE_DELETE ? ApiClient.get(this).deleteStart()
                : ApiClient.get(this).loginStart(new ApiModels.LoginRequest(identifier, channel));
        call.enqueue(new Callback<ApiModels.CodeSent>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.CodeSent> c, @NonNull Response<ApiModels.CodeSent> response) {
                if (isFinishing()) return;
                setBusy(false);
                if (response.isSuccessful() && response.body() != null) {
                    smsCode.setText("");
                    emailCode.setText("");
                    showSingleSent(response.body());
                    Toast.makeText(OtpActivity.this, R.string.toast_code_sent, Toast.LENGTH_SHORT).show();
                } else {
                    showError(ApiError.from(response).message(OtpActivity.this));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.CodeSent> c, @NonNull Throwable t) {
                onNetworkFailure(t);
            }
        });
    }

    // ---------------------------------------------------------------- verify

    private void autoSubmit() {
        String sms = text(smsCode), mail = text(emailCode);
        boolean complete = (!needsSms || sms.length() == 6) && (!needsEmail || mail.length() == 6);
        String key = sms + "|" + mail;
        // Once per typed value, and never for a destructive action.
        if (complete && !busy && mode != MODE_DELETE && !key.equals(lastAutoSubmitted)) {
            lastAutoSubmitted = key;
            submit();
        }
    }

    private void submit() {
        formError.setVisibility(View.GONE);
        smsLayout.setError(null);
        emailLayout.setError(null);
        String sms = text(smsCode), mail = text(emailCode);
        boolean ok = true;
        if (needsSms && sms.length() != 6) {
            smsLayout.setError(getString(R.string.err_code_length));
            ok = false;
        }
        if (needsEmail && mail.length() != 6) {
            emailLayout.setError(getString(R.string.err_code_length));
            ok = false;
        }
        if (!ok) return;
        if (!Net.isOnline(this)) {
            showError(getString(R.string.err_offline));
            return;
        }
        setBusy(true);
        if (mode == MODE_SIGNUP && signup != null) {
            ApiClient.get(this).signupVerify(new ApiModels.SignupVerifyRequest(signup, needsSms ? sms : null,
                    needsEmail ? mail : null))
                    .enqueue(sessionCallback);
        } else if (mode == MODE_LOGIN) {
            ApiClient.get(this).loginVerify(new ApiModels.LoginVerifyRequest(identifier, needsSms ? sms : mail))
                    .enqueue(sessionCallback);
        } else {
            deleteAccount(needsSms ? sms : mail);
        }
    }

    private final Callback<ApiModels.Session> sessionCallback = new Callback<ApiModels.Session>() {
        @Override
        public void onResponse(@NonNull Call<ApiModels.Session> call, @NonNull Response<ApiModels.Session> response) {
            if (isFinishing()) return;
            setBusy(false);
            ApiModels.Session s = response.body();
            if (!response.isSuccessful() || s == null || s.token == null) {
                showCodeError(ApiError.from(response));
                return;
            }
            Account.signedIn(OtpActivity.this, s);
            CheckRepository.importLegacy(OtpActivity.this);
            Account.refresh(OtpActivity.this, null);
            Intent next = mode == MODE_SIGNUP ? PlanActivity.intent(OtpActivity.this, PlanActivity.REASON_SIGNUP)
                    : new Intent(OtpActivity.this, MainActivity.class);
            startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
        }

        @Override
        public void onFailure(@NonNull Call<ApiModels.Session> call, @NonNull Throwable t) {
            onNetworkFailure(t);
        }
    };

    private void deleteAccount(String code) {
        long userId = Account.userId(this);
        ApiClient.get(this).deleteAccount(new ApiModels.CodeRequest(code)).enqueue(new Callback<ApiModels.Status>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.Status> call, @NonNull Response<ApiModels.Status> response) {
                if (isFinishing()) return;
                setBusy(false);
                if (!response.isSuccessful()) {
                    showCodeError(ApiError.from(response));
                    return;
                }
                Context app = getApplicationContext();
                CheckRepository.clear(app, userId, null);
                Account.clear(app);
                startActivity(WelcomeActivity.restart(app, R.string.toast_account_deleted));
                finish();
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.Status> call, @NonNull Throwable t) {
                onNetworkFailure(t);
            }
        });
    }

    private void showCodeError(ApiError e) {
        String message = e.message(this);
        if ("sms_code".equals(e.field) || (e.field != null && e.field.equals("code") && needsSms)) {
            smsLayout.setError(message);
        } else if ("email_code".equals(e.field) || "code".equals(e.field)) {
            emailLayout.setError(message);
        } else {
            showError(message);
        }
        if (e.is("too_many_attempts") || e.is("code_expired")) showError(getString(R.string.err_get_new_code));
    }

    private void onNetworkFailure(Throwable t) {
        if (isFinishing()) return;
        setBusy(false);
        showError(ApiError.from(t).message(this));
    }

    private void showError(String message) {
        formError.setText(message);
        formError.setVisibility(View.VISIBLE);
    }

    private void setBusy(boolean b) {
        busy = b;
        verify.setEnabled(!b);
        progress.setVisibility(b ? View.VISIBLE : View.GONE);
    }

    private static String text(TextInputEditText field) {
        return field.getText() != null ? field.getText().toString().trim() : "";
    }
}
