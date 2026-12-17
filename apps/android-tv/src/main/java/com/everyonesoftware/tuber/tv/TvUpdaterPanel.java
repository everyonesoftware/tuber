package com.everyonesoftware.tuber.tv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import kotlin.Unit;
import net.everyonesoftware.android.updates.GitHubApkClient;
import net.everyonesoftware.android.updates.GitHubApkOffer;
import net.everyonesoftware.android.updates.UpdateApkExpectation;
import net.everyonesoftware.android.updates.UpdateApkHandoff;
import net.everyonesoftware.android.updates.UpdateApkInstaller;
import net.everyonesoftware.android.updates.UpdateApkVerifier;

/** One Settings visit owns its work and any pending installer consent. No work starts on mount. */
final class TvUpdaterPanel {
    private final Activity activity;
    private final TextView action;
    private final TextView status;
    private final TextView progress;
    private final TvUpdateFeed feed = new TvUpdateFeed();
    private final GitHubApkClient downloader = new GitHubApkClient(TvUpdateFeed.OWNER, TvUpdateFeed.REPO,
            TvUpdateFeed.APK_PREFIX);
    private final UpdateApkVerifier verifier;
    private final UpdateApkInstaller installer;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private GitHubApkOffer offer;
    private File verified;
    private Object foreground = new Object();
    private boolean installShown;
    private boolean busy;
    private boolean retired;
    private boolean grantedUri;
    private ViewTreeObserver focusObserver;
    private Future<?> pending;

    TvUpdaterPanel(Activity activity, TextView action, TextView status, TextView progress) {
        this.activity = activity;
        this.action = action;
        this.status = status;
        this.progress = progress;
        verifier = new UpdateApkVerifier(activity);
        installer = new UpdateApkInstaller(activity);
        action.setOnClickListener(v -> activate());
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        action.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                focusObserver = v.getViewTreeObserver();
                focusObserver.addOnWindowFocusChangeListener(focusListener);
            }
            @Override public void onViewDetachedFromWindow(View v) { retire(); }
        });
        show(0);
    }

    private final ViewTreeObserver.OnWindowFocusChangeListener focusListener = focused -> {
        if (!focused) pause();
        else if (!retired && !busy && verified != null) updateAction();
    };

    void pause() { foreground = new Object(); }

    private void activate() {
        if (!canHandoff() || busy) return;
        if (offer == null) check();
        else if (verified == null) download();
        else prepare();
    }

    private void check() {
        TvDiagnostics.record(TvDiagnostics.Event.UPDATE_CHECK);
        run(R.string.tv_update_checking, R.string.tv_update_check_failed, () -> {
            try {
                return feed.check(TvSettings.installedBuild(activity));
            } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
                throw new IOException("Installed TV package unavailable");
            }
        }, result -> {
            offer = result;
            show(offer == null ? R.string.tv_update_current : R.string.tv_update_available);
        });
    }

    private void download() {
        TvDiagnostics.record(TvDiagnostics.Event.UPDATE_DOWNLOAD);
        var selected = offer;
        run(R.string.tv_update_downloading, R.string.tv_update_download_failed, () -> {
            File directory = installer.getStagingDirectory();
            Files.createDirectories(directory.toPath());
            if (Files.isSymbolicLink(directory.toPath())) throw new IOException("Invalid update directory");
            File file = File.createTempFile("tuber-tv-update-", ".apk", directory);
            boolean accepted = false;
            try {
                int[] previous = {-5};
                downloader.download(selected, file, received -> {
                    int percent = (int) (received * 100 / selected.getSize());
                    if (percent >= previous[0] + 5 || percent == 100) {
                        previous[0] = percent;
                        main.post(() -> {
                            if (!retired && busy) {
                                progress.setText(activity.getString(R.string.tv_update_progress, percent));
                                progress.setVisibility(View.VISIBLE);
                            }
                        });
                    }
                    return Unit.INSTANCE;
                });
                verifier.verify(file, new UpdateApkExpectation(selected));
                accepted = true;
                return file;
            } finally {
                if (!accepted) discard(file);
            }
        }, file -> {
            verified = file;
            show(R.string.tv_update_ready);
        });
    }

    private void prepare() {
        TvDiagnostics.record(TvDiagnostics.Event.UPDATE_INSTALL);
        Object owner = foreground;
        boolean consentToInstall = installShown;
        if (installer.canRequestInstall() != consentToInstall) {
            updateAction(); // Never repurpose a tap after the displayed destination changes.
            return;
        }
        File candidate = verified;
        var expectation = new UpdateApkExpectation(offer);
        run(R.string.tv_update_preparing, R.string.tv_update_install_failed,
                () -> installer.prepare(candidate, expectation), handoff -> {
            show(R.string.tv_update_ready);
            boolean installing = handoff instanceof UpdateApkHandoff.Ready;
            if (foreground != owner || !canHandoff() || installing != consentToInstall
                    || installer.canRequestInstall() != consentToInstall) return;
            var intent = installing ? ((UpdateApkHandoff.Ready) handoff).getIntent()
                    : ((UpdateApkHandoff.NeedsPermission) handoff).getIntent();
            try {
                if (installing) grantedUri = true; // Android can resolve this path after Settings closes.
                activity.startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                TvDiagnostics.record(TvDiagnostics.Event.UPDATE_ERROR);
                show(R.string.tv_update_install_failed);
            }
        });
    }

    private boolean canHandoff() {
        return !retired && !activity.isFinishing() && !activity.isDestroyed()
                && activity.hasWindowFocus() && action.isAttachedToWindow() && action.isShown();
    }

    private interface Work<T> { T perform() throws IOException, InterruptedException; }

    private <T> void run(int working, int failure, Work<T> work, Consumer<T> success) {
        busy = true;
        show(working);
        pending = worker.submit(() -> {
            T value = null;
            boolean complete = false;
            try {
                value = work.perform();
                complete = true;
            } catch (IOException | IllegalArgumentException | SecurityException ignored) {
                // Failed discovery is not current; failed verification is not installable.
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            }
            final T result = value;
            final boolean succeeded = complete;
            main.post(() -> {
                if (retired) {
                    if (result instanceof File file) discard(file);
                    return;
                }
                busy = false;
                pending = null;
                if (succeeded) success.accept(result);
                else {
                    TvDiagnostics.record(TvDiagnostics.Event.UPDATE_ERROR);
                    show(failure);
                }
            });
        });
    }

    private void updateAction() {
        installShown = verified != null && installer.canRequestInstall();
        int label = offer == null ? R.string.tv_update_check : verified == null ? R.string.tv_update_download
                : installShown ? R.string.tv_update_install : R.string.tv_update_enable_installs;
        action.setText(label);
        action.setContentDescription(activity.getText(label));
    }

    private void show(int message) {
        updateAction();
        progress.setVisibility(View.GONE);
        if (message == R.string.tv_update_available) {
            status.setText(activity.getString(message, offer.getVersion(), Formatter.formatFileSize(activity, offer.getSize())));
        } else if (message != 0) {
            status.setText(message);
        }
        status.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
    }

    private void retire() {
        if (retired) return;
        pause();
        retired = true;
        if (focusObserver != null && focusObserver.isAlive()) focusObserver.removeOnWindowFocusChangeListener(focusListener);
        focusObserver = null;
        if (pending != null) pending.cancel(true);
        if (verified != null && !grantedUri) worker.execute(() -> discard(verified));
        // Serialize cleanup behind verification; a detached visit never launches an external UI.
        worker.shutdown();
    }

    private static void discard(File file) {
        try { Files.deleteIfExists(file.toPath()); }
        catch (IOException | SecurityException ignored) { /* Reclaimable app-private cache. */ }
    }
}
