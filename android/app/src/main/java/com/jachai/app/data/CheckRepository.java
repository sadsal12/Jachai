package com.jachai.app.data;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import com.jachai.app.UiPrefs;
import com.jachai.app.account.Account;
import com.jachai.app.api.ApiModels;

import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Reads and writes on-phone history off the main thread; results come back on the main thread. */
public final class CheckRepository {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int SNIPPET_MAX = 400;

    public interface Callback<T> {
        void onLoaded(T value);
    }

    private CheckRepository() {}

    /** Engine "fallback" is the backend saying it couldn't really judge: stored as "unsure", not "real". */
    public static String verdictOf(ApiModels.Result r) {
        if (r.isRed()) return CheckEntity.RED;
        return "fallback".equals(r.engine) ? CheckEntity.UNSURE : CheckEntity.GREEN;
    }

    public static String kindOf(@Nullable String kind) {
        if (kind == null) return CheckEntity.TEXT;
        if (kind.contains("video")) return CheckEntity.VIDEO;
        if (kind.contains("image") || kind.contains("photo")) return CheckEntity.PHOTO;
        return CheckEntity.TEXT;
    }

    /** Saves a finished check once per job (a restored screen re-showing the same job doesn't double count). */
    public static void record(Context context, ApiModels.Result r, @Nullable String checkedText,
                              @Nullable Callback<Long> saved) {
        Context app = context.getApplicationContext();
        long userId = Account.userId(app);
        if (userId < 0) return;
        IO.execute(() -> {
            CheckDao dao = JachaiDb.get(app).checks();
            if (r.jobId != null && dao.countJob(userId, r.jobId) > 0) return;
            CheckEntity c = new CheckEntity();
            c.userId = userId;
            c.createdAt = System.currentTimeMillis();
            c.zoneId = ZoneId.systemDefault().getId();
            c.kind = kindOf(r.kind);
            c.verdict = verdictOf(r);
            c.label = r.label;
            c.confidence = r.confidence != null ? r.confidence : 0;
            if (r.title != null) {
                c.titleEn = r.title.en;
                c.titleBn = r.title.bn;
            }
            if (r.explanation != null) {
                c.explanationEn = r.explanation.en;
                c.explanationBn = r.explanation.bn;
            }
            c.engine = r.engine;
            String text = checkedText != null ? checkedText : r.extractedText;
            c.snippet = text != null ? shorten(text.trim()) : null;
            if (r.matchedClaim != null) {
                c.matchedClaimEn = r.matchedClaim.claimEn;
                c.matchedClaimBn = r.matchedClaim.claimBn;
            }
            c.jobId = r.jobId;
            long id = dao.insert(c);
            if (saved != null) MAIN.post(() -> saved.onLoaded(id));
        });
    }

    public static void recent(Context context, int limit, Callback<List<CheckEntity>> cb) {
        Context app = context.getApplicationContext();
        long userId = Account.userId(app);
        IO.execute(() -> {
            List<CheckEntity> rows = JachaiDb.get(app).checks().recent(userId, limit);
            MAIN.post(() -> cb.onLoaded(rows));
        });
    }

    public static void all(Context context, Callback<List<CheckEntity>> cb) {
        Context app = context.getApplicationContext();
        long userId = Account.userId(app);
        IO.execute(() -> {
            List<CheckEntity> rows = JachaiDb.get(app).checks().all(userId);
            MAIN.post(() -> cb.onLoaded(rows));
        });
    }

    /** Blocking; for workers, which already run in the background. */
    public static List<CheckEntity> sinceBlocking(Context context, long userId, long sinceMs) {
        return JachaiDb.get(context).checks().since(userId, sinceMs);
    }

    public static void byId(Context context, long id, Callback<CheckEntity> cb) {
        Context app = context.getApplicationContext();
        long userId = Account.userId(app);
        IO.execute(() -> {
            CheckEntity c = JachaiDb.get(app).checks().byId(userId, id);
            MAIN.post(() -> cb.onLoaded(c));
        });
    }

    public static void clear(Context context, long userId, @Nullable Runnable done) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            JachaiDb.get(app).checks().deleteForUser(userId);
            UiPrefs.clearLegacyBaseline(app, userId);
            if (done != null) MAIN.post(done);
        });
    }

    /**
     * Versions up to 0.4 kept only counters and the last 5 checks in prefs. The first account to sign in on the
     * phone inherits them: the 5 rows become history, the rest of the counters an all-time baseline.
     */
    public static void importLegacy(Context context) {
        Context app = context.getApplicationContext();
        long userId = Account.userId(app);
        if (userId < 0 || !UiPrefs.hasLegacyStats(app)) return;
        IO.execute(() -> {
            UiPrefs.Legacy legacy = UiPrefs.takeLegacyStats(app, userId);
            if (legacy == null) return;
            CheckDao dao = JachaiDb.get(app).checks();
            String zone = ZoneId.systemDefault().getId();
            for (UiPrefs.Legacy.Row row : legacy.recent) {
                CheckEntity c = new CheckEntity();
                c.userId = userId;
                c.createdAt = row.time;
                c.zoneId = zone;
                c.kind = kindOf(row.kind);
                c.verdict = row.red ? CheckEntity.RED : CheckEntity.GREEN;
                dao.insert(c);
            }
        });
    }

    private static String shorten(String s) {
        return s.length() <= SNIPPET_MAX ? s : s.substring(0, SNIPPET_MAX - 1) + "…";
    }
}
