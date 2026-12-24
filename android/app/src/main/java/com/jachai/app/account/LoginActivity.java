package com.jachai.app.account;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;

import com.google.android.material.button.MaterialButton;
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

/** One field: the phone number or email of the account. A code goes there (or to the email, if SMS isn't set up). */
public class LoginActivity extends BaseActivity {
    private TextInputLayout identifierLayout;
    private TextInputEditText identifier;
    private TextView formError;
    private MaterialButton continueButton;
    private View progress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_login);
        Insets.padForSystemBars(findViewById(R.id.scroll));

        identifierLayout = findViewById(R.id.identifier_layout);
        identifier = findViewById(R.id.identifier);
        formError = findViewById(R.id.form_error);
        continueButton = findViewById(R.id.btn_continue);
        progress = findViewById(R.id.progress);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        // Hidden: hold the title 5 s to set the server (no login needed).
        com.jachai.app.ui.SecretHold.attach(findViewById(R.id.login_title), () -> DevServerDialog.show(this));
        findViewById(R.id.btn_signup_instead).setOnClickListener(v -> {
            startActivity(new Intent(this, SignupActivity.class));
            finish();
        });
        continueButton.setOnClickListener(SingleClick.of(v -> submit()));
        identifier.setOnEditorActionListener((v, actionId, event) -> {
            submit();
            return true;
        });
    }

    private void submit() {
        formError.setVisibility(View.GONE);
        String id = identifier.getText() != null ? identifier.getText().toString().trim() : "";
        boolean ok = Validate.looksLikeEmail(id) ? Validate.email(id) : Validate.digits(id).length() >= 8;
        if (!ok) {
            identifierLayout.setError(getString(R.string.err_identifier));
            return;
        }
        identifierLayout.setError(null);
        if (!Net.isOnline(this)) {
            showError(getString(R.string.err_offline));
            return;
        }
        setBusy(true);
        ApiClient.get(this).loginStart(new ApiModels.LoginRequest(id, null)).enqueue(new Callback<ApiModels.CodeSent>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.CodeSent> call, @NonNull Response<ApiModels.CodeSent> response) {
                if (isFinishing()) return;
                setBusy(false);
                if (response.isSuccessful() && response.body() != null) {
                    startActivity(new Intent(LoginActivity.this, OtpActivity.class)
                            .putExtra(OtpActivity.EXTRA_MODE, OtpActivity.MODE_LOGIN)
                            .putExtra(OtpActivity.EXTRA_IDENTIFIER, id)
                            .putExtra(OtpActivity.EXTRA_SENT, new Gson().toJson(response.body())));
                    return;
                }
                ApiError e = ApiError.from(response);
                if (e.is("no_account")) {
                    identifierLayout.setError(e.message(LoginActivity.this));
                } else {
                    showError(e.message(LoginActivity.this));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.CodeSent> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                setBusy(false);
                showError(ApiError.from(t).message(LoginActivity.this));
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
}
