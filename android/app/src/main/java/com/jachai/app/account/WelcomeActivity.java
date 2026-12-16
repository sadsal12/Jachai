package com.jachai.app.account;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import androidx.core.os.LocaleListCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.jachai.app.BaseActivity;
import com.jachai.app.Insets;
import com.jachai.app.MainActivity;
import com.jachai.app.R;
import com.jachai.app.UiPrefs;

import java.util.Locale;

/**
 * First run: why Jachai exists, what you get, what it costs (three short pages), then create an account or log in.
 * Also where the app lands after signing out or after the session expires.
 */
public class WelcomeActivity extends BaseActivity {
    public static final String EXTRA_NOTICE = "notice";
    private static final String STATE_PAGE = "page";
    private static final int[] ICONS = {R.drawable.ic_shield_check, R.drawable.ic_image, R.drawable.ic_history};
    private static final int[] TITLES = {R.string.onb1_title, R.string.onb2_title, R.string.onb3_title};
    private static final int[] BODIES = {R.string.onb1_body, R.string.onb2_body, R.string.onb3_body};

    private int page;
    private ImageView icon;
    private TextView title, body;
    private LinearLayout dots;
    private MaterialButton next, login, skip;

    /** Back to the start with nothing else on the stack, e.g. after signing out. */
    public static Intent restart(Context c, int noticeRes) {
        return new Intent(c, WelcomeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(EXTRA_NOTICE, noticeRes);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        if (Account.isSignedIn(this)) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_welcome);
        Insets.padForSystemBars(findViewById(R.id.scroll));

        icon = findViewById(R.id.page_icon);
        title = findViewById(R.id.page_title);
        body = findViewById(R.id.page_body);
        dots = findViewById(R.id.dots);
        next = findViewById(R.id.btn_next);
        login = findViewById(R.id.btn_login);
        skip = findViewById(R.id.btn_skip);

        // Returning users (signed out, or a new phone) skip straight to the account buttons.
        page = savedInstanceState != null ? savedInstanceState.getInt(STATE_PAGE)
                : UiPrefs.onboarded(this) ? TITLES.length - 1 : 0;
        next.setOnClickListener(v -> {
            if (page < TITLES.length - 1) {
                page++;
                render();
            } else {
                UiPrefs.setOnboarded(this);
                startActivity(new Intent(this, SignupActivity.class));
            }
        });
        login.setOnClickListener(v -> {
            UiPrefs.setOnboarded(this);
            startActivity(new Intent(this, LoginActivity.class));
        });
        skip.setOnClickListener(v -> {
            page = TITLES.length - 1;
            render();
        });
        setUpLanguage();
        render();

        int notice = getIntent().getIntExtra(EXTRA_NOTICE, 0);
        if (notice != 0 && savedInstanceState == null) Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_PAGE, page);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Account.isSignedIn(this)) finish();  // signed in from a screen above this one
    }

    private void render() {
        boolean last = page == TITLES.length - 1;
        icon.setImageResource(ICONS[page]);
        title.setText(TITLES[page]);
        body.setText(BODIES[page]);
        next.setText(last ? R.string.btn_create_account : R.string.btn_next);
        login.setVisibility(last ? View.VISIBLE : View.GONE);
        skip.setVisibility(last ? View.GONE : View.VISIBLE);

        dots.removeAllViews();
        int size = Math.round(10 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < TITLES.length; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(i == page ? size * 3 : size, size);
            lp.setMarginStart(size / 2);
            lp.setMarginEnd(size / 2);
            dot.setBackgroundResource(R.drawable.bg_pill);
            dot.setBackgroundTintList(ContextCompat.getColorStateList(this, i == page ? R.color.accent : R.color.outline));
            dots.addView(dot, lp);
        }
        String step = getString(R.string.onb_step, page + 1, TITLES.length);
        title.setContentDescription(step + ". " + getString(TITLES[page]));
    }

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
}
