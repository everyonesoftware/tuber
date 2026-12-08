package com.everyonesoftware.yourtube;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import androidx.core.content.pm.PackageInfoCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import net.everyonesoftware.android.updates.GitHubApkClient;
import net.everyonesoftware.android.updates.GitHubApkOffer;
import net.everyonesoftware.android.updates.GitHubReleaseHttpException;
import net.everyonesoftware.android.updates.UpdateApkExpectation;
import net.everyonesoftware.android.updates.UpdateApkHandoff;
import net.everyonesoftware.android.updates.UpdateApkInstaller;
import net.everyonesoftware.android.updates.UpdateApkVerifier;

/** Retains discovery and verified downloads, never an Activity or a view. */
public final class AndroidUpdateModel extends AndroidViewModel {
    private static final long MAX_COOLDOWN_MS = TimeUnit.DAYS.toMillis(1);
    private static final String RETRY_AT = "retry_at";

    record State(boolean busy, int message, GitHubApkOffer offer, boolean staged, Prepared prepared) { }
    record Prepared(Object owner, UpdateApkHandoff handoff) { }

    interface InstallSupport {
        File directory();
        void verify(File file, UpdateApkExpectation expected) throws IOException, InterruptedException;
        UpdateApkHandoff prepare(File file, UpdateApkExpectation expected) throws IOException, InterruptedException;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final String installedVersion;
    private final long installedBuild;
    private final MutableLiveData<State> state = new MutableLiveData<>();
    private GitHubApkClient client;
    private InstallSupport installer;
    private boolean cleared;
    private Future<?> pending;
    private GitHubApkOffer offer;
    private File staged;
    private boolean handedOff;
    private boolean awaitingResult;
    private Object preparingOwner;
    private Prepared prepared;

    public AndroidUpdateModel(Application application) {
        super(application);
        PackageInfo info = installedPackage(application);
        installedVersion = info == null ? null : info.versionName;
        installedBuild = info == null ? -1 : PackageInfoCompat.getLongVersionCode(info);
        publish(installedBuild < 0 ? R.string.updates_unavailable : 0);
    }

    String installedVersion() { return installedVersion; }
    LiveData<State> state() { return state; }

    void checkOnLaunch(GitHubApkClient testClient, InstallSupport testInstaller) {
        if (client != null || cleared || installedBuild < 0) return;
        client = testClient != null ? testClient : new GitHubApkClient("everyonesoftware", "tuber", "Tuber-android", true);
        var app = getApplication();
        installer = testInstaller != null ? testInstaller : new InstallSupport() {
            private final UpdateApkVerifier verifier = new UpdateApkVerifier(app);
            private final UpdateApkInstaller delegate = new UpdateApkInstaller(app);
            @Override public File directory() { return delegate.getStagingDirectory(); }
            @Override public void verify(File file, UpdateApkExpectation expected) throws IOException, InterruptedException {
                verifier.verify(file, expected);
            }
            @Override public UpdateApkHandoff prepare(File file, UpdateApkExpectation expected)
                    throws IOException, InterruptedException {
                return delegate.prepare(file, expected);
            }
        };
        beginCheck(true);
    }

    void beginCheck() { beginCheck(false); }

    private void beginCheck(boolean automatic) {
        if (busy() || cleared || client == null) return;
        retireStaged();
        offer = null;
        var check = new FutureTask<Void>(() -> {
            if (automatic) {
                if (hasActiveCooldown()) {
                    main.post(() -> finishCheck(null, 0));
                    return;
                }
                main.post(() -> { if (!cleared) publish(R.string.updates_checking); });
            }
            GitHubApkOffer found = null;
            int message = R.string.updates_failed;
            try {
                found = client.check(installedBuild);
                message = found == null ? R.string.updates_up_to_date : R.string.updates_available;
            } catch (GitHubReleaseHttpException failure) {
                rememberRetryAfter(failure);
            } catch (IOException ignored) {
                // Failed discovery is not evidence that the installed build is current.
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
            GitHubApkOffer result = found;
            int status = message;
            main.post(() -> finishCheck(result, status));
        }, null);
        // Reserve the discovery slot before the worker reads the durable launch deadline.
        pending = check;
        worker.execute(check);
        publish(automatic ? 0 : R.string.updates_checking);
    }

    private void finishCheck(GitHubApkOffer result, int status) {
        if (cleared) return;
        pending = null;
        offer = result;
        publish(status);
    }

    private SharedPreferences updatePreferences() {
        return getApplication().getSharedPreferences("android_updates", Context.MODE_PRIVATE);
    }

    private boolean hasActiveCooldown() {
        long retryAt = updatePreferences().getLong(RETRY_AT, 0);
        long now = System.currentTimeMillis();
        return retryAt > now && retryAt <= now + MAX_COOLDOWN_MS;
    }

    private void rememberRetryAfter(GitHubReleaseHttpException failure) {
        int code = failure.getStatusCode();
        String header = failure.getRetryAfter();
        if (header == null || (code != 403 && code != 429 && code != 503)) return;
        long now = System.currentTimeMillis();
        long delay;
        if (header.matches("[0-9]+")) {
            long seconds = 0;
            for (int i = 0; i < header.length() && seconds < TimeUnit.DAYS.toSeconds(1); i++) {
                seconds = seconds * 10 + (header.charAt(i) - '0');
            }
            delay = TimeUnit.SECONDS.toMillis(seconds);
        } else {
            try {
                delay = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() - now;
            } catch (DateTimeParseException invalid) {
                return;
            }
        }
        if (delay <= 0) return;
        long next = now + Math.min(delay, MAX_COOLDOWN_MS);
        var preferences = updatePreferences();
        synchronized (preferences) {
            long previous = preferences.getLong(RETRY_AT, 0);
            if (previous < next || previous > now + MAX_COOLDOWN_MS) {
                preferences.edit().putLong(RETRY_AT, next).apply();
            }
        }
    }

    void download() {
        if (cleared || busy() || offer == null || staged != null) return;
        GitHubApkOffer selected = offer;
        pending = worker.submit(() -> {
            File file = null;
            boolean verified = false;
            try {
                File directory = installer.directory();
                Files.createDirectories(directory.toPath());
                if (Files.isSymbolicLink(directory.toPath())) throw new IOException("Invalid update directory");
                file = File.createTempFile("tuber-update-", ".apk", directory);
                client.download(selected, file, ignored -> Unit.INSTANCE);
                installer.verify(file, new UpdateApkExpectation(selected));
                verified = true;
            } catch (IOException | SecurityException ignored) {
                // Never offer an APK whose bytes or installed identity could not be verified.
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } finally {
                if (!verified) discard(file);
            }
            File result = verified ? file : null;
            main.post(() -> {
                if (cleared) {
                    discard(result);
                    return;
                }
                pending = null;
                staged = result;
                publish(result == null ? R.string.updates_download_failed : R.string.updates_ready);
            });
        });
        publish(R.string.updates_downloading);
    }

    void prepareInstall(Object owner) {
        if (cleared || busy() || staged == null) return;
        preparingOwner = owner;
        File file = staged;
        UpdateApkExpectation expected = new UpdateApkExpectation(offer);
        pending = worker.submit(() -> {
            UpdateApkHandoff handoff = null;
            try {
                handoff = installer.prepare(file, expected);
            } catch (IOException | IllegalArgumentException | SecurityException ignored) {
                // The file or an eligible Android installer is no longer available.
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
            UpdateApkHandoff result = handoff;
            main.post(() -> {
                if (cleared) return;
                pending = null;
                if (result != null && preparingOwner == owner) prepared = new Prepared(owner, result);
                preparingOwner = null;
                publish(result == null ? R.string.updates_install_failed : R.string.updates_ready);
            });
        });
        publish(R.string.updates_preparing);
    }

    void abandonInstall(Object owner) {
        if (preparingOwner == owner) preparingOwner = null;
        if (prepared != null && prepared.owner() == owner) {
            prepared = null;
            publish(R.string.updates_ready);
        }
    }

    boolean beginHandoff(Prepared request) {
        if (cleared || prepared != request || awaitingResult) return false;
        prepared = null;
        awaitingResult = true;
        // Once a URI may leave Tuber, only Android's cache management should retire it.
        boolean installing = request.handoff() instanceof UpdateApkHandoff.Ready;
        if (installing) handedOff = true;
        publish(installing ? R.string.updates_installer_open : R.string.updates_permission);
        return true;
    }

    void handoffReturned() {
        if (!awaitingResult) return;
        awaitingResult = false;
        publish(R.string.updates_ready);
    }

    void handoffFailed() {
        awaitingResult = false;
        publish(R.string.updates_install_failed);
    }

    void releaseOpenFailed() {
        if (offer != null && !busy()) publish(R.string.updates_open_failed);
    }

    private boolean busy() { return pending != null || prepared != null || awaitingResult; }

    private void publish(int message) {
        state.setValue(new State(busy() || installedBuild < 0, message, offer, staged != null, prepared));
    }

    private static PackageInfo installedPackage(Application application) {
        try { return application.getPackageManager().getPackageInfo(application.getPackageName(), 0); }
        catch (PackageManager.NameNotFoundException ignored) { return null; }
    }

    private void retireStaged() {
        File file = staged;
        if (file != null && !handedOff) worker.execute(() -> discard(file));
        staged = null;
        handedOff = false;
    }

    private static void discard(File file) {
        if (file == null) return;
        try { Files.deleteIfExists(file.toPath()); }
        catch (IOException | SecurityException ignored) { /* Private, reclaimable cache. */ }
    }

    @Override protected void onCleared() {
        cleared = true;
        if (pending != null) pending.cancel(true);
        retireStaged(); // Serialized behind any verifier still exiting; never delete a handed-off path.
        worker.shutdown();
        super.onCleared();
    }
}
