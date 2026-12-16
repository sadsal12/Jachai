package com.jachai.app.account;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.jachai.app.api.ApiClient;
import com.jachai.app.api.ApiError;
import com.jachai.app.api.ApiModels;
import com.jachai.app.notify.Reminders;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * The signed-in account on this phone: the session token, and the last known profile and plan from GET /me.
 *
 * The cached plan lets the app work offline and show "3 of 5 free checks left" instantly; the server stays the
 * judge (it answers 402 when the free checks are used up). Kept in its own prefs file, excluded from backups,
 * so a restored phone never carries someone else's session.
 */
public final class Account {
    private static final String PREFS = "jachai_session";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_ME = "me";
    private static final String KEY_FETCHED = "fetched_at";
    private static final Gson GSON = new Gson();

    public interface Listener {
        void onResult(@Nullable ApiModels.Me me, @Nullable ApiError error);
    }

    private Account() {}

    // ---------------------------------------------------------------- session

    public static boolean isSignedIn(Context c) {
        return token(c) != null;
    }

    @Nullable
    public static String token(Context c) {
        return prefs(c).getString(KEY_TOKEN, null);
    }

    /** ANDROID_ID: stable per app signing key + phone + user. The server uses it to allow one free trial per phone. */
    @SuppressLint("HardwareIds")
    public static String deviceId(Context c) {
        String id = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        return id != null ? id : "unknown";
    }

    public static void signedIn(Context c, ApiModels.Session session) {
        ApiModels.Me me = new ApiModels.Me();
        me.user = session.user;
        prefs(c).edit().putString(KEY_TOKEN, session.token).putString(KEY_ME, GSON.toJson(me)).remove(KEY_FETCHED).apply();
    }

    /** Forgets the session on this phone (history stays, hidden until the same account signs in again). */
    public static void clear(Context c) {
        prefs(c).edit().clear().apply();
        Reminders.cancelPlanReminders(c);
    }

    /** Signs out: tells the server to revoke the token (best effort), then forgets it locally right away. */
    public static void signOut(Context c) {
        String token = token(c);
        if (token == null) {
            clear(c);
            return;
        }
        ApiClient.get(c).logout("Bearer " + token).enqueue(new Callback<ApiModels.Status>() {
            @Override public void onResponse(@NonNull Call<ApiModels.Status> call, @NonNull Response<ApiModels.Status> r) {}
            @Override public void onFailure(@NonNull Call<ApiModels.Status> call, @NonNull Throwable t) {}
        });
        clear(c);
    }

    // ---------------------------------------------------------------- profile + plan

    @Nullable
    public static ApiModels.Me cached(Context c) {
        String raw = prefs(c).getString(KEY_ME, null);
        if (raw == null) return null;
        try {
            return GSON.fromJson(raw, ApiModels.Me.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Nullable
    public static ApiModels.User user(Context c) {
        ApiModels.Me me = cached(c);
        return me != null ? me.user : null;
    }

    /** -1 when nobody is signed in. Local history is filed under this id. */
    public static long userId(Context c) {
        ApiModels.User u = user(c);
        return u != null && isSignedIn(c) ? u.id : -1;
    }

    @Nullable
    public static ApiModels.Entitlement entitlement(Context c) {
        ApiModels.Me me = cached(c);
        return me != null ? me.entitlement : null;
    }

    public static boolean isUnlimited(Context c) {
        ApiModels.Entitlement e = entitlement(c);
        if (e == null || !e.unlimited) return false;
        // The cache may be stale: an expiry that has passed on this phone's clock means "not any more".
        return e.expiresAt == null || e.expiresAt * 1000 > System.currentTimeMillis();
    }

    /** Signed up but never picked Free / trial / Premium (e.g. the app was closed on the plan screen). */
    public static boolean needsPlanChoice(Context c) {
        ApiModels.Me me = cached(c);
        return me != null && me.user != null && me.user.planChosen == null
                && (me.entitlement == null || ApiModels.Entitlement.FREE.equals(me.entitlement.tier));
    }

    public static void save(Context c, ApiModels.Me me) {
        prefs(c).edit().putString(KEY_ME, GSON.toJson(me)).putLong(KEY_FETCHED, System.currentTimeMillis()).apply();
        Reminders.schedulePlanReminders(c, me.entitlement);
    }

    public static void saveEntitlement(Context c, ApiModels.Entitlement e) {
        ApiModels.Me me = cached(c);
        if (me == null) me = new ApiModels.Me();
        me.entitlement = e;
        save(c, me);
    }

    /** Optimistic: one free check fewer, until the next refresh brings the server's number. */
    public static void noteCheckUsed(Context c) {
        ApiModels.Me me = cached(c);
        if (me == null || me.entitlement == null || me.entitlement.unlimited || me.entitlement.checksLeft == null) return;
        me.entitlement.checksLeft = Math.max(0, me.entitlement.checksLeft - 1);
        prefs(c).edit().putString(KEY_ME, GSON.toJson(me)).apply();
    }

    /** Fetches /me. On 401 the session is cleared and the listener gets the error. */
    public static void refresh(Context context, @Nullable Listener listener) {
        Context c = context.getApplicationContext();
        if (!isSignedIn(c)) {
            if (listener != null) listener.onResult(null, null);
            return;
        }
        ApiClient.get(c).me().enqueue(new Callback<ApiModels.Me>() {
            @Override
            public void onResponse(@NonNull Call<ApiModels.Me> call, @NonNull Response<ApiModels.Me> response) {
                if (response.isSuccessful() && response.body() != null) {
                    save(c, response.body());
                    if (listener != null) listener.onResult(response.body(), null);
                } else if (listener != null) {
                    listener.onResult(cached(c), ApiError.from(response));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiModels.Me> call, @NonNull Throwable t) {
                if (listener != null) listener.onResult(cached(c), ApiError.from(t));
            }
        });
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
