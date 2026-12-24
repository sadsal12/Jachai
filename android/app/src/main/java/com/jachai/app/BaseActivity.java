package com.jachai.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.os.ConfigurationCompat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Applies the in-app text size (Small / Medium / Large) on top of the phone's own font size, and swaps screens
 * smoothly when the language or light/dark theme changes.
 *
 * Android normally rebuilds a screen for such a change by destroying its window first, which flashes black for
 * as long as the new screen takes to build. Screens that list uiMode|locale|layoutDirection in the manifest's
 * configChanges get the change here instead: a fresh copy of the screen opens on top and fades in, the old one
 * stays visible until then, and whatever the user had on screen (tab, scroll, typed text) carries over.
 */
public abstract class BaseActivity extends AppCompatActivity {
    private static final float MAX_FONT_SCALE = 2f;
    private static final String EXTRA_RESTORE = "com.jachai.app.RESTORE_STATE";

    /** Every screen alive in the app, so the visible one can get the ones behind it rebuilt too. */
    private static final Set<BaseActivity> LIVE = new LinkedHashSet<>();

    private float appliedScale;
    private int appliedNight;
    private String appliedLocales;
    @Nullable private Bundle carried;
    private boolean visible;
    private boolean shown;  // resumed at least once: before that, a config change is only AppCompat catching up
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable rebuildHidden = this::recreate;
    private boolean rebuildPending;

    @Override
    protected void attachBaseContext(Context base) {
        appliedScale = UiPrefs.fontScale(base);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.fontScale = Math.min(config.fontScale * appliedScale, MAX_FONT_SCALE);
        super.attachBaseContext(base.createConfigurationContext(config));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState == null) carried = getIntent().getBundleExtra(EXTRA_RESTORE);
        getIntent().removeExtra(EXTRA_RESTORE);
        super.onCreate(savedInstanceState != null ? savedInstanceState : carried);
        Configuration c = getResources().getConfiguration();
        appliedNight = c.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        appliedLocales = ConfigurationCompat.getLocales(c).toLanguageTags();
        LIVE.add(this);
    }

    /** The saved state to restore from: Android's own, or the one carried over by {@link #restartSmoothly()}. */
    @Nullable
    protected Bundle restoredState(@Nullable Bundle savedInstanceState) {
        return savedInstanceState != null ? savedInstanceState : carried;
    }

    @Override
    protected void onPostCreate(@Nullable Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        // Android restores views only from its own saved state; do the same for the carried one.
        if (savedInstanceState == null && carried != null) onRestoreInstanceState(carried);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        int night = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        String locales = ConfigurationCompat.getLocales(newConfig).toLanguageTags();
        if (night == appliedNight && locales.equals(appliedLocales)) return;
        appliedNight = night;
        appliedLocales = locales;
        if (!shown) return;  // still starting up: the screen was already built with the new settings
        if (visible) {
            // Let the tap that caused this finish first (a toggle group unchecks the old button after the
            // listener runs), so the state carried over is the settled one.
            handler.post(this::restartSmoothly);
        } else {
            rebuildWhileHidden();
        }
    }

    /** Out of sight (e.g. under Settings): rebuild a moment later, so the visible screen goes first. */
    private void rebuildWhileHidden() {
        if (rebuildPending || isFinishing()) return;
        rebuildPending = true;
        handler.postDelayed(rebuildHidden, 800);
    }

    /** Opens a fresh copy of this screen that fades in over this one, carrying its state, then closes this one. */
    protected void restartSmoothly() {
        if (isFinishing()) return;
        // Screens under this one (e.g. Main under Settings) are reopened too. Android would otherwise rebuild
        // them in the old language, or in front of the user (black flash) when they come back. Reopened ones
        // below the top are only built when the user goes back to them, already in the new language.
        List<BaseActivity> below = new ArrayList<>();
        boolean allHandled = true;
        for (BaseActivity other : LIVE) {
            if (other == this || other.isFinishing() || other.getTaskId() != getTaskId()) continue;
            below.add(other);
            allHandled &= other.handlesChanges();
        }
        if (!allHandled) {  // a screen Android rebuilds itself is in the stack: leave the order alone
            for (BaseActivity other : below) other.rebuildWhileHidden();
            below.clear();
        }
        List<Intent> stack = new ArrayList<>();
        for (BaseActivity other : below) stack.add(other.againIntent());
        stack.add(againIntent());
        startActivities(stack.toArray(new Intent[0]));
        fade(Activity.OVERRIDE_TRANSITION_OPEN);
        for (BaseActivity other : below) other.finish();
        finish();
        fade(Activity.OVERRIDE_TRANSITION_CLOSE);
    }

    /** This screen's own intent, carrying what is on screen now. */
    private Intent againIntent() {
        Bundle state = new Bundle();
        onSaveInstanceState(state);
        return new Intent(getIntent())
                .setFlags(0)  // a launcher intent's NEW_TASK would just bring this task forward
                .putExtra(EXTRA_RESTORE, state);
    }

    /** Lists locale and uiMode in the manifest's configChanges, i.e. takes part in the smooth swap. */
    private boolean handlesChanges() {
        try {
            int changes = getPackageManager().getActivityInfo(getComponentName(), 0).configChanges;
            return (changes & ActivityInfo.CONFIG_LOCALE) != 0 && (changes & ActivityInfo.CONFIG_UI_MODE) != 0;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private void fade(int type) {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(type, R.anim.screen_fade_in, R.anim.screen_hold);
        } else {
            overridePendingTransition(R.anim.screen_fade_in, R.anim.screen_hold);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        if (rebuildPending) {  // came back before the delayed rebuild ran
            handler.removeCallbacks(rebuildHidden);
            rebuildPending = false;
            handler.post(this::restartSmoothly);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(rebuildHidden);
        LIVE.remove(this);
        super.onDestroy();
    }

    @Override
    protected void onStop() {
        visible = false;
        super.onStop();
    }

    /** Screens left in the back stack pick up a text size changed in Settings when they come back. */
    @Override
    protected void onResume() {
        super.onResume();
        shown = true;
        if (UiPrefs.fontScale(this) != appliedScale) recreate();
    }
}
