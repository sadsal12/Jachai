package com.jachai.app;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.media.projection.MediaProjectionManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.jachai.app.ui.Times;
import com.jachai.app.account.Account;
import com.jachai.app.account.OtpActivity;
import com.jachai.app.account.PlanActivity;
import com.jachai.app.account.Validate;
import com.jachai.app.account.WelcomeActivity;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiError;
import com.jachai.app.api.ApiModels;
import com.jachai.app.bubble.BubbleService;
import com.jachai.app.data.CheckEntity;
import com.jachai.app.data.CheckRepository;
import com.jachai.app.data.StatsAggregator;
import com.jachai.app.notify.Notifications;
import com.jachai.app.ui.LineChart;
import com.jachai.app.ui.BigToggle;
import com.jachai.app.ui.FloatingNavBar;
import com.jachai.app.ui.SingleClick;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Home: four tabs (Text, Media, Bubble, Profile) behind a floating nav bar. The share sheet stays the main
 * entry point; these tabs are the in-app way to reach the same checks.
 *
 * Signed-out phones never get here: the first run goes to onboarding and sign-up, a signed-out session to Welcome.
 */
public class MainActivity extends BaseActivity {
    public static final String EXTRA_TAB = "tab";
    private static final String STATE_TAB = "tab", STATE_RANGE = "range";
    public static final int TAB_TEXT = 0, TAB_MEDIA = 1, TAB_BUBBLE = 2, TAB_PROFILE = 3;
    private static final int RECENT_ROWS = 10;

    private View[] pages;
    private FloatingNavBar nav;
    private EditText claimText;
    private BigToggle bubbleToggle;
    private TextView bubbleStatus;
    private StatsAggregator.Range range = StatsAggregator.Range.WEEK;
    private ConnectivityManager.NetworkCallback netCallback;

    private final ActivityResultLauncher<PickVisualMediaRequest> pickMedia =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), this::onMediaPicked);

    private final ActivityResultLauncher<Intent> screenCaptureConsent =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                ContextCompat.startForegroundService(this, new Intent(this, BubbleService.class)
                        .putExtra(BubbleService.EXTRA_RESULT_CODE, result.getResultCode())
                        .putExtra(BubbleService.EXTRA_RESULT_DATA, result.getData()));
                Toast.makeText(this, R.string.toast_bubble_started, Toast.LENGTH_LONG).show();
                showBubbleState(true, true);
                moveTaskToBack(true);  // get out of the way so the user can open the post
            });

    private final ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        if (routeAway()) return;
        setContentView(R.layout.activity_main);

        pages = new View[]{findViewById(R.id.page_text), findViewById(R.id.page_media),
                findViewById(R.id.page_bubble), findViewById(R.id.page_profile)};
        nav = findViewById(R.id.nav);
        claimText = findViewById(R.id.claim_text);
        bubbleToggle = findViewById(R.id.bubble_toggle);
        bubbleStatus = findViewById(R.id.bubble_status);
        applyInsets(findViewById(R.id.root));

        nav.addTab(R.drawable.ic_text, R.string.nav_text);
        nav.addTab(R.drawable.ic_image, R.string.nav_media);
        nav.addTab(R.drawable.ic_bubble, R.string.nav_bubble);
        nav.addTab(R.drawable.ic_person, R.string.nav_profile);
        nav.setOnTabSelectedListener(i -> showPage(i, true));
        nav.setOnTabReselectedListener(i -> ((ScrollView) pages[i]).smoothScrollTo(0, 0));
        Bundle restored = restoredState(savedInstanceState);
        int tab = restored != null ? restored.getInt(STATE_TAB, TAB_TEXT)
                : getIntent().getIntExtra(EXTRA_TAB, TAB_TEXT);
        if (restored != null) range = StatsAggregator.Range.values()[restored.getInt(STATE_RANGE)];
        nav.select(tab, false);
        showPage(tab, false);

        findViewById(R.id.btn_settings).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.plan_banner).setOnClickListener(v ->
                startActivity(PlanActivity.intent(this, PlanActivity.REASON_RENEW)));

        // Text
        findViewById(R.id.btn_paste).setOnClickListener(v -> pasteFromClipboard());
        findViewById(R.id.btn_clear).setOnClickListener(v -> claimText.setText(""));
        findViewById(R.id.btn_check_text).setOnClickListener(SingleClick.of(v -> checkText()));
        claimText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateTextBox();
            }
        });
        updateTextBox();
        findViewById(R.id.tile_media).setOnClickListener(v -> goToTab(TAB_MEDIA));
        findViewById(R.id.tile_bubble).setOnClickListener(v -> goToTab(TAB_BUBBLE));
        View.OnClickListener quotaTap = v -> {
            if (!Account.isUnlimited(this)) startActivity(PlanActivity.intent(this, PlanActivity.REASON_UPGRADE));
        };
        findViewById(R.id.quota_text).setOnClickListener(quotaTap);
        findViewById(R.id.quota_text_media).setOnClickListener(quotaTap);

        // Media
        findViewById(R.id.btn_pick_photo).setOnClickListener(SingleClick.of(v -> pickMedia(
                ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)));
        findViewById(R.id.btn_pick_video).setOnClickListener(SingleClick.of(v -> pickMedia(
                ActivityResultContracts.PickVisualMedia.VideoOnly.INSTANCE)));
        addInfoRows(findViewById(R.id.spot_list),
                new int[]{R.drawable.ic_image, R.drawable.ic_video, R.drawable.ic_screenshot},
                new int[]{R.string.spot_photo, R.string.spot_video, R.string.spot_screens});

        // Bubble
        addSteps(findViewById(R.id.bubble_steps),
                R.string.bubble_step1, R.string.bubble_step2, R.string.bubble_step3);
        bubbleToggle.setOnClickListener(SingleClick.of(v -> toggleBubble()));

        // Profile
        findViewById(R.id.btn_share_app).setOnClickListener(v -> shareApp());
        findViewById(R.id.btn_first_check).setOnClickListener(v -> {
            goToTab(TAB_TEXT);
            claimText.requestFocus();
        });
        findViewById(R.id.btn_plan).setOnClickListener(SingleClick.of(v ->
                startActivity(PlanActivity.intent(this, Account.isUnlimited(this)
                        ? PlanActivity.REASON_RENEW : PlanActivity.REASON_UPGRADE))));
        findViewById(R.id.btn_unlock_insights).setOnClickListener(SingleClick.of(v ->
                startActivity(PlanActivity.intent(this, PlanActivity.REASON_INSIGHTS))));
        findViewById(R.id.btn_clear_history).setOnClickListener(v -> confirmClearHistory());
        findViewById(R.id.btn_logout).setOnClickListener(v -> confirmLogout());
        findViewById(R.id.btn_delete_account).setOnClickListener(v -> confirmDeleteAccount());
        findViewById(R.id.split_bar).setClipToOutline(true);
        MaterialButtonToggleGroup rangeGroup = findViewById(R.id.range_group);
        rangeGroup.check(range == StatsAggregator.Range.WEEK ? R.id.range_week
                : range == StatsAggregator.Range.MONTH ? R.id.range_month : R.id.range_all);
        rangeGroup.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            range = id == R.id.range_month ? StatsAggregator.Range.MONTH
                    : id == R.id.range_all ? StatsAggregator.Range.ALL : StatsAggregator.Range.WEEK;
            refreshProfile(true);
        });

        CheckRepository.importLegacy(this);
        askForNotificationsOnce();
    }

    /** Not signed in, or signed up without picking a plan: go there instead. Returns true if it left. */
    private boolean routeAway() {
        if (!Account.isSignedIn(this)) {
            startActivity(new Intent(this, WelcomeActivity.class));
            finish();
            return true;
        }
        if (Account.needsPlanChoice(this)) {
            startActivity(PlanActivity.intent(this, PlanActivity.REASON_SIGNUP));
            finish();
            return true;
        }
        return false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra(EXTRA_TAB)) goToTab(intent.getIntExtra(EXTRA_TAB, TAB_TEXT));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Account.isSignedIn(this)) {  // the session ended while we were away (401, or deleted elsewhere)
            startActivity(WelcomeActivity.restart(this, R.string.toast_signed_out));
            finish();
            return;
        }
        showBubbleState(BubbleService.isRunning(), false);
        refreshAll(false);
        recheckNav();
        Account.refresh(this, (me, error) -> {
            if (isFinishing()) return;
            if (!Account.isSignedIn(this)) {
                startActivity(WelcomeActivity.restart(this, R.string.toast_signed_out));
                finish();
                return;
            }
            // Premium ended while the bubble was on: the bubble is a Premium feature.
            if (BubbleService.isRunning() && !Account.isUnlimited(this)) {
                startService(new Intent(this, BubbleService.class).setAction(BubbleService.ACTION_STOP));
                showBubbleState(false, false);
                Toast.makeText(this, R.string.toast_bubble_premium_ended, Toast.LENGTH_LONG).show();
            }
            refreshAll(false);
        });
        watchNetwork(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        watchNetwork(false);
        // Don't leave the keyboard (and a hidden nav bar) behind for the screen we come back to.
        View focus = getCurrentFocus();
        if (focus != null) {
            android.view.inputmethod.InputMethodManager imm = getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (nav != null) outState.putInt(STATE_TAB, nav.getSelected());
        outState.putInt(STATE_RANGE, range.ordinal());
    }

    private void refreshAll(boolean animate) {
        refreshHome();
        refreshQuota();
        refreshPlanBanner();
        refreshProfile(animate);
        showOffline(!Net.isOnline(this));
    }

    // ---------------------------------------------------------------- layout

    private void showPage(int index, boolean animate) {
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == index ? View.VISIBLE : View.GONE);
        if (index == TAB_PROFILE) refreshProfile(animate);
        if (animate) {
            // A short fade + rise, so switching tabs feels connected rather than a hard cut.
            View page = pages[index];
            page.setAlpha(0f);
            page.setTranslationY(12 * getResources().getDisplayMetrics().density);
            page.animate().alpha(1f).translationY(0f).setDuration(180).start();
        }
    }

    private void goToTab(int index) {
        nav.select(index, true);
        showPage(index, true);
    }

    /** Keeps content clear of the system bars; hides the nav bar while the keyboard is up. */
    private void applyInsets(View root) {
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            androidx.core.graphics.Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            androidx.core.graphics.Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            showNav(!windowInsets.isVisible(WindowInsetsCompat.Type.ime()));
            return WindowInsetsCompat.CONSUMED;
        });
    }

    /**
     * The keyboard can close while another screen is on top (the paywall, the payment tab), and Android doesn't
     * always send this window fresh insets when it comes back, which left the nav bar hidden. So whenever the
     * window is ours again, ask what the keyboard is actually doing.
     */
    private void recheckNav() {
        View root = findViewById(R.id.root);
        if (root == null || nav == null) return;
        root.post(() -> {
            WindowInsetsCompat now = ViewCompat.getRootWindowInsets(root);
            showNav(now == null || !now.isVisible(WindowInsetsCompat.Type.ime()));
            ViewCompat.requestApplyInsets(root);
        });
    }

    private void showNav(boolean show) {
        if (show == (nav.getVisibility() == View.VISIBLE)) return;
        nav.animate().cancel();
        if (show) {
            nav.setVisibility(View.VISIBLE);
            nav.setAlpha(0f);
            nav.setTranslationY(16 * getResources().getDisplayMetrics().density);
            nav.animate().alpha(1f).translationY(0f).setDuration(200).start();
        } else {
            nav.setVisibility(View.GONE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) recheckNav();
    }

    private void addSteps(LinearLayout container, int... steps) {
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < steps.length; i++) {
            View row = inflater.inflate(R.layout.item_step, container, false);
            ((TextView) row.findViewById(R.id.step_number)).setText(String.valueOf(i + 1));
            ((TextView) row.findViewById(R.id.step_text)).setText(steps[i]);
            if (i == steps.length - 1) row.findViewById(R.id.step_line).setVisibility(View.INVISIBLE);
            container.addView(row, i);
        }
    }

    private void addInfoRows(LinearLayout container, int[] icons, int[] texts) {
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < icons.length; i++) {
            View row = inflater.inflate(R.layout.item_info_row, container, false);
            ((ImageView) row.findViewById(R.id.info_icon)).setImageResource(icons[i]);
            ((TextView) row.findViewById(R.id.info_text)).setText(texts[i]);
            container.addView(row);
        }
    }

    // ---------------------------------------------------------------- connectivity, plan, quota

    private void watchNetwork(boolean on) {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return;
        if (on && netCallback == null) {
            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(@NonNull Network n) {
                    runOnUiThread(() -> showOffline(false));
                }

                @Override public void onLost(@NonNull Network n) {
                    runOnUiThread(() -> showOffline(!Net.isOnline(MainActivity.this)));
                }
            };
            try {
                cm.registerDefaultNetworkCallback(netCallback);
            } catch (RuntimeException e) {
                netCallback = null;  // too many callbacks registered app-wide: the banner just won't be live
            }
        } else if (!on && netCallback != null) {
            try {
                cm.unregisterNetworkCallback(netCallback);
            } catch (RuntimeException ignored) {
                // already gone
            }
            netCallback = null;
        }
    }

    private void showOffline(boolean offline) {
        findViewById(R.id.offline_banner).setVisibility(offline ? View.VISIBLE : View.GONE);
    }

    private void refreshPlanBanner() {
        ApiModels.Entitlement e = Account.entitlement(this);
        TextView banner = findViewById(R.id.plan_banner);
        if (e != null && ApiModels.Entitlement.EXPIRED.equals(e.tier) && e.expiresAt != null) {
            banner.setText(getString(R.string.banner_expired,
                    DateFormat.getMediumDateFormat(this).format(new Date((long) (e.expiresAt * 1000)))));
            banner.setVisibility(View.VISIBLE);
        } else {
            banner.setVisibility(View.GONE);
        }
    }

    /** One line under Check and on the Media tab: what the plan allows right now. */
    private void refreshQuota() {
        String text = quotaLine();
        for (int id : new int[]{R.id.quota_text, R.id.quota_text_media}) {
            TextView t = findViewById(id);
            t.setText(text);
            t.setVisibility(text == null ? View.GONE : View.VISIBLE);
        }
    }

    @Nullable
    private String quotaLine() {
        ApiModels.Entitlement e = Account.entitlement(this);
        if (e == null) return null;
        if (Account.isUnlimited(this)) {
            return getString(ApiModels.Entitlement.TRIAL.equals(e.tier) ? R.string.quota_trial : R.string.quota_unlimited);
        }
        int left = e.checksLeft != null ? e.checksLeft : e.freeLimit;
        if (left <= 0 && e.nextFreeAt != null && e.nextFreeAt * 1000 > System.currentTimeMillis()) {
            return getString(R.string.quota_none, Times.nextFree(this, e.nextFreeAt));
        }
        return getResources().getQuantityString(R.plurals.quota_left, Math.max(left, 0), Math.max(left, 0), e.freeLimit);
    }

    /** True if the free checks are known to be used up: open the paywall instead of sending a doomed request. */
    private boolean outOfChecks() {
        ApiModels.Entitlement e = Account.entitlement(this);
        if (e == null || Account.isUnlimited(this) || e.checksLeft == null || e.checksLeft > 0) return false;
        if (e.nextFreeAt != null && e.nextFreeAt * 1000 <= System.currentTimeMillis()) return false;  // a slot freed up
        startActivity(PlanActivity.intent(this, PlanActivity.REASON_QUOTA)
                .putExtra(PlanActivity.EXTRA_NEXT_FREE_AT, e.nextFreeAt != null ? e.nextFreeAt : 0d));
        return true;
    }

    // ---------------------------------------------------------------- bubble

    private void toggleBubble() {
        if (BubbleService.isRunning()) {
            startService(new Intent(this, BubbleService.class).setAction(BubbleService.ACTION_STOP));
            showBubbleState(false, true);
            return;
        }
        if (!Account.isUnlimited(this)) {
            startActivity(PlanActivity.intent(this, PlanActivity.REASON_BUBBLE));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            // Explain first: the system screen that follows is confusing on its own.
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.why_overlay_title)
                    .setMessage(R.string.why_overlay_body)
                    .setPositiveButton(R.string.btn_open_settings, (d, w) -> startActivity(new Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton(R.string.btn_not_now, null)
                    .show();
            return;
        }
        if (BuildConfig.DEMO_BUBBLE) {  // demo build: no screen-capture consent needed
            ContextCompat.startForegroundService(this, new Intent(this, BubbleService.class));
            Toast.makeText(this, R.string.toast_bubble_started, Toast.LENGTH_LONG).show();
            showBubbleState(true, true);
            moveTaskToBack(true);
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.why_capture_title)
                .setMessage(R.string.why_capture_body)
                .setPositiveButton(R.string.btn_continue, (d, w) -> {
                    MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
                    screenCaptureConsent.launch(mpm.createScreenCaptureIntent());
                })
                .setNegativeButton(R.string.btn_not_now, null)
                .show();
    }

    private void showBubbleState(boolean on, boolean animate) {
        bubbleToggle.setChecked(on, animate);
        bubbleStatus.setText(on ? R.string.bubble_status_on
                : Account.isUnlimited(this) ? R.string.bubble_status_off : R.string.bubble_status_premium);
    }

    // ---------------------------------------------------------------- notifications

    /** Android 13+: ask once, after explaining what the notifications are (weekly summary, plan reminders). */
    private void askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || Notifications.allowed(this)) return;
        if (!UiPrefs.firstNotificationAsk(this)) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.why_notify_title)
                .setMessage(R.string.why_notify_body)
                .setPositiveButton(R.string.btn_allow, (d, w) -> notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS))
                .setNegativeButton(R.string.btn_not_now, null)
                .show();
    }

    // ---------------------------------------------------------------- text tab

    private void refreshHome() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        ApiModels.User u = Account.user(this);
        String first = u != null && u.name != null ? u.name.trim().split("\\s+")[0] : null;
        int greeting = hour < 12 ? R.string.greeting_morning : hour < 17 ? R.string.greeting_afternoon : R.string.greeting_evening;
        ((TextView) findViewById(R.id.greeting)).setText(first != null && !first.isEmpty()
                ? getString(R.string.greeting_name, getString(greeting), first) : getString(greeting));
        CheckRepository.all(this, rows -> {
            if (isFinishing()) return;
            int[] base = UiPrefs.legacyBaseline(this, Account.userId(this));
            int checks = rows.size() + base[0], fakes = base[1];
            for (CheckEntity c : rows) if (c.isRed()) fakes++;
            String line;
            if (checks == 0) {
                line = getString(R.string.home_stats_none);
            } else {
                line = getResources().getQuantityString(R.plurals.home_stats_checks, checks, checks);
                if (fakes > 0) line = getString(R.string.home_stats_join, line,
                        getResources().getQuantityString(R.plurals.home_stats_fakes, fakes, fakes));
            }
            ((TextView) findViewById(R.id.home_stats)).setText(line);
        });
    }

    /** Paste lives inside the empty box; once there's text it gives way to a clear button. */
    private void updateTextBox() {
        boolean empty = claimText.getText().toString().trim().isEmpty();
        findViewById(R.id.btn_paste).setVisibility(empty ? View.VISIBLE : View.GONE);
        findViewById(R.id.btn_clear).setVisibility(empty ? View.GONE : View.VISIBLE);
        // Still tappable when empty: it explains what to do instead of silently doing nothing.
        findViewById(R.id.btn_check_text).setAlpha(empty ? 0.3f : 1f);
    }

    // ---------------------------------------------------------------- checks

    private void pasteFromClipboard() {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        ClipData clip = clipboard != null ? clipboard.getPrimaryClip() : null;
        CharSequence text = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).coerceToText(this) : null;
        if (text == null || text.toString().trim().isEmpty()) {
            Toast.makeText(this, R.string.toast_clipboard_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        claimText.setText(text);
        claimText.setSelection(claimText.length());
    }

    private void checkText() {
        String text = claimText.getText().toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.toast_enter_text, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!Validate.checkableText(text)) {
            Toast.makeText(this, R.string.toast_text_too_short, Toast.LENGTH_LONG).show();
            return;
        }
        if (!Net.isOnline(this)) {
            Toast.makeText(this, R.string.err_offline, Toast.LENGTH_LONG).show();
            return;
        }
        if (outOfChecks()) return;
        // Same entry point as the share sheet, so this exercises exactly the judged code path.
        startActivity(new Intent(Intent.ACTION_SEND)
                .setClass(this, VerdictActivity.class)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text));
    }

    private void pickMedia(ActivityResultContracts.PickVisualMedia.VisualMediaType type) {
        if (!Net.isOnline(this)) {
            Toast.makeText(this, R.string.err_offline, Toast.LENGTH_LONG).show();
            return;
        }
        if (outOfChecks()) return;
        pickMedia.launch(new PickVisualMediaRequest.Builder().setMediaType(type).build());
    }

    private void onMediaPicked(Uri uri) {
        if (uri == null) return;
        String type = getContentResolver().getType(uri);
        startActivity(new Intent(Intent.ACTION_SEND)
                .setClass(this, VerdictActivity.class)
                .setType(type != null ? type : "image/*")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }

    // ---------------------------------------------------------------- profile

    private void refreshProfile(boolean animate) {
        ApiModels.User u = Account.user(this);
        ApiModels.Entitlement e = Account.entitlement(this);
        String name = u != null && u.name != null && !u.name.isEmpty() ? u.name : getString(R.string.profile_no_name);
        ((TextView) findViewById(R.id.profile_name)).setText(name);
        ((TextView) findViewById(R.id.avatar)).setText(name.substring(0, 1).toUpperCase(Locale.getDefault()));
        ((TextView) findViewById(R.id.profile_contact)).setText(u == null ? ""
                : u.phone != null && u.email != null ? u.phone + "\n" + u.email : u.phone != null ? u.phone : u.email);
        renderPlanCard(e);

        CheckRepository.all(this, rows -> {
            if (isFinishing()) return;
            renderInsights(rows, animate);
        });
    }

    private void renderPlanCard(@Nullable ApiModels.Entitlement e) {
        TextView planName = findViewById(R.id.plan_name), planDetail = findViewById(R.id.plan_detail);
        MaterialButton planButton = findViewById(R.id.btn_plan);
        nav.setTabHighlight(TAB_PROFILE, Account.isUnlimited(this) ? R.string.nav_profile_premium : 0);
        String tier = e != null ? e.tier : ApiModels.Entitlement.FREE;
        String until = e != null && e.expiresAt != null
                ? DateFormat.getMediumDateFormat(this).format(new Date((long) (e.expiresAt * 1000))) : "";
        if (Account.isUnlimited(this) && ApiModels.Entitlement.TRIAL.equals(tier)) {
            planName.setText(R.string.plan_name_trial);
            planDetail.setText(getString(R.string.profile_until, until));
            planButton.setText(R.string.profile_btn_upgrade);
        } else if (Account.isUnlimited(this)) {
            planName.setText(R.string.plan_name_premium);
            planDetail.setText(getString(R.string.profile_until, until));
            planButton.setText(R.string.profile_btn_extend);
        } else {
            planName.setText(R.string.plan_name_free);
            String line = quotaLine();
            planDetail.setText(ApiModels.Entitlement.EXPIRED.equals(tier)
                    ? getString(R.string.status_expired_on, until) + (line != null ? "\n" + line : "")
                    : line != null ? line : getString(R.string.plan_free_detail));
            planButton.setText(ApiModels.Entitlement.EXPIRED.equals(tier) ? R.string.profile_btn_renew : R.string.profile_btn_upgrade);
        }
    }

    private void renderInsights(List<CheckEntity> rows, boolean animate) {
        long userId = Account.userId(this);
        int[] base = UiPrefs.legacyBaseline(this, userId);
        boolean any = !rows.isEmpty() || base[0] > 0;
        findViewById(R.id.profile_empty).setVisibility(any ? View.GONE : View.VISIBLE);
        findViewById(R.id.stats_group).setVisibility(any ? View.VISIBLE : View.GONE);
        if (!any) {
            showClearHistory(false);
            return;
        }

        List<StatsAggregator.Item> items = new ArrayList<>(rows.size());
        for (CheckEntity c : rows) items.add(StatsAggregator.Item.of(c));
        ZoneId zone = ZoneId.systemDefault();
        StatsAggregator.Summary s = StatsAggregator.summarize(items, range, zone, Instant.now(), base[0], base[1]);

        // Free plan: this week in full; month and all-time are a Premium view, shown dimmed behind an offer.
        boolean locked = range != StatsAggregator.Range.WEEK && !Account.isUnlimited(this);
        View body = findViewById(R.id.insights_body);
        body.setAlpha(locked ? 0.2f : 1f);
        body.setImportantForAccessibility(locked ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        findViewById(R.id.insights_locked).setVisibility(locked ? View.VISIBLE : View.GONE);

        ((TextView) findViewById(R.id.stat_checks)).setText(String.valueOf(s.total));
        ((TextView) findViewById(R.id.stat_checks_label)).setText(range == StatsAggregator.Range.WEEK
                ? R.string.stat_checks_week : range == StatsAggregator.Range.MONTH ? R.string.stat_checks_month
                : R.string.stat_checks_all);
        setWeight(findViewById(R.id.split_fake), s.fakes);
        setWeight(findViewById(R.id.split_unsure), s.unsure);
        setWeight(findViewById(R.id.split_real), s.real);
        legend(R.id.legend_fake, R.color.verdict_red, s.fakes, R.string.stat_fakes);
        legend(R.id.legend_real, R.color.verdict_green, s.real, R.string.stat_real);
        legend(R.id.legend_unsure, R.color.verdict_neutral, s.unsure, R.string.stat_unsure);
        // GONE, not INVISIBLE: a hidden column still squeezed the others and wrapped its label letter by letter.
        findViewById(R.id.legend_unsure).setVisibility(s.unsure > 0 ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.kind_breakdown)).setText(getString(R.string.kind_breakdown, s.text, s.photo, s.video));

        String[] labels = new String[s.buckets.length];
        int highlight = s.buckets.length - 1;
        Locale loc = getResources().getConfiguration().getLocales().get(0);
        LocalDate today = LocalDate.now(zone);
        int chartTitle;
        if (range == StatsAggregator.Range.WEEK) {
            chartTitle = R.string.chart_week;
            for (int i = 0; i < labels.length; i++) labels[i] = s.bucketStarts[i].getDayOfWeek().getDisplayName(TextStyle.NARROW, loc);
        } else if (range == StatsAggregator.Range.MONTH) {
            chartTitle = R.string.chart_month;
            for (int i = 0; i < labels.length; i++) {
                labels[i] = s.bucketStarts[i].getDayOfMonth() + "–" + s.bucketEnds[i].getDayOfMonth();
                if (!today.isBefore(s.bucketStarts[i]) && !today.isAfter(s.bucketEnds[i])) highlight = i;
            }
        } else {
            chartTitle = R.string.chart_all;
            DateTimeFormatter f = DateTimeFormatter.ofPattern("LLL", loc);
            for (int i = 0; i < labels.length; i++) labels[i] = f.format(s.bucketStarts[i]);
        }
        ((TextView) findViewById(R.id.chart_title)).setText(chartTitle);
        LineChart chart = findViewById(R.id.chart);
        chart.setData(s.buckets, labels, highlight, animate);
        StringBuilder cd = new StringBuilder(getString(chartTitle)).append(". ");
        for (int i = 0; i < labels.length; i++) {
            cd.append(range == StatsAggregator.Range.WEEK
                    ? s.bucketStarts[i].getDayOfWeek().getDisplayName(TextStyle.FULL, loc) : labels[i])
                    .append(": ").append(s.buckets[i]).append(". ");
        }
        chart.setContentDescription(cd.toString());

        renderRecent(rows);
    }

    private void legend(int includeId, int color, int count, int label) {
        View v = findViewById(includeId);
        v.findViewById(R.id.legend_dot).setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this, color)));
        ((TextView) v.findViewById(R.id.legend_count)).setText(String.valueOf(count));
        ((TextView) v.findViewById(R.id.legend_label)).setText(label);
    }

    private void renderRecent(List<CheckEntity> rows) {
        LinearLayout list = findViewById(R.id.recent_list);
        list.removeAllViews();
        findViewById(R.id.recent_empty).setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        showClearHistory(!rows.isEmpty());
        LayoutInflater inflater = LayoutInflater.from(this);
        long now = System.currentTimeMillis();
        for (int i = rows.size() - 1, shown = 0; i >= 0 && shown < RECENT_ROWS; i--, shown++) {
            CheckEntity c = rows.get(i);
            if (shown > 0) inflater.inflate(R.layout.item_divider, list, true);
            View row = inflater.inflate(R.layout.item_recent, list, false);
            ImageView icon = row.findViewById(R.id.recent_icon);
            boolean unsure = CheckEntity.UNSURE.equals(c.verdict);
            icon.setImageResource(c.isRed() ? R.drawable.ic_warning : unsure ? R.drawable.ic_info : R.drawable.ic_check_circle);
            icon.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this,
                    c.isRed() ? R.color.verdict_red : unsure ? R.color.verdict_neutral : R.color.verdict_green)));
            icon.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
            ((TextView) row.findViewById(R.id.recent_title)).setText(getString(R.string.recent_row_fmt,
                    getString(kindLabel(c.kind)), getString(c.isRed() ? R.string.recent_fake
                            : unsure ? R.string.recent_unsure : R.string.recent_real)));
            TextView snippet = row.findViewById(R.id.recent_snippet);
            if (c.snippet != null && !c.snippet.isEmpty()) {
                snippet.setText(c.snippet);
                snippet.setVisibility(View.VISIBLE);
            }
            ((TextView) row.findViewById(R.id.recent_time)).setText(now - c.createdAt < DateUtils.MINUTE_IN_MILLIS
                    ? getString(R.string.recent_just_now)
                    : DateUtils.getRelativeTimeSpanString(c.createdAt, now, DateUtils.MINUTE_IN_MILLIS));
            // Rows imported from old versions have no saved result to show.
            boolean openable = c.titleEn != null || c.titleBn != null;
            row.findViewById(R.id.recent_chevron).setVisibility(openable ? View.VISIBLE : View.GONE);
            if (openable) {
                row.setOnClickListener(SingleClick.of(v -> startActivity(new Intent(this, VerdictActivity.class)
                        .putExtra(VerdictActivity.EXTRA_CHECK_ID, c.id))));
            } else {
                row.setClickable(false);
                row.setBackground(null);
            }
            list.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void showClearHistory(boolean show) {
        findViewById(R.id.btn_clear_history).setVisibility(show ? View.VISIBLE : View.GONE);
        findViewById(R.id.divider_clear_history).setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private static void setWeight(View v, int weight) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        lp.weight = weight;
        v.setLayoutParams(lp);
    }

    private static int kindLabel(String kind) {
        if (CheckEntity.VIDEO.equals(kind)) return R.string.kind_video;
        if (CheckEntity.PHOTO.equals(kind)) return R.string.kind_photo;
        return R.string.kind_text;
    }

    private void shareApp() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, getString(R.string.share_app_message));
        startActivity(Intent.createChooser(send, getString(R.string.btn_share_app)));
    }

    // ---------------------------------------------------------------- account actions

    private void confirmClearHistory() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_history_title)
                .setMessage(R.string.clear_history_body)
                .setPositiveButton(R.string.btn_clear_history, (d, w) ->
                        CheckRepository.clear(this, Account.userId(this), () -> refreshAll(false)))
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void confirmLogout() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.logout_title)
                .setMessage(R.string.logout_body)
                .setPositiveButton(R.string.btn_logout, (d, w) -> {
                    if (BubbleService.isRunning()) {
                        startService(new Intent(this, BubbleService.class).setAction(BubbleService.ACTION_STOP));
                    }
                    Account.signOut(this);
                    startActivity(WelcomeActivity.restart(this, R.string.toast_logged_out));
                    finish();
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    /** Google Play requires in-app deletion. Confirmed twice: a dialog, then a fresh code. */
    private void confirmDeleteAccount() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_title)
                .setMessage(R.string.delete_body)
                .setPositiveButton(R.string.btn_delete_continue, (d, w) -> startDelete())
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void startDelete() {
        if (!Net.isOnline(this)) {
            Toast.makeText(this, R.string.err_offline, Toast.LENGTH_LONG).show();
            return;
        }
        ApiClient.get(this).deleteStart().enqueue(new Callback<ApiModels.CodeSent>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.CodeSent> call, @NonNull Response<ApiModels.CodeSent> response) {
                if (isFinishing()) return;
                if (response.isSuccessful() && response.body() != null) {
                    startActivity(OtpActivity.forDelete(MainActivity.this, response.body()));
                } else {
                    Toast.makeText(MainActivity.this, ApiError.from(response).message(MainActivity.this), Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.CodeSent> call, @NonNull Throwable t) {
                if (isFinishing()) return;
                Toast.makeText(MainActivity.this, ApiError.from(t).message(MainActivity.this), Toast.LENGTH_LONG).show();
            }
        });
    }
}
