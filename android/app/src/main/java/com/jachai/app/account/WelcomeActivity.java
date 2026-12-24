package com.jachai.app.account;

import android.content.Context;
import android.content.Intent;
import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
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
    private static final int[] SCENES = {R.id.art_message, R.id.art_photo, R.id.art_pass};
    private static final int[] TITLES = {R.string.onb1_title, R.string.onb2_title, R.string.onb3_title};
    private static final int[] BODIES = {R.string.onb1_body, R.string.onb2_body, R.string.onb3_body};

    private int page, shownScene = -1;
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

        title = findViewById(R.id.page_title);
        body = findViewById(R.id.page_body);
        dots = findViewById(R.id.dots);
        next = findViewById(R.id.btn_next);
        login = findViewById(R.id.btn_login);
        skip = findViewById(R.id.btn_skip);

        // Always from the first page. Returning users don't need to page through: "I already have an account"
        // is on every page, and Skip jumps to the end.
        Bundle restored = restoredState(savedInstanceState);
        page = restored != null ? restored.getInt(STATE_PAGE) : 0;
        next.setOnClickListener(v -> {
            if (page < TITLES.length - 1) {
                go(page + 1);
            } else {
                UiPrefs.setOnboarded(this);
                startActivity(new Intent(this, SignupActivity.class));
            }
        });
        login.setOnClickListener(v -> {
            UiPrefs.setOnboarded(this);
            startActivity(new Intent(this, LoginActivity.class));
        });
        skip.setOnClickListener(v -> go(TITLES.length - 1));
        setUpSwipe();
        setUpLanguage();
        // Hidden: hold the headline 5 s to set the server (no login needed).
        com.jachai.app.ui.SecretHold.attach(title, () -> DevServerDialog.show(this));
        render();

        int notice = getIntent().getIntExtra(EXTRA_NOTICE, 0);
        if (notice != 0 && restored == null) Toast.makeText(this, notice, Toast.LENGTH_LONG).show();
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

    private void go(int to) {
        if (to < 0 || to >= TITLES.length || to == page) return;
        int direction = to > page ? 1 : -1;
        page = to;
        // Text slides a little in the direction of travel; the scene crossfades.
        float shift = 16 * getResources().getDisplayMetrics().density * direction;
        for (View v : new View[]{title, body}) {
            v.setAlpha(0f);
            v.setTranslationX(shift);
            v.animate().alpha(1f).translationX(0f).setDuration(240).setInterpolator(EASE).start();
        }
        render();
    }

    private static final PathInterpolator EASE = new PathInterpolator(0.2f, 0f, 0f, 1f);

    private void render() {
        boolean last = page == TITLES.length - 1;
        showScene(page);
        title.setText(TITLES[page]);
        body.setText(BODIES[page]);
        next.setText(last ? R.string.btn_create_account : R.string.btn_next);
        // Log in is offered on every page; Skip hides on the last one (INVISIBLE, so nothing moves).
        login.setVisibility(View.VISIBLE);
        skip.setVisibility(last ? View.INVISIBLE : View.VISIBLE);

        dots.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int size = Math.round(8 * d);
        for (int i = 0; i < TITLES.length; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(i == page ? Math.round(24 * d) : size, size);
            lp.setMarginStart(Math.round(4 * d));
            lp.setMarginEnd(Math.round(4 * d));
            dot.setBackgroundResource(R.drawable.bg_pill);
            dot.setBackgroundTintList(ContextCompat.getColorStateList(this, i == page ? R.color.accent : R.color.outline));
            dots.addView(dot, lp);
        }
        String step = getString(R.string.onb_step, page + 1, TITLES.length);
        title.setContentDescription(step + ". " + getString(TITLES[page]));
    }

    private void showScene(int index) {
        if (index == shownScene) return;
        boolean animate = shownScene >= 0;
        for (int i = 0; i < SCENES.length; i++) {
            View scene = findViewById(SCENES[i]);
            scene.animate().cancel();
            if (i == index) {
                scene.setVisibility(View.VISIBLE);
                if (animate) {
                    scene.setAlpha(0f);
                    scene.setScaleX(0.96f);
                    scene.setScaleY(0.96f);
                    scene.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(EASE).start();
                }
            } else if (i == shownScene && animate) {
                scene.animate().alpha(0f).setDuration(160)
                        .withEndAction(() -> scene.setVisibility(View.INVISIBLE)).start();
            } else {
                scene.setVisibility(View.INVISIBLE);
            }
        }
        shownScene = index;
    }

    /** Swipe left or right anywhere on the page, as well as the buttons. */
    @SuppressLint("ClickableViewAccessibility")
    private void setUpSwipe() {
        GestureDetector detector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || Math.abs(vx) < Math.abs(vy) * 1.5f || Math.abs(vx) < 600) return false;
                boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                go(page + ((vx < 0) != rtl ? 1 : -1));
                return true;
            }
        });
        findViewById(R.id.art).setOnTouchListener((v, ev) -> detector.onTouchEvent(ev));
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
