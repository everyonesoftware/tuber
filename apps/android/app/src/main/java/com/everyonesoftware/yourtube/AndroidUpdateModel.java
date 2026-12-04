package com.everyonesoftware.yourtube;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONException;

/** Owns Android release discovery for one retained activity scope. */
public final class AndroidUpdateModel extends AndroidViewModel {
    private static final long MAX_COOLDOWN_MS = TimeUnit.DAYS.toMillis(1);
    private static final String RETRY_AT = "retry_at";

    private static final class Client {
        static final OkHttpClient INSTANCE = new OkHttpClient.Builder().followRedirects(false)
                .callTimeout(10, TimeUnit.SECONDS).build();
    }

    record State(boolean canCheck, int message, AndroidReleaseIndex.Release offer) { }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final String installedVersion;
    private final int installedNumber;
    private final MutableLiveData<State> state;
    private Call.Factory client;
    private boolean launchStarted;
    private boolean launchQueued;
    private boolean cleared;
    private Call pending;

    public AndroidUpdateModel(Application application) {
        super(application);
        installedVersion = installedVersion(application);
        installedNumber = AndroidReleaseIndex.versionNumber(installedVersion);
        state = new MutableLiveData<>(installedNumber < 0
                ? new State(false, R.string.updates_unavailable, null) : new State(true, 0, null));
    }

    String installedVersion() { return installedVersion; }

    LiveData<State> state() { return state; }

    void checkOnLaunch(Call.Factory client) {
        if (cleared || launchStarted || installedNumber < 0) return;
        launchStarted = true;
        this.client = client;
        launchQueued = true;
        state.setValue(new State(false, 0, null));
        CompletableFuture.runAsync(() -> {
            long now = System.currentTimeMillis();
            long retryAt = preferences().getLong(RETRY_AT, 0);
            boolean deferred = retryAt > now && retryAt <= now + MAX_COOLDOWN_MS;
            main.post(() -> {
                if (cleared) return;
                launchQueued = false;
                if (deferred) state.setValue(new State(true, 0, null));
                else beginCheck();
            });
        });
    }

    void beginCheck() {
        if (cleared || launchQueued || pending != null || installedNumber < 0) return;
        state.setValue(new State(false, R.string.updates_checking, null));
        request(AndroidReleaseIndex.LATEST, null);
    }

    void releaseOpenFailed() {
        State current = state.getValue();
        if (current != null && current.offer() != null) {
            state.setValue(new State(current.canCheck(), R.string.updates_open_failed, current.offer()));
        }
    }

    private static String installedVersion(Context context) {
        try { return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException ignored) { return null; }
    }

    private void request(HttpUrl url, String tag) {
        Call.Factory factory = client == null ? Client.INSTANCE : client;
        pending = factory.newCall(new Request.Builder().url(url).build());
        pending.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                main.post(() -> finish(call, null));
            }

            @Override public void onResponse(Call call, Response response) {
                try (response) {
                    rememberRetryAfter(response);
                    if (response.isRedirect()) {
                        HttpUrl next = AndroidReleaseIndex.redirect(url, response.header("Location"));
                        String nextTag = tag == null ? AndroidReleaseIndex.indexTag(next) : tag;
                        main.post(() -> { if (pending == call) request(next, nextTag); });
                    } else {
                        var result = AndroidReleaseIndex.read(response, tag);
                        main.post(() -> finish(call, result));
                    }
                } catch (IOException | JSONException ignored) {
                    main.post(() -> finish(call, null));
                }
            }
        });
    }

    private SharedPreferences preferences() {
        return getApplication().getSharedPreferences("android_updates", Context.MODE_PRIVATE);
    }

    private void rememberRetryAfter(Response response) {
        String header = response.header("Retry-After");
        if (header == null || (response.code() != 429 && response.code() != 503 && response.code() != 403)) return;
        long now = System.currentTimeMillis();
        long delay;
        try { delay = TimeUnit.SECONDS.toMillis(Long.parseLong(header)); }
        catch (NumberFormatException ignored) {
            try { delay = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now; }
            catch (DateTimeParseException invalid) { return; }
        }
        if (delay <= 0) return;
        var preferences = preferences();
        long next = Math.min(now + MAX_COOLDOWN_MS,
                Math.max(now + Math.min(delay, MAX_COOLDOWN_MS), preferences.getLong(RETRY_AT, 0)));
        preferences.edit().putLong(RETRY_AT, next).apply();
    }

    private void finish(Call call, AndroidReleaseIndex.Release result) {
        if (pending != call) return;
        pending = null;
        if (result == null) state.setValue(new State(true, R.string.updates_failed, null));
        else if (result.number() <= installedNumber) state.setValue(new State(true, R.string.updates_up_to_date, null));
        else state.setValue(new State(true, R.string.updates_available, result));
    }

    @Override protected void onCleared() {
        cleared = true;
        Call retiring = pending;
        pending = null;
        if (retiring != null) retiring.cancel();
        super.onCleared();
    }
}
