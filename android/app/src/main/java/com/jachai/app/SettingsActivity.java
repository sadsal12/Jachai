package com.jachai.app;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.Manifest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import androidx.activity.EdgeToEdge;
import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import androidx.core.os.LocaleListCompat;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.jachai.app.account.Account;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiModels;
import com.jachai.app.notify.Notifications;
import com.jachai.app.notify.Reminders;

import java.util.Locale;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/** Appearance, language, text size, alerts and notifications. Every switch here is saved and takes effect. */
public class SettingsActivity extends BaseActivity {

    private MaterialSwitch weekly, plan;
    private boolean updatingSwitches;
    private EditText serverUrl;
    private TextView serverStatus, serverState;
    private View serverDot;
    private ObjectAnimator dotPulse;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        Insets.padForSystemBars(findViewById(R.id.scroll));

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        setUpTheme();
        setUpLanguage();
        setUpTextSize();

        MaterialSwitch vibrate = findViewById(R.id.switch_vibrate);
        vibrate.setChecked(UiPrefs.vibrateOnFake(this));
        vibrate.setOnCheckedChangeListener((b, on) -> UiPrefs.setVibrateOnFake(this, on));
        MaterialSwitch readAloud = findViewById(R.id.switch_read_aloud);
        readAloud.setChecked(UiPrefs.readAloud(this));
        readAloud.setOnCheckedChangeListener((b, on) -> UiPrefs.setReadAloud(this, on));
        weekly = findViewById(R.id.switch_weekly);
        plan = findViewById(R.id.switch_plan);
        weekly.setOnCheckedChangeListener((b, on) -> onNotificationSwitch(b, on, true));
        plan.setOnCheckedChangeListener((b, on) -> onNotificationSwitch(b, on, false));

        // The server address is a developer tool: shown here in debug builds; any build has the hidden menu
        // (hold the headline for 5 seconds on the first screen or Log in).
        if (BuildConfig.DEBUG) {
            findViewById(R.id.server_section).setVisibility(View.VISIBLE);
            serverUrl = findViewById(R.id.server_url);
            serverStatus = findViewById(R.id.server_status);
            serverState = findViewById(R.id.server_state);
            serverDot = findViewById(R.id.server_dot);
            serverUrl.setText(ApiClient.getBaseUrl(this));
            findViewById(R.id.btn_save_server).setOnClickListener(v -> saveServerAndCheck());
            checkHealth();
        }
        setUpInfoRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showNotificationState();
    }

    // ---------------------------------------------------------------- notifications

    /**
     * The switches show what will actually happen: if the phone blocks Jachai's notifications they read "off" with
     * a note, and turning one on asks for permission (or opens the system page when Android won't ask again).
     */
    private void showNotificationState() {
        boolean allowed = Notifications.allowed(this);
        updatingSwitches = true;
        weekly.setChecked(allowed && UiPrefs.notifyWeekly(this));
        plan.setChecked(allowed && UiPrefs.notifyPlan(this));
        updatingSwitches = false;
        ((TextView) findViewById(R.id.switch_weekly_sub)).setText(allowed ? R.string.set_notify_weekly_sub : R.string.set_notify_blocked);
        ((TextView) findViewById(R.id.switch_plan_sub)).setText(allowed ? R.string.set_notify_plan_sub : R.string.set_notify_blocked);
    }

    private void onNotificationSwitch(CompoundButton b, boolean on, boolean isWeekly) {
        if (updatingSwitches) return;
        if (isWeekly) UiPrefs.setNotifyWeekly(this, on); else UiPrefs.setNotifyPlan(this, on);
        if (isWeekly && on) Reminders.scheduleWeekly(this);
        if (!isWeekly) Reminders.schedulePlanReminders(this, on ? Account.entitlement(this) : null);
        if (!on || Notifications.allowed(this)) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                && !UiPrefs.firstNotificationAsk(this)) {
            openNotificationSettings();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else {
            openNotificationSettings();
        }
    }

    private final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!granted) openNotificationSettings();
                showNotificationState();
            });

    private void openNotificationSettings() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.notify_blocked_title)
                .setMessage(R.string.notify_blocked_body)
                .setPositiveButton(R.string.btn_open_settings, (d, w) -> {
                    Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    Intent i = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            ? new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                            : details;
                    try {
                        startActivity(i);
                    } catch (ActivityNotFoundException e) {
                        startActivity(details);
                    }
                })
                .setNegativeButton(R.string.btn_not_now, (d, w) -> showNotificationState())
                .setOnCancelListener(d -> showNotificationState())
                .show();
    }

    // ---------------------------------------------------------------- appearance

    private void setUpTheme() {
        MaterialButtonToggleGroup group = findViewById(R.id.theme_group);
        String theme = UiPrefs.theme(this);
        group.check(UiPrefs.THEME_DARK.equals(theme) ? R.id.theme_dark
                : UiPrefs.THEME_LIGHT.equals(theme) ? R.id.theme_light : R.id.theme_system);
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            UiPrefs.setTheme(this, id == R.id.theme_dark ? UiPrefs.THEME_DARK
                    : id == R.id.theme_light ? UiPrefs.THEME_LIGHT : UiPrefs.THEME_SYSTEM);
        });
    }

    /** Follows the device language until the user picks one here. */
    private void setUpLanguage() {
        MaterialButtonToggleGroup group = findViewById(R.id.lang_group);
        LocaleListCompat current = AppCompatDelegate.getApplicationLocales();
        String language = current.isEmpty() ? Locale.getDefault().getLanguage() : current.get(0).getLanguage();
        group.check("bn".equals(language) ? R.id.lang_bn : R.id.lang_en);
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(id == R.id.lang_bn ? "bn" : "en"));
        });
    }

    private void setUpTextSize() {
        MaterialButtonToggleGroup group = findViewById(R.id.size_group);
        int[] ids = {R.id.size_small, R.id.size_medium, R.id.size_large, R.id.size_xlarge};
        group.check(ids[Math.min(UiPrefs.textSize(this), ids.length - 1)]);
        // Each button previews its own size, so "Extra large" at 22sp needs two lines on a phone.
        for (int id : ids) ((TextView) findViewById(id)).setMaxLines(2);
        group.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            int size = id == R.id.size_small ? UiPrefs.SIZE_SMALL : id == R.id.size_medium ? UiPrefs.SIZE_MEDIUM
                    : id == R.id.size_large ? UiPrefs.SIZE_LARGE : UiPrefs.SIZE_XLARGE;
            if (size == UiPrefs.textSize(this)) return;
            UiPrefs.setTextSize(this, size);
            restartSmoothly();
        });
    }

    // ---------------------------------------------------------------- server

    private void saveServerAndCheck() {
        if (!ApiClient.setBaseUrl(this, serverUrl.getText().toString())) {
            serverStatus.setText(R.string.server_invalid_url);
            showConnection(R.color.status_bad, R.string.status_offline, false);
            return;
        }
        serverUrl.setText(ApiClient.getBaseUrl(this));
        checkHealth();
    }

    private void checkHealth() {
        serverStatus.setText(R.string.server_checking);
        showConnection(R.color.status_wait, R.string.status_checking, true);
        ApiClient.get(this).health().enqueue(new Callback<ApiModels.Health>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.Health> call, @NonNull Response<ApiModels.Health> response) {
                if (isFinishing()) return;
                ApiModels.Health h = response.body();
                if (response.isSuccessful() && h != null && "ok".equals(h.status)) {
                    serverStatus.setText(getString(h.mockMode ? R.string.server_ok_mock : R.string.server_ok, h.version));
                    showConnection(R.color.status_ok, R.string.status_connected, true);
                } else {
                    serverStatus.setText(getString(R.string.server_error_code, response.code()));
                    showConnection(R.color.status_bad, R.string.status_offline, false);
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.Health> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                serverStatus.setText(R.string.server_unreachable);
                showConnection(R.color.status_bad, R.string.status_offline, false);
            }
        });
    }

    /** The coloured light next to "Server"; the word beside it means colour is never the only signal. */
    private void showConnection(@ColorRes int color, @StringRes int label, boolean pulse) {
        serverDot.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this, color)));
        serverState.setText(label);
        if (dotPulse != null) dotPulse.cancel();
        serverDot.setAlpha(1f);
        if (pulse) {
            dotPulse = ObjectAnimator.ofFloat(serverDot, View.ALPHA, 1f, 0.35f).setDuration(900);
            dotPulse.setRepeatMode(ValueAnimator.REVERSE);
            dotPulse.setRepeatCount(ValueAnimator.INFINITE);
            dotPulse.start();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (dotPulse != null) dotPulse.cancel();
    }

    // ---------------------------------------------------------------- help & info

    private void setUpInfoRows() {
        LinearLayout rows = findViewById(R.id.info_rows);
        addRow(rows, R.drawable.ic_info, getString(R.string.set_how_to), null, v -> new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.set_how_to)
                .setMessage(R.string.how_to_body)
                .setPositiveButton(R.string.btn_ok, null)
                .show());
        addRow(rows, R.drawable.ic_shield_check, getString(R.string.set_privacy), getString(R.string.set_privacy_sub),
                v -> startActivity(new Intent(this, PrivacyActivity.class)));
        if (!BuildConfig.SUPPORT_EMAIL.isEmpty()) {
            addRow(rows, R.drawable.ic_person, getString(R.string.set_contact), BuildConfig.SUPPORT_EMAIL, v -> {
                Intent mail = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + BuildConfig.SUPPORT_EMAIL))
                        .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.contact_subject, BuildConfig.VERSION_NAME));
                try {
                    startActivity(mail);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(this, getString(R.string.toast_no_email_app, BuildConfig.SUPPORT_EMAIL), Toast.LENGTH_LONG).show();
                }
            });
        }
        addRow(rows, R.drawable.ic_history, getString(R.string.set_about),
                getString(R.string.about_fmt, BuildConfig.VERSION_NAME), null);
    }

    private void addRow(LinearLayout parent, @DrawableRes int icon, String title, String subtitle, View.OnClickListener click) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_setting_row, parent, false);
        ((ImageView) row.findViewById(R.id.row_icon)).setImageResource(icon);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        TextView sub = row.findViewById(R.id.row_subtitle);
        if (subtitle != null) {
            sub.setText(subtitle);
            sub.setVisibility(View.VISIBLE);
        }
        if (click != null) {
            row.setOnClickListener(click);
        } else {
            row.findViewById(R.id.row_chevron).setVisibility(View.GONE);
            row.setBackground(null);
        }
        parent.addView(row);
    }
}
