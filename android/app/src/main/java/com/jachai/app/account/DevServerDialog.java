package com.jachai.app.account;

import android.app.Activity;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.jachai.app.R;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiModels;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Hidden developer settings, reachable before login (hold the headline for 5 seconds on the first screen or Log in):
 * set the server address, test it, or go back to the one built into the app. Without this a dead or moved server
 * can't be fixed, because Settings needs a login and logging in needs the server.
 */
public final class DevServerDialog {
    private DevServerDialog() {}

    public static void show(Activity a) {
        if (a.isFinishing()) return;
        View view = a.getLayoutInflater().inflate(R.layout.dialog_dev_server, null);
        EditText url = view.findViewById(R.id.dev_server_url);
        TextView status = view.findViewById(R.id.dev_server_status);
        url.setText(ApiClient.getBaseUrl(a));

        AlertDialog dialog = new MaterialAlertDialogBuilder(a)
                .setTitle(R.string.dev_settings_title)
                .setView(view)
                .setPositiveButton(R.string.btn_save_server, null)   // set below, so the dialog stays open
                .setNeutralButton(R.string.btn_reset_default, null)
                .setNegativeButton(R.string.btn_close, null)
                .show();

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!ApiClient.setBaseUrl(a, url.getText().toString())) {
                setStatus(a, status, a.getString(R.string.server_invalid_url), R.color.status_bad);
                return;
            }
            url.setText(ApiClient.getBaseUrl(a));
            check(a, dialog, status);
        });
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            ApiClient.setBaseUrl(a, "");
            url.setText(ApiClient.getBaseUrl(a));
            check(a, dialog, status);
        });
    }

    private static void check(Activity a, AlertDialog dialog, TextView status) {
        setStatus(a, status, a.getString(R.string.server_checking), R.color.text_muted);
        ApiClient.get(a).health().enqueue(new Callback<ApiModels.Health>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.Health> call, @NonNull Response<ApiModels.Health> response) {
                if (!dialog.isShowing()) return;
                ApiModels.Health h = response.body();
                if (response.isSuccessful() && h != null && "ok".equals(h.status)) {
                    setStatus(a, status, a.getString(h.mockMode ? R.string.server_ok_mock : R.string.server_ok, h.version),
                            R.color.status_ok);
                } else {
                    setStatus(a, status, a.getString(R.string.server_error_code, response.code()), R.color.status_bad);
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.Health> call, @NonNull Throwable t) {
                if (!dialog.isShowing()) return;
                setStatus(a, status, a.getString(R.string.server_unreachable), R.color.status_bad);
            }
        });
    }

    private static void setStatus(Activity a, TextView status, String text, int color) {
        status.setText(text);
        status.setTextColor(ContextCompat.getColor(a, color));
    }
}
