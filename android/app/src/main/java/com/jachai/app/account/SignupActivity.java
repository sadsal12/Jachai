package com.jachai.app.account;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.gson.Gson;
import com.jachai.app.BaseActivity;
import com.jachai.app.Insets;
import com.jachai.app.Net;
import com.jachai.app.R;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiError;
import com.jachai.app.api.ApiModels;
import com.jachai.app.ui.SingleClick;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Name, then a phone number (with country, Bangladesh first) or an email: one of them, chosen with a switch. Only
 * the chosen field is shown and only its code is sent. Mistakes are shown under the field before any code is sent.
 */
public class SignupActivity extends BaseActivity {
    private TextInputLayout nameLayout, phoneLayout, emailLayout;
    private TextInputEditText name, phone, email;
    private Spinner country;
    private String[] countryCodes;
    private TextView formError;
    private MaterialButton continueButton, loginInstead;
    private View progress, phoneGroup;
    private MaterialButtonToggleGroup method;
    private static final String STATE_EMAIL = "use_email";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_signup);
        Insets.padForSystemBars(findViewById(R.id.scroll));

        nameLayout = findViewById(R.id.name_layout);
        phoneLayout = findViewById(R.id.phone_layout);
        emailLayout = findViewById(R.id.email_layout);
        name = findViewById(R.id.name);
        phone = findViewById(R.id.phone);
        email = findViewById(R.id.email);
        country = findViewById(R.id.country);
        formError = findViewById(R.id.form_error);
        continueButton = findViewById(R.id.btn_continue);
        loginInstead = findViewById(R.id.btn_login_instead);
        progress = findViewById(R.id.progress);
        phoneGroup = findViewById(R.id.phone_group);
        method = findViewById(R.id.method_group);
        if (savedInstanceState != null && savedInstanceState.getBoolean(STATE_EMAIL)) method.check(R.id.method_email);
        showMethod();
        method.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            formError.setVisibility(View.GONE);
            showMethod();
        });

        countryCodes = getResources().getStringArray(R.array.country_codes);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.item_spinner,
                getResources().getStringArray(R.array.country_names));
        adapter.setDropDownViewResource(R.layout.item_spinner);
        country.setAdapter(adapter);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        loginInstead.setOnClickListener(v -> {
            startActivity(new Intent(this, LoginActivity.class));
            finish();
        });
        continueButton.setOnClickListener(SingleClick.of(v -> submit()));

        // Check each field when the person moves on from it, not on every keystroke.
        name.setOnFocusChangeListener((v, has) -> { if (!has) checkName(); });
        // Leaving a field empty is not a mistake yet (Send code still flags it); a wrong value is.
        phone.setOnFocusChangeListener((v, has) -> { if (!has && !text(phone).trim().isEmpty()) checkPhone(); });
        email.setOnFocusChangeListener((v, has) -> { if (!has && !text(email).trim().isEmpty()) checkEmail(); });
        email.setOnEditorActionListener((v, actionId, event) -> {
            submit();
            return true;
        });
        phone.setOnEditorActionListener((v, actionId, event) -> {
            submit();
            return true;
        });
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_EMAIL, useEmail());
    }

    private boolean useEmail() {
        return method.getCheckedButtonId() == R.id.method_email;
    }

    /** Show only the chosen field; the other one is cleared of errors so it can't block the form. */
    private void showMethod() {
        boolean mail = useEmail();
        phoneGroup.setVisibility(mail ? View.GONE : View.VISIBLE);
        emailLayout.setVisibility(mail ? View.VISIBLE : View.GONE);
        (mail ? phoneLayout : emailLayout).setError(null);
    }

    private String code() {
        return countryCodes[Math.max(0, country.getSelectedItemPosition())];
    }

    private boolean checkName() {
        boolean ok = Validate.name(text(name));
        nameLayout.setError(ok ? null : getString(R.string.err_name));
        return ok;
    }

    private boolean checkPhone() {
        boolean ok = Validate.phone(code(), text(phone));
        phoneLayout.setError(ok || text(phone).isEmpty() && phone.hasFocus() ? null : getString(R.string.err_phone));
        return ok;
    }

    private boolean checkEmail() {
        boolean ok = Validate.email(text(email));
        emailLayout.setError(ok ? null : getString(R.string.err_email));
        return ok;
    }

    private void submit() {
        formError.setVisibility(View.GONE);
        boolean mail = useEmail();
        boolean ok = checkName() & (mail ? checkEmail() : checkPhone());
        if (!ok) return;
        if (!Net.isOnline(this)) {
            showError(getString(R.string.err_offline));
            return;
        }
        // The other field is left out (null), so the server sends a code only to the chosen one.
        ApiModels.SignupRequest req = new ApiModels.SignupRequest(text(name).trim(),
                mail ? null : text(phone).trim(), mail ? text(email).trim() : null, code());
        setBusy(true);
        ApiClient.get(this).signupStart(req).enqueue(new Callback<ApiModels.SignupStarted>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.SignupStarted> call,
                                   @NonNull Response<ApiModels.SignupStarted> response) {
                if (isFinishing()) return;
                setBusy(false);
                if (response.isSuccessful() && response.body() != null) {
                    startActivity(new Intent(SignupActivity.this, OtpActivity.class)
                            .putExtra(OtpActivity.EXTRA_MODE, OtpActivity.MODE_SIGNUP)
                            .putExtra(OtpActivity.EXTRA_REQUEST, new Gson().toJson(req))
                            .putExtra(OtpActivity.EXTRA_SENT, new Gson().toJson(response.body())));
                    return;
                }
                ApiError e = ApiError.from(response);
                if ("phone".equals(e.field) || e.is("invalid_phone")) {
                    phoneLayout.setError(e.message(SignupActivity.this));
                } else if ("email".equals(e.field) || e.is("invalid_email")) {
                    emailLayout.setError(e.message(SignupActivity.this));
                } else if (e.is("invalid_name")) {
                    nameLayout.setError(e.message(SignupActivity.this));
                } else {
                    showError(e.message(SignupActivity.this));
                }
                // Already registered: make "Log in" the obvious next step.
                if (e.is("account_exists")) loginInstead.requestFocus();
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.SignupStarted> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                setBusy(false);
                showError(ApiError.from(t).message(SignupActivity.this));
            }
        });
    }

    private void showError(String message) {
        formError.setText(message);
        formError.setVisibility(View.VISIBLE);
    }

    private void setBusy(boolean busy) {
        continueButton.setEnabled(!busy);
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private static String text(TextInputEditText field) {
        return field.getText() != null ? field.getText().toString() : "";
    }
}
