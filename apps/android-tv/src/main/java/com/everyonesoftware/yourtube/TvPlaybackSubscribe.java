package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;
import com.everyonesoftware.tuber.tv.R;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** The direct player button owns one account operation for this logical video visit. */
final class TvPlaybackSubscribe {
    private final Activity activity;
    private final Button launcher;
    private final String video;
    private final TvAccounts accounts;
    private final TvAccounts.Selection selection;
    private final Runnable focusChanged;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Runnable checkConfirmation = this::checkConfirmation;
    private VideoAccountClient.ChannelSubscription channel;
    private AlertDialog confirmation;
    private Operation operation;
    private Pending pending;
    private boolean available, destroyed;

    TvPlaybackSubscribe(Activity activity, Button launcher, String video, TvAccounts accounts, TvAccounts.Selection selection,
                        Runnable focusChanged) {
        this.activity = activity;
        this.launcher = launcher;
        this.video = video;
        this.selection = selection;
        this.focusChanged = focusChanged;
        this.accounts = accounts;
        launcher.setVisibility(View.GONE);
        launcher.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    void setAvailable(boolean available) {
        this.available = available;
        refreshAvailability();
    }

    void refreshAvailability() {
        int visibility = canAct() ? View.VISIBLE : View.GONE;
        if (launcher.getVisibility() != visibility) {
            launcher.setVisibility(visibility);
            focusChanged.run();
        }
        if (visibility == View.GONE) close();
    }

    void activate() {
        refreshAvailability();
        if (!canAct() || !launcher.isShown() || !launcher.hasWindowFocus()
                || operation != null || confirmation != null) return;
        var target = channel;
        if (target == null) dispatch(null, false, true); // Unknown never becomes a blind toggle.
        else if (target.subscribed()) confirmUnsubscribe(target);
        else dispatch(target, true, true);
    }

    void close() {
        var dialog = confirmation;
        confirmation = null;
        launcher.removeCallbacks(checkConfirmation);
        if (dialog != null) dialog.dismiss();
        var work = operation;
        operation = null;
        if (work != null && work.retire()) {
            pending = new Pending(work.expected.id(), work.wanted);
            channel = null;
        }
        paint();
    }

    void destroy() {
        destroyed = true;
        close();
        network.shutdownNow();
    }

    private boolean canAct() {
        return available && !destroyed && !activity.isFinishing()
                && selection != null && selection.isCurrent() && HistoryResults.isVideoId(video);
    }

    private void confirmUnsubscribe(VideoAccountClient.ChannelSubscription target) {
        var dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.tv_playback_unsubscribe_confirm, target.name()))
                .setMessage(R.string.tv_playback_unsubscribe_impact)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.tv_playback_unsubscribe, null).create();
        confirmation = dialog;
        dialog.setOnDismissListener(window -> {
            if (confirmation != dialog) return;
            confirmation = null;
            launcher.removeCallbacks(checkConfirmation);
            if (canAct() && launcher.isShown()) launcher.requestFocus();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (confirmation == dialog && channel == target && canAct() && view.hasWindowFocus()) {
                dispatch(target, false, true);
            }
            dialog.dismiss();
        });
        launcher.postDelayed(checkConfirmation, 150);
    }

    private void checkConfirmation() {
        if (confirmation == null) return;
        if (!canAct()) refreshAvailability();
        else launcher.postDelayed(checkConfirmation, 150);
    }

    private void dispatch(VideoAccountClient.ChannelSubscription expected, boolean wanted, boolean explicit) {
        if (operation != null || !canAct()) return;
        var work = new Operation(expected, wanted, explicit);
        operation = work;
        paint();
        TvAccounts.WORKER.execute(() -> {
            try {
                if (work.retired()) return;
                var read = accounts.prepareRead(selection, work::retired);
                if (read == null) {
                    deliver(work, null, null);
                    return;
                }
                network.execute(() -> {
                    VideoAccountClient.ChannelSubscription result = null;
                    try {
                        result = read.playbackSubscription(video, expected, wanted, work::retired, work.write);
                    } catch (TvAccounts.Failure ignored) { /* Report only fixed status text. */ }
                    catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); }
                    deliver(work, read, result);
                });
            } catch (TvAccounts.Failure ignored) { deliver(work, null, null); }
            catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                deliver(work, null, null);
            } catch (RejectedExecutionException closed) { /* Activity is already destroyed. */ }
        });
    }

    private void deliver(Operation work, TvAccounts.AccountRead read, VideoAccountClient.ChannelSubscription result) {
        activity.runOnUiThread(() -> {
            if (operation != work) return;
            if (!canAct() || read != null && !read.isCurrent()) {
                close();
                // An invalidated transport generation cannot update the button with its result.
                if (!canAct()) refreshAvailability();
                return;
            }
            operation = null;
            if (work.retire()) pending = new Pending(work.expected.id(), work.wanted);
            if (pending != null && result != null && pending.channel().equals(result.id())
                    && pending.wanted() == result.subscribed()) pending = null;
            channel = pending == null ? result : null;
            paint();
            focusChanged.run();
            if (work.explicit && channel == null) {
                Toast.makeText(activity, pending == null ? R.string.tv_playback_subscribe_unavailable
                        : R.string.tv_playback_subscribe_unconfirmed, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void paint() {
        int label = operation != null ? (operation.write == null ? R.string.tv_playback_subscribe_checking
                : R.string.tv_playback_subscribe_changing) : channel == null ? R.string.tv_playback_subscribe_check
                : channel.subscribed() ? R.string.tv_playback_subscribed : R.string.tv_playback_subscribe;
        launcher.setText(label);
        boolean subscribed = operation == null && channel != null && channel.subscribed();
        launcher.setSelected(subscribed);
        launcher.setContentDescription(subscribed ? activity.getText(R.string.tv_playback_unsubscribe) : null);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            launcher.setStateDescription(subscribed ? activity.getText(R.string.tv_playback_subscribed) : null);
        }
    }

    private record Pending(String channel, boolean wanted) { }

    private final class Operation {
        final VideoAccountClient.ChannelSubscription expected;
        final boolean wanted, explicit;
        final VideoAccountClient.SubscriptionWrite write;
        private volatile boolean closed;

        Operation(VideoAccountClient.ChannelSubscription expected, boolean wanted, boolean explicit) {
            this.expected = expected;
            this.wanted = wanted;
            this.explicit = explicit;
            write = expected == null ? null : new VideoAccountClient.SubscriptionWrite();
        }

        boolean retired() { return closed || !selection.isCurrent(); }

        boolean retire() {
            boolean admitted = write != null && write.retire();
            closed = true;
            return admitted;
        }
    }
}
