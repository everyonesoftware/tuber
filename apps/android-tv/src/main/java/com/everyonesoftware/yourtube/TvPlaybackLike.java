package com.everyonesoftware.yourtube;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One explicit toggle and its readback, scoped to the launching video and committed account. */
final class TvPlaybackLike {
    private final Activity activity;
    private final Button launcher;
    private final String video;
    private final TvAccounts accounts;
    private final TvAccounts.Selection selection;
    private final Runnable focusChanged;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private Opening opening;
    private boolean available;
    // Ambiguous edits stay unknown across dialog reopen or player Retry. Check again never edits.
    private Boolean awaiting;

    TvPlaybackLike(Activity activity, Button launcher, String video, TvAccounts.Selection selection,
                   Runnable focusChanged) {
        this.activity = activity;
        this.launcher = launcher;
        this.video = video;
        this.selection = selection;
        this.focusChanged = focusChanged;
        accounts = new TvAccounts(activity);
        launcher.setVisibility(GONE);
    }

    void setAvailable(boolean available) {
        this.available = available;
        refreshAvailability();
    }

    void refreshAvailability() {
        int visibility = available && selection != null && selection.isCurrent() && !activity.isFinishing()
                ? VISIBLE : GONE;
        if (launcher.getVisibility() != visibility) {
            launcher.setVisibility(visibility);
            focusChanged.run();
        }
        if (visibility == GONE) close();
    }

    void show() {
        refreshAvailability();
        if (opening != null || !launcher.isShown() || !launcher.hasWindowFocus()) return;
        var visit = new Opening();
        opening = visit;
        visit.show();
        visit.action.requestFocus();
        launcher.postDelayed(visit.checkSelection, 150);
        dispatch(visit, null);
    }

    void close() {
        if (opening != null) opening.dismiss();
    }

    void destroy() {
        close();
        network.shutdownNow();
    }

    private void dispatch(Opening visit, Boolean wanted) {
        if (opening != visit || visit.busy || visit.retired()) return;
        visit.busy = true;
        var write = wanted == null ? null : new VideoAccountClient.MutationWrite();
        visit.write = write;
        visit.wanted = wanted;
        visit.paint(wanted == null ? R.string.tv_playback_like_checking : R.string.tv_playback_like_changing,
                wanted == null ? R.string.tv_playback_like_checking : R.string.tv_playback_like_changing);
        TvAccounts.WORKER.execute(() -> {
            if (visit.retired()) return;
            try {
                var account = accounts.prepareRead(selection, visit::retired);
                if (account == null || visit.retired()) {
                    deliver(visit, account, null);
                    return;
                }
                // Retirement is checked again by the client at transport admission and on delivery.
                if (!network.isShutdown()) network.execute(() -> {
                    Boolean result = null;
                    try { result = account.playbackLike(video, wanted, visit::retired, write); }
                    catch (TvAccounts.Failure ignored) { /* Show only fixed unavailable/unconfirmed text. */ }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    deliver(visit, account, result);
                });
            } catch (TvAccounts.Failure ignored) {
                deliver(visit, null, null);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                deliver(visit, null, null);
            } catch (java.util.concurrent.RejectedExecutionException closed) {
                // The Activity shut down the network worker before submission.
            }
        });
    }

    private void deliver(Opening visit, TvAccounts.AccountRead account, Boolean result) {
        activity.runOnUiThread(() -> {
            if (opening != visit || visit.closed) return;
            if (visit.retired() || activity.isFinishing() || account != null && !account.isCurrent()) {
                visit.dismiss();
                refreshAvailability();
                return;
            }
            visit.busy = false;
            visit.settleWrite();
            if (awaiting != null && awaiting.equals(result)) awaiting = null;
            visit.liked = awaiting == null ? result : null;
            if (visit.liked == null) {
                visit.paint(awaiting == null ? R.string.tv_playback_like_unavailable : R.string.tv_playback_like_unconfirmed,
                        R.string.tv_playback_like_check);
            } else {
                visit.paint(visit.liked ? R.string.tv_playback_like_yes : R.string.tv_playback_like_no,
                        visit.liked ? R.string.tv_playback_like_remove : R.string.tv_playback_like_add);
            }
        });
    }

    private final class Opening extends AlertDialog {
        final TextView status;
        final Button action;
        final Runnable checkSelection = this::checkSelection;
        volatile boolean closed;
        boolean busy;
        Boolean liked;
        VideoAccountClient.MutationWrite write;
        Boolean wanted;

        Opening() {
            super(activity);
            setTitle(R.string.tv_playback_like_title);
            var body = new LinearLayout(getContext());
            body.setOrientation(LinearLayout.VERTICAL);
            int inset = Math.round(24 * activity.getResources().getDisplayMetrics().density);
            body.setPadding(inset, 0, inset, inset);
            status = new TextView(getContext());
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(status);
            action = new Button(getContext());
            action.setAllCaps(false);
            action.setFocusable(true);
            action.setOnClickListener(v -> {
                if (retired()) refreshAvailability();
                else if (action.hasWindowFocus()) dispatch(this, liked == null ? null : !liked);
            });
            body.addView(action);
            setView(body);
        }

        void paint(int message, int label) {
            status.setText(message);
            action.setText(label);
        }

        private boolean retired() { return closed || !selection.isCurrent(); }

        private void settleWrite() {
            if (write != null && write.retire()) awaiting = wanted;
            write = null;
            wanted = null;
        }

        private void checkSelection() {
            if (closed) return;
            if (!selection.isCurrent()) refreshAvailability();
            else launcher.postDelayed(checkSelection, 150);
        }

        @Override public void dismiss() {
            // Retire before the native window dismiss animation or asynchronous onDismiss callback.
            if (closed) return;
            if (opening == this) settleWrite();
            closed = true;
            launcher.removeCallbacks(checkSelection);
            if (opening == this) opening = null;
            super.dismiss();
            if (launcher.isShown() && selection.isCurrent() && !activity.isFinishing()) launcher.requestFocus();
        }
    }
}
