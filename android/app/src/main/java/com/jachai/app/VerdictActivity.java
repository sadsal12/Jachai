package com.jachai.app;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.text.format.DateFormat;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.SystemBarStyle;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.jachai.app.ui.Times;
import com.jachai.app.account.Account;
import com.jachai.app.account.PlanActivity;
import com.jachai.app.account.Validate;
import com.jachai.app.account.WelcomeActivity;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiError;
import com.jachai.app.api.ApiModels;
import com.jachai.app.api.ApiService;
import com.jachai.app.data.CheckEntity;
import com.jachai.app.data.CheckRepository;
import com.jachai.app.share.SharedContent;
import com.jachai.app.share.UriFiles;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Share sheet → upload → poll /result every 1.5 s → red/green verdict hero with plain-language certainty and advice.
 * States: loading, result, error (incl. "free checks used up" and "signed out"). Never crashes on bad input.
 *
 * Also reopens a saved check from history (EXTRA_CHECK_ID), offline, without counting it again.
 */
public class VerdictActivity extends BaseActivity {
    public static final String EXTRA_CHECK_ID = "check_id";
    private static final String STATE_JOB = "job", STATE_KEY = "idem_key", STATE_SAVED = "saved_id";
    private static final long POLL_INTERVAL_MS = 1500;
    /** Counted from when the upload finished, so a slow video upload doesn't eat the waiting time. */
    private static final long MAX_WAIT_MS = 25_000;
    private static final long TIP_INTERVAL_MS = 2200;
    private static final long MAX_UPLOAD_BYTES = 50L * 1024 * 1024;
    // CONFIRM/REJECT are distinct "success"/"warning" patterns on Android 11+; older phones get a plain buzz.
    private static final int HAPTIC_CONFIRM = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY;
    private static final int HAPTIC_REJECT = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            ? HapticFeedbackConstants.REJECT : HapticFeedbackConstants.LONG_PRESS;
    // Two firm pulses for "fake": felt even when the phone's touch feedback is turned off.
    private static final long[] FAKE_BUZZ = {0, 350, 180, 350};
    private static final int VERY_SURE = 85, FAIRLY_SURE = 65;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private ApiService api;
    private Call<?> inFlight;
    private String jobId;
    /** One key per check: a retry of the same check (or a lost response) is never charged twice. */
    private String idempotencyKey;
    private long savedCheckId;
    private long startedAt;
    private File tempFile;
    private int tipIndex;
    @Nullable private String checkedText;

    private View root, loadingGroup, resultGroup, hero, certaintyCard, adviceCard, buttonBar, loadingIcon;
    private TextView loadingTip, titleBn, titleEn, explanationBn, explanationEn, confidenceLabel, detail;
    private TextView certaintyWord, advice;
    private ImageView icon, adviceIcon;
    private ProgressBar confidenceBar;
    private MaterialButton retryButton, shareButton, readAloudButton;
    private ObjectAnimator loadingPulse;
    private Runnable retryAction;

    private TextToSpeech tts;
    private Locale ttsLocale;
    private String spokenText;
    private boolean autoSpeak;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this, SystemBarStyle.dark(Color.TRANSPARENT),
                SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT));
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_verdict);

        root = findViewById(R.id.root);
        loadingGroup = findViewById(R.id.loading_group);
        resultGroup = findViewById(R.id.result_group);
        loadingTip = findViewById(R.id.loading_tip);
        loadingIcon = findViewById(R.id.loading_icon);
        hero = findViewById(R.id.hero);
        icon = findViewById(R.id.verdict_icon);
        titleBn = findViewById(R.id.verdict_title_bn);
        titleEn = findViewById(R.id.verdict_title_en);
        certaintyCard = findViewById(R.id.certainty_card);
        certaintyWord = findViewById(R.id.certainty_word);
        adviceCard = findViewById(R.id.advice_card);
        adviceIcon = findViewById(R.id.advice_icon);
        advice = findViewById(R.id.advice);
        explanationBn = findViewById(R.id.explanation_bn);
        explanationEn = findViewById(R.id.explanation_en);
        confidenceBar = findViewById(R.id.confidence_bar);
        confidenceLabel = findViewById(R.id.confidence_label);
        detail = findViewById(R.id.detail);
        buttonBar = findViewById(R.id.button_bar);
        retryButton = findViewById(R.id.btn_retry);
        shareButton = findViewById(R.id.btn_share);
        readAloudButton = findViewById(R.id.btn_read_aloud);
        applyInsets();

        findViewById(R.id.btn_done).setOnClickListener(v -> finish());
        retryButton.setOnClickListener(v -> {
            if (retryAction != null) retryAction.run();
        });
        shareButton.setOnClickListener(v -> shareResult());
        readAloudButton.setOnClickListener(v -> speak());

        api = ApiClient.get(this);
        long reopen = getIntent().getLongExtra(EXTRA_CHECK_ID, 0);
        if (savedInstanceState != null) {
            jobId = savedInstanceState.getString(STATE_JOB);
            idempotencyKey = savedInstanceState.getString(STATE_KEY);
            savedCheckId = savedInstanceState.getLong(STATE_SAVED);
        }
        if (idempotencyKey == null) idempotencyKey = UUID.randomUUID().toString();

        if (reopen > 0 || savedCheckId > 0) {
            showSaved(reopen > 0 ? reopen : savedCheckId);
        } else if (!Account.isSignedIn(this)) {
            showSignedOut();
        } else if (jobId != null) {
            // The app was closed while waiting: pick the same job up again instead of sending it twice.
            showLoading();
            startedAt = SystemClock.elapsedRealtime();
            poll();
        } else {
            start(getIntent());
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_JOB, jobId);
        outState.putString(STATE_KEY, idempotencyKey);
        outState.putLong(STATE_SAVED, savedCheckId);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (inFlight != null) inFlight.cancel();
        if (loadingPulse != null) loadingPulse.cancel();
        if (tts != null) tts.shutdown();
        io.shutdownNow();
        deleteTempFile();
    }

    // ---------------------------------------------------------------- flow

    private void start(Intent intent) {
        showLoading();
        jobId = null;
        SharedContent content = SharedContent.from(this, intent);
        if (content == null) {
            showError(R.string.error_nothing_shared);
            return;
        }
        if (content.isText() && !Validate.checkableText(content.text)) {
            showError(R.string.error_bad_input);
            return;
        }
        if (!content.isText() && !content.isSupportedMedia()) {
            showError(R.string.error_unsupported);
            return;
        }
        if (!Net.isOnline(this)) {
            showError(R.string.error_no_internet);
            return;
        }
        if (content.isText()) {
            checkedText = content.text;
            submitText(content.text);
        } else {
            if (content.hadMultiple) Toast.makeText(this, R.string.toast_first_item_only, Toast.LENGTH_SHORT).show();
            submitMedia(content);
        }
    }

    private void submitText(String text) {
        Call<ApiModels.JobCreated> call = api.verifyText(new ApiModels.TextRequest(text), idempotencyKey);
        inFlight = call;
        call.enqueue(jobCallback);
    }

    private void submitMedia(SharedContent content) {
        io.execute(() -> {
            try {
                deleteTempFile();
                tempFile = UriFiles.copyToCache(this, content.uri, content.mimeType, MAX_UPLOAD_BYTES);
                String fallbackName = content.isVideo() ? "shared.mp4" : "shared.jpg";
                String name = UriFiles.displayName(this, content.uri, fallbackName);
                RequestBody body = RequestBody.create(tempFile, MediaType.parse(content.mimeType));
                MultipartBody.Part part = MultipartBody.Part.createFormData("file", name, body);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Call<ApiModels.JobCreated> call = api.verifyMedia(part, idempotencyKey);
                    inFlight = call;
                    call.enqueue(jobCallback);
                });
            } catch (UriFiles.TooLargeException e) {
                runOnUiThread(() -> showError(R.string.error_too_large));
            } catch (IOException | SecurityException e) {
                runOnUiThread(() -> showError(R.string.error_cannot_read));
            }
        });
    }

    private final Callback<ApiModels.JobCreated> jobCallback = new Callback<ApiModels.JobCreated>() {
        @Override
        public void onResponse(@NonNull Call<ApiModels.JobCreated> call, @NonNull Response<ApiModels.JobCreated> response) {
            if (isFinishing()) return;
            ApiModels.JobCreated job = response.body();
            if (!response.isSuccessful() || job == null || job.jobId == null) {
                showApiError(ApiError.from(response));
                return;
            }
            jobId = job.jobId;
            Account.noteCheckUsed(VerdictActivity.this);
            startedAt = SystemClock.elapsedRealtime();  // the upload is done: start the waiting clock now
            handler.postDelayed(VerdictActivity.this::poll, job.pollAfterMs > 0 ? job.pollAfterMs : POLL_INTERVAL_MS);
        }

        @Override
        public void onFailure(@NonNull Call<ApiModels.JobCreated> call, @NonNull Throwable t) {
            if (!call.isCanceled() && !isFinishing()) showError(ApiError.from(t).verdictMessage());
        }
    };

    private void poll() {
        Call<ApiModels.Result> call = api.result(jobId);
        inFlight = call;
        call.enqueue(new Callback<ApiModels.Result>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.Result> call, @NonNull Response<ApiModels.Result> response) {
                if (isFinishing()) return;
                ApiModels.Result result = response.body();
                if (!response.isSuccessful() || result == null) {
                    showApiError(ApiError.from(response));
                } else if (result.isFinished() && result.isError()) {
                    showError(R.string.error_server);  // the job ended without a verdict: don't wait for nothing
                } else if (result.isFinished()) {
                    showResult(result, true);
                } else {
                    pollAgainOrGiveUp();
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.Result> call, @NonNull Throwable t) {
                if (call.isCanceled() || isFinishing()) return;
                pollAgainOrGiveUp();  // a dropped poll on flaky Wi-Fi shouldn't kill the check
            }
        });
    }

    private void pollAgainOrGiveUp() {
        if (SystemClock.elapsedRealtime() - startedAt > MAX_WAIT_MS) {
            showError(R.string.error_timeout);
        } else {
            handler.postDelayed(this::poll, POLL_INTERVAL_MS);
        }
    }

    private void showSaved(long id) {
        showLoading();
        CheckRepository.byId(this, id, c -> {
            if (isFinishing()) return;
            if (c == null) {
                showError(R.string.error_saved_missing);
                retryButton.setVisibility(View.GONE);
                return;
            }
            savedCheckId = c.id;
            ApiModels.Result r = new ApiModels.Result();
            r.status = "done";
            r.kind = c.kind;
            r.verdict = CheckEntity.RED.equals(c.verdict) ? "red" : "green";
            r.engine = CheckEntity.UNSURE.equals(c.verdict) ? "fallback" : c.engine;
            r.confidence = c.confidence;
            r.title = bilingual(c.titleEn, c.titleBn);
            r.explanation = bilingual(c.explanationEn, c.explanationBn);
            if (c.matchedClaimEn != null || c.matchedClaimBn != null) {
                r.matchedClaim = new ApiModels.MatchedClaim();
                r.matchedClaim.claimEn = c.matchedClaimEn;
                r.matchedClaim.claimBn = c.matchedClaimBn;
            }
            checkedText = c.snippet;
            showResult(r, false);
            String when = DateFormat.getMediumDateFormat(this).format(new Date(c.createdAt)) + ", "
                    + DateFormat.getTimeFormat(this).format(new Date(c.createdAt));
            String prior = detail.getVisibility() == View.VISIBLE ? detail.getText() + "\n\n" : "";
            detail.setText(prior + getString(R.string.saved_on, when));
            detail.setVisibility(View.VISIBLE);
        });
    }

    @Nullable
    private static ApiModels.Bilingual bilingual(@Nullable String en, @Nullable String bn) {
        if (en == null && bn == null) return null;
        ApiModels.Bilingual b = new ApiModels.Bilingual();
        b.en = en != null ? en : "";
        b.bn = bn != null ? bn : "";
        return b;
    }

    // ---------------------------------------------------------------- UI states

    /** The hero runs under the status bar; loading and the button bar stay clear of the system bars. */
    private void applyInsets() {
        final int heroTop = hero.getPaddingTop(), barBottom = buttonBar.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            androidx.core.graphics.Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            loadingGroup.setPadding(loadingGroup.getPaddingLeft(), bars.top, loadingGroup.getPaddingRight(), bars.bottom);
            hero.setPadding(hero.getPaddingLeft(), heroTop + bars.top, hero.getPaddingRight(), hero.getPaddingBottom());
            buttonBar.setPadding(buttonBar.getPaddingLeft(), buttonBar.getPaddingTop(),
                    buttonBar.getPaddingRight(), barBottom + bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private void showLoading() {
        handler.removeCallbacksAndMessages(null);
        setBackground(R.color.verdict_loading);
        loadingGroup.setVisibility(View.VISIBLE);
        resultGroup.setVisibility(View.GONE);
        if (loadingPulse == null) {
            loadingPulse = ObjectAnimator.ofPropertyValuesHolder(loadingIcon,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.08f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.08f)).setDuration(700);
            loadingPulse.setRepeatMode(ValueAnimator.REVERSE);
            loadingPulse.setRepeatCount(ValueAnimator.INFINITE);
        }
        if (animationsOn()) loadingPulse.start();
        tipIndex = 0;
        rotateTip();
    }

    private void rotateTip() {
        String[] tips = getResources().getStringArray(R.array.loading_tips);
        loadingTip.setText(tips[tipIndex++ % tips.length]);
        handler.postDelayed(this::rotateTip, TIP_INTERVAL_MS);
    }

    /** {@code fresh}: a new check just finished (count it, buzz, read aloud); false when reopening history. */
    private void showResult(ApiModels.Result r, boolean fresh) {
        handler.removeCallbacksAndMessages(null);
        deleteTempFile();
        boolean red = r.isRed();
        // The backend's last-resort answer is a cautious green; show it as "unsure" rather than "real".
        boolean unsure = CheckEntity.UNSURE.equals(CheckRepository.verdictOf(r));
        int verdictColor = red ? R.color.verdict_red : unsure ? R.color.verdict_neutral : R.color.verdict_green;
        setHero(verdictColor);
        icon.setImageResource(red ? R.drawable.ic_verdict_fake : unsure ? R.drawable.ic_verdict_error : R.drawable.ic_verdict_real);
        icon.setContentDescription(getString(red ? R.string.cd_verdict_fake : unsure ? R.string.cd_verdict_unsure
                : R.string.cd_verdict_real));

        titleBn.setText(r.title != null ? r.title.bn : getString(red ? R.string.fallback_red_bn : R.string.fallback_green_bn));
        titleEn.setText(r.title != null ? r.title.en : getString(red ? R.string.fallback_red_en : R.string.fallback_green_en));
        explanationBn.setText(r.explanation != null ? r.explanation.bn : "");
        explanationEn.setText(r.explanation != null ? r.explanation.en : "");

        // Words first ("Very sure"), the number second: easier to grasp than a bare percentage.
        int pct = r.confidence != null ? (int) Math.round(r.confidence * 100) : 0;
        certaintyWord.setText(pct >= VERY_SURE ? R.string.certainty_high
                : pct >= FAIRLY_SURE ? R.string.certainty_mid : R.string.certainty_low);
        confidenceLabel.setText(getString(R.string.confidence_fmt, pct));
        confidenceBar.setProgressTintList(ColorStateList.valueOf(ContextCompat.getColor(this, verdictColor)));
        if (animationsOn()) {
            ObjectAnimator.ofInt(confidenceBar, "progress", 0, pct).setDuration(700).start();
        } else {
            confidenceBar.setProgress(pct);
        }
        certaintyCard.setVisibility(View.VISIBLE);

        int adviceRes = red ? R.string.advice_red : unsure ? R.string.advice_unsure : R.string.advice_green;
        advice.setText(adviceRes);
        adviceIcon.setImageResource(red ? R.drawable.ic_warning : unsure ? R.drawable.ic_info : R.drawable.ic_check_circle);
        adviceIcon.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(this,
                red ? R.color.status_bad : unsure ? R.color.text_muted : R.color.status_ok)));
        adviceCard.setVisibility(View.VISIBLE);

        if (animationsOn()) {
            icon.setScaleX(0.3f);
            icon.setScaleY(0.3f);
            icon.animate().scaleX(1f).scaleY(1f).setDuration(450).setInterpolator(new OvershootInterpolator(2f)).start();
        }
        if (fresh) {
            if (red && UiPrefs.vibrateOnFake(this)) {
                buzz();
            } else if (!red) {
                root.performHapticFeedback(HAPTIC_CONFIRM);
            }
            CheckRepository.record(this, r, checkedText, id -> savedCheckId = id);
            Account.refresh(this, null);  // bring the free-checks count back in line with the server
        }

        if (r.matchedClaim != null) {
            detail.setText(getString(R.string.matched_claim_fmt, nz(r.matchedClaim.claimBn), nz(r.matchedClaim.claimEn)));
            detail.setVisibility(View.VISIBLE);
        } else {
            detail.setVisibility(View.GONE);
        }
        retryButton.setVisibility(View.GONE);
        shareButton.setVisibility(r.title != null ? View.VISIBLE : View.GONE);
        showResultGroup();
        prepareSpeech(r, adviceRes, fresh && UiPrefs.readAloud(this));
    }

    @SuppressWarnings("deprecation")
    private void buzz() {
        Vibrator vibrator = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? getSystemService(VibratorManager.class).getDefaultVibrator()
                : (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (vibrator == null || !vibrator.hasVibrator()) {
            root.performHapticFeedback(HAPTIC_REJECT);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(FAKE_BUZZ, -1));
        } else {
            vibrator.vibrate(FAKE_BUZZ, -1);
        }
    }

    private void showError(@StringRes int message) {
        showErrorState(R.string.error_title_bn, R.string.error_title_en, getString(message),
                R.string.btn_retry, R.drawable.ic_refresh, () -> start(getIntent()));
    }

    private void showApiError(ApiError e) {
        if (e.is("quota")) {
            Double next = e.nextFreeAt;
            String when = next != null ? Times.nextFree(this, next) : "";
            String body = next != null ? getString(R.string.error_quota_at, when, when) : getString(R.string.error_quota);
            showErrorState(R.string.quota_title_bn, R.string.quota_title_en, body, R.string.btn_go_premium_both,
                    R.drawable.ic_shield_check, () -> {
                        startActivity(PlanActivity.intent(this, PlanActivity.REASON_QUOTA)
                                .putExtra(PlanActivity.EXTRA_NEXT_FREE_AT, next != null ? next : 0d));
                        finish();
                    });
            Account.refresh(this, null);
        } else if (e.is("session_expired") || e.is("login_required")) {
            showSignedOut();
        } else {
            showError(e.verdictMessage());
        }
    }

    private void showSignedOut() {
        showErrorState(R.string.error_title_bn, R.string.error_title_en, getString(R.string.error_signed_out),
                R.string.btn_sign_in_both, R.drawable.ic_person, () -> {
                    startActivity(WelcomeActivity.restart(this, 0));
                    finish();
                });
    }

    /** {@code message}: "Bangla line\nEnglish line". The action button does what this error needs. */
    private void showErrorState(@StringRes int titleBnRes, @StringRes int titleEnRes, String message,
                                @StringRes int actionText, int actionIcon, Runnable action) {
        handler.removeCallbacksAndMessages(null);
        setHero(R.color.verdict_neutral);
        icon.setImageResource(R.drawable.ic_verdict_error);
        icon.setContentDescription(getString(R.string.cd_verdict_error));
        titleBn.setText(titleBnRes);
        titleEn.setText(titleEnRes);
        String[] both = message.split("\n", 2);
        explanationBn.setText(both[0]);
        explanationEn.setText(both.length > 1 ? both[1] : "");
        certaintyCard.setVisibility(View.GONE);
        adviceCard.setVisibility(View.GONE);
        detail.setVisibility(View.GONE);
        retryAction = action;
        retryButton.setText(actionText);
        retryButton.setIconResource(actionIcon);
        retryButton.setVisibility(View.VISIBLE);
        shareButton.setVisibility(View.GONE);
        readAloudButton.setVisibility(View.GONE);
        showResultGroup();
    }

    private void showResultGroup() {
        if (loadingPulse != null) loadingPulse.cancel();
        loadingGroup.setVisibility(View.GONE);
        resultGroup.setVisibility(View.VISIBLE);
        if (animationsOn()) {
            resultGroup.setAlpha(0f);
            resultGroup.animate().alpha(1f).setDuration(250).start();
        }
    }

    private void setBackground(int colorRes) {
        root.setBackgroundColor(ContextCompat.getColor(this, colorRes));
    }

    private void setHero(@ColorRes int colorRes) {
        int color = ContextCompat.getColor(this, colorRes);
        hero.setBackgroundTintList(ColorStateList.valueOf(color));
        root.setBackgroundColor(color);  // fills behind the status bar during the fade-in
    }

    /** Respects "Remove animations" in the phone's accessibility settings. */
    private boolean animationsOn() {
        return Settings.Global.getFloat(getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f;
    }

    // ---------------------------------------------------------------- read aloud

    /** Speaks the title, the advice and the explanation in the app's language, if the phone has that voice. */
    private void prepareSpeech(ApiModels.Result r, @StringRes int adviceRes, boolean speakNow) {
        boolean bangla = isBangla();
        String[] adviceBoth = getString(adviceRes).split("\n", 2);
        String title = r.title != null ? (bangla ? r.title.bn : r.title.en) : "";
        String why = r.explanation != null ? (bangla ? r.explanation.bn : r.explanation.en) : "";
        String adv = bangla || adviceBoth.length < 2 ? adviceBoth[0] : adviceBoth[1];
        spokenText = title + ". " + adv + " " + why;
        autoSpeak = speakNow;
        if (tts != null) {
            onTtsReady();
            return;
        }
        tts = new TextToSpeech(getApplicationContext(), status -> runOnUiThread(() -> {
            if (status != TextToSpeech.SUCCESS || isFinishing()) return;
            onTtsReady();
        }));
    }

    private void onTtsReady() {
        Locale want = isBangla() ? new Locale("bn", "BD") : Locale.ENGLISH;
        ttsLocale = tts.isLanguageAvailable(want) >= TextToSpeech.LANG_AVAILABLE ? want
                : tts.isLanguageAvailable(new Locale("bn")) >= TextToSpeech.LANG_AVAILABLE && isBangla() ? new Locale("bn")
                : null;
        readAloudButton.setVisibility(ttsLocale != null ? View.VISIBLE : View.GONE);
        if (ttsLocale != null && autoSpeak) speak();
        autoSpeak = false;
    }

    private void speak() {
        if (tts == null || ttsLocale == null || spokenText == null) return;
        if (tts.isSpeaking()) {
            tts.stop();
            return;
        }
        tts.setLanguage(ttsLocale);
        tts.setSpeechRate(0.9f);  // a little slower than default: easier to follow
        tts.speak(spokenText, TextToSpeech.QUEUE_FLUSH, null, "verdict");
    }

    private boolean isBangla() {
        androidx.core.os.LocaleListCompat app = AppCompatDelegate.getApplicationLocales();
        String lang = app.isEmpty() ? Locale.getDefault().getLanguage() : app.get(0).getLanguage();
        return "bn".equals(lang);
    }

    // ---------------------------------------------------------------- share

    /**
     * Lets the user reply to the rumour in the chat it came from: a picture of the verdict (what people actually
     * look at in a family group) plus the text, for apps that only take text.
     */
    private void shareResult() {
        String text = titleBn.getText() + " · " + titleEn.getText() + "\n\n"
                + explanationBn.getText() + "\n\n" + explanationEn.getText() + "\n\n" + getString(R.string.share_result_footer);
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
        Uri card = verdictCard();
        if (card != null) {
            send.setType("image/png").putExtra(Intent.EXTRA_STREAM, card).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri("", card));
        }
        Intent chooser = Intent.createChooser(send, getString(R.string.share_result_chooser));
        // Don't offer "Check with Jachai" as a place to share our own verdict.
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{new ComponentName(this, VerdictActivity.class)});
        startActivity(chooser);
    }

    /** The coloured verdict block with a "Checked with Jachai" strip under it, saved as a PNG. Null on failure. */
    @Nullable
    private Uri verdictCard() {
        int w = hero.getWidth(), h = hero.getHeight();
        if (w == 0 || h == 0) return null;
        float density = getResources().getDisplayMetrics().density;
        int strip = Math.round(56 * density);
        try {
            Bitmap bmp = Bitmap.createBitmap(w, h + strip, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(ContextCompat.getColor(this, R.color.verdict_loading));
            hero.draw(canvas);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.WHITE);
            p.setTextSize(18 * density);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(getString(R.string.share_card_footer), w / 2f, h + strip / 2f + 6 * density, p);

            File dir = new File(getCacheDir(), "cards");
            if (!dir.exists() && !dir.mkdirs()) return null;
            File file = new File(dir, "jachai_verdict.png");
            try (FileOutputStream out = new FileOutputStream(file)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally {
                bmp.recycle();
            }
            return FileProvider.getUriForFile(this, getPackageName() + ".files", file);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;  // fall back to text-only sharing
        }
    }

    private static String nz(@Nullable String s) {
        return s != null ? s : "";
    }

    private void deleteTempFile() {
        File f = tempFile;
        tempFile = null;
        //noinspection ResultOfMethodCallIgnored
        if (f != null) f.delete();
    }
}
