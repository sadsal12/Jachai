package com.jachai.app.api;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.jachai.app.BuildConfig;
import com.jachai.app.account.Account;

import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.logging.HttpLoggingInterceptor;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

/**
 * Builds the Retrofit service. Base URL = the one baked in at build time; debug builds may override it in Settings.
 * Every request carries the session token and the device id; a 401 on a signed-in request ends the session.
 */
public final class ApiClient {
    private static final String PREFS = "jachai";
    private static final String KEY_BASE_URL = "base_url";

    private static ApiService service;
    private static String serviceUrl;

    private ApiClient() {}

    public static synchronized ApiService get(Context context) {
        Context app = context.getApplicationContext();
        String url = getBaseUrl(app);
        if (service == null || !url.equals(serviceUrl)) {
            HttpLoggingInterceptor logging = new HttpLoggingInterceptor();
            logging.setLevel(BuildConfig.DEBUG ? HttpLoggingInterceptor.Level.BASIC : HttpLoggingInterceptor.Level.NONE);
            OkHttpClient http = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .writeTimeout(60, TimeUnit.SECONDS)   // video uploads on mobile data
                    .readTimeout(30, TimeUnit.SECONDS)
                    .addInterceptor(new SessionInterceptor(app))
                    .addInterceptor(logging)
                    .build();
            service = new Retrofit.Builder()
                    .baseUrl(url)
                    .client(http)
                    .addConverterFactory(GsonConverterFactory.create())
                    .build()
                    .create(ApiService.class);
            serviceUrl = url;
        }
        return service;
    }

    /** Release builds always use the built-in server; only debug builds honour the Settings override. */
    public static String getBaseUrl(Context context) {
        String saved = BuildConfig.DEBUG ? prefs(context).getString(KEY_BASE_URL, null) : null;
        String url = normalize(saved != null ? saved : BuildConfig.API_BASE_URL);
        return url != null ? url : BuildConfig.API_BASE_URL;
    }

    /** Debug builds only. Returns false if the URL is not valid. Empty string resets to the build default. */
    public static boolean setBaseUrl(Context context, String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            prefs(context).edit().remove(KEY_BASE_URL).apply();
            return true;
        }
        String url = normalize(raw);
        if (url == null) return false;
        prefs(context).edit().putString(KEY_BASE_URL, url).apply();
        return true;
    }

    @Nullable
    static String normalize(String raw) {
        String url = raw.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://" + url;
        if (!url.endsWith("/")) url += "/";
        return HttpUrl.parse(url) != null ? url : null;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static final class SessionInterceptor implements Interceptor {
        private final Context app;

        SessionInterceptor(Context app) {
            this.app = app;
        }

        @Override
        public Response intercept(Chain chain) throws java.io.IOException {
            String token = Account.token(app);
            Request.Builder b = chain.request().newBuilder().header("X-Jachai-Device", Account.deviceId(app));
            // A request that names its own token (logout) keeps it; everything else uses the current session.
            if (token != null && chain.request().header("Authorization") == null) b.header("Authorization", "Bearer " + token);
            Response response = chain.proceed(b.build());
            // The token was revoked or expired (or the account deleted elsewhere): sign out here too.
            if (response.code() == 401 && token != null && token.equals(Account.token(app))) Account.clear(app);
            return response;
        }
    }
}
