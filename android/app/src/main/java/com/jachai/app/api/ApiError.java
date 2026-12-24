package com.jachai.app.api;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jachai.app.R;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import okhttp3.ResponseBody;
import retrofit2.Response;

/**
 * A failed call, as something the app can act on. The server sends {"detail": {"code": "...", ...}}; older errors
 * send {"detail": "text"}. Network failures get http = 0 and code "offline" or "timeout".
 */
public final class ApiError {
    public final int http;
    @NonNull public final String code;
    @Nullable public final String field;
    @Nullable public final Integer attemptsLeft;
    @Nullable public final Long retryAfterSeconds;
    @Nullable public final Double nextFreeAt;

    private ApiError(int http, @NonNull String code, @Nullable String field, @Nullable Integer attemptsLeft,
                     @Nullable Long retryAfterSeconds, @Nullable Double nextFreeAt) {
        this.http = http;
        this.code = code;
        this.field = field;
        this.attemptsLeft = attemptsLeft;
        this.retryAfterSeconds = retryAfterSeconds;
        this.nextFreeAt = nextFreeAt;
    }

    public static ApiError from(Response<?> response) {
        String code = "http_" + response.code();
        String field = null;
        Integer attempts = null;
        Long retry = null;
        Double nextFree = null;
        try (ResponseBody body = response.errorBody()) {
            if (body != null) {
                JsonElement root = JsonParser.parseString(body.string());
                JsonElement detail = root.isJsonObject() ? root.getAsJsonObject().get("detail") : null;
                if (detail != null && detail.isJsonObject()) {
                    JsonObject d = detail.getAsJsonObject();
                    if (has(d, "code")) code = d.get("code").getAsString();
                    if (has(d, "field")) field = d.get("field").getAsString();
                    if (has(d, "attempts_left")) attempts = d.get("attempts_left").getAsInt();
                    if (has(d, "retry_after")) retry = d.get("retry_after").getAsLong();
                    if (has(d, "next_free_at")) nextFree = d.get("next_free_at").getAsDouble();
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // not JSON: keep the HTTP status as the code
        }
        return new ApiError(response.code(), code, field, attempts, retry, nextFree);
    }

    public static ApiError from(Throwable t) {
        String code = t instanceof UnknownHostException || t instanceof ConnectException ? "offline"
                : t instanceof SocketTimeoutException ? "timeout" : "network";
        return new ApiError(0, code, null, null, null, null);
    }

    private static boolean has(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull();
    }

    public boolean is(String c) {
        return code.equals(c);
    }

    /** A short message in the app's language for account, code and payment screens. */
    public String message(Context c) {
        switch (code) {
            case "offline": return c.getString(R.string.err_offline);
            case "timeout": case "network": return c.getString(R.string.err_timeout);
            case "invalid_name": return c.getString(R.string.err_name);
            case "invalid_phone": return c.getString(R.string.err_phone);
            case "invalid_email": return c.getString(R.string.err_email);
            case "account_exists":
                return c.getString("email".equals(field) ? R.string.err_exists_email : R.string.err_exists_phone);
            case "no_account": return c.getString(R.string.err_no_account);
            case "code_wrong":
                return attemptsLeft != null
                        ? c.getResources().getQuantityString(R.plurals.err_code_wrong, attemptsLeft, attemptsLeft)
                        : c.getString(R.string.err_code_wrong_plain);
            case "code_expired": return c.getString(R.string.err_code_expired);
            case "too_many_attempts": return c.getString(R.string.err_too_many);
            case "resend_wait":
            case "rate_limited":
                long s = retryAfterSeconds != null ? retryAfterSeconds : 60;
                if (s >= 120) {
                    int m = (int) Math.ceil(s / 60.0);
                    return c.getResources().getQuantityString(R.plurals.err_wait_minutes, m, m);
                }
                return c.getResources().getQuantityString(R.plurals.err_wait_seconds, (int) s, (int) s);
            case "delivery_failed": return c.getString(R.string.err_delivery);
            case "signup_unavailable": return c.getString(R.string.err_signup_unavailable);
            case "channel_unavailable": return c.getString(R.string.err_sms_unavailable);
            case "trial_used": return c.getString(R.string.err_trial_used);
            case "already_premium": return c.getString(R.string.err_already_premium);
            case "payments_unavailable": case "gateway_unavailable": return c.getString(R.string.err_payments);
            case "session_expired": case "login_required": return c.getString(R.string.err_session);
            default: return c.getString(R.string.err_generic);
        }
    }

    /** Which bilingual verdict-screen error fits a failed check. */
    @StringRes
    public int verdictMessage() {
        switch (code) {
            case "offline": return R.string.error_no_internet;
            case "timeout": return R.string.error_timeout;
            case "session_expired": case "login_required": return R.string.error_signed_out;
            case "quota": return R.string.error_quota;
            case "rate_limited": return R.string.error_rate_limited;
            default:
                if (http == 413) return R.string.error_too_large;
                if (http == 415) return R.string.error_unsupported;
                if (http == 404) return R.string.error_expired;
                if (http == 400) return R.string.error_bad_input;
                return R.string.error_server;
        }
    }
}
