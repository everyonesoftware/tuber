package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.KeyEvent;
import android.view.View;
import com.everyonesoftware.tuber.tv.R;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One explicit channel options window, independent of playback and of the mounted feed rows. */
final class TvChannelActions {
    // Main thread only. The verified selection can outlive a feed visit, dialog or Activity.
    // Nothing in the value retains the selection, launcher, or account session.
    private static final Map<TvAccounts.Selection, Reconciliation> RECONCILIATIONS = new WeakHashMap<>();
    private final Activity host;
    private final TvAccounts accounts;
    private final Executor worker;
    private Scope active;

    TvChannelActions(Activity host, TvAccounts accounts, Executor worker) {
        this.host = host;
        this.accounts = accounts;
        this.worker = worker;
    }

    record Catalog(long order, List<YouTubeAuth.SubscriptionChannel> channels) { }

    private record Target(TvAccounts.Selection owner, String video, View launcher,
                          BooleanSupplier visitRetired, BooleanSupplier launcherCurrent, LongSupplier nextCatalogRead,
                          BiConsumer<TvAccounts.Selection, Catalog> reconcile) { }

    private static final class Change {
        final String video;
        final VideoAccountClient.ChannelSubscription expected;
        final boolean wanted;
        final VideoAccountClient.SubscriptionWrite write = new VideoAccountClient.SubscriptionWrite();
        boolean finished;

        Change(String video, VideoAccountClient.ChannelSubscription expected, boolean wanted) {
            this.video = video;
            this.expected = expected;
            this.wanted = wanted;
        }

        boolean matches(VideoAccountClient.ChannelSubscription status) {
            return status != null && expected.id().equals(status.id()) && wanted == status.subscribed();
        }
    }

    private static final class Reconciliation {
        final Map<String, Change> changes = new HashMap<>();
        long revision;

        void remove(Change change) {
            if (changes.remove(change.expected.id(), change)) revision++;
        }

        Change pending(Scope scope, VideoAccountClient.ChannelSubscription status) {
            var known = changes.get(scope.channelId);
            if (known != null) return known;
            for (var change : changes.values()) if (change.video.equals(scope.target.video())) return change;
            return status == null ? null : changes.get(status.id());
        }
    }

    private static final class Scope {
        final Target target;
        final AlertDialog dialog;
        final Reconciliation reconciliation;
        final AtomicBoolean retired = new AtomicBoolean();
        boolean busy, confirming;
        VideoAccountClient.ChannelSubscription channel;
        String channelId;
        long revision;
        CharSequence message;
        Change change;
        Scope(Target target, AlertDialog dialog, Reconciliation reconciliation) {
            this.target = target;
            this.dialog = dialog;
            this.reconciliation = reconciliation;
        }
    }

    void open(TvAccounts.Selection owner, String video, View anchor, BooleanSupplier visitRetired,
              BooleanSupplier launcherCurrent, LongSupplier nextCatalogRead,
              BiConsumer<TvAccounts.Selection, Catalog> reconcile) {
        if (active != null || !owner.isCurrent() || visitRetired.getAsBoolean()
                || !launcherCurrent.getAsBoolean() || !HistoryResults.isVideoId(video)) return;
        RECONCILIATIONS.keySet().removeIf(selection -> !selection.isCurrent());
        var dialog = new AlertDialog.Builder(host).setTitle(R.string.tv_channel_options)
                .setMessage(R.string.tv_channel_loading)
                .setNegativeButton(R.string.tv_channel_close, null)
                .setPositiveButton(R.string.tv_channel_recheck, null).create();
        var scope = new Scope(new Target(owner, video, anchor, visitRetired, launcherCurrent, nextCatalogRead, reconcile), dialog,
                RECONCILIATIONS.computeIfAbsent(owner, ignored -> new Reconciliation()));
        active = scope;
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener((window, code, event) -> {
            if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_ESCAPE) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled() && active == scope) close();
            return true;
        });
        dialog.setOnCancelListener(window -> retire(scope));
        dialog.setOnDismissListener(window -> retire(scope));
        scope.message = host.getText(R.string.tv_channel_loading);
        dialog.show();
        var negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        var positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        negative.setNextFocusRightId(positive.getId());
        positive.setNextFocusLeftId(negative.getId());
        negative.setOnClickListener(view -> close());
        positive.setOnClickListener(view -> activate(scope));
        positive.requestFocus();
        submit(scope, null);
    }

    void close() {
        var scope = active;
        if (scope == null) return;
        retire(scope);
        scope.dialog.dismiss();
    }

    private void retire(Scope scope) {
        if (active != scope) return;
        if (scope.change != null) {
            scope.change.write.retireLauncher();
            // Retirement and admission share the transport gate. If retirement won, a queued
            // task can even be dropped when the Activity closes without leaving a locked channel.
            if (!scope.change.write.wasAdmitted()) scope.reconciliation.remove(scope.change);
        }
        scope.retired.set(true);
        active = null;
        var target = scope.target;
        if (target.owner().isCurrent() && target.launcherCurrent().getAsBoolean()) target.launcher().requestFocus();
    }

    private boolean owns(Scope scope) {
        return active == scope && scope.dialog.isShowing() && scope.target.owner().isCurrent()
                && !scope.target.visitRetired().getAsBoolean()
                && scope.target.launcherCurrent().getAsBoolean();
    }

    private void activate(Scope scope) {
        if (!owns(scope) || scope.busy) return;
        if (scope.channel == null || scope.revision != scope.reconciliation.revision
                || scope.reconciliation.pending(scope, scope.channel) != null) {
            scope.confirming = false;
            submit(scope, null);
        } else if (scope.confirming) {
            change(scope, false);
        } else if (scope.channel.subscribed()) {
            scope.confirming = true;
            paint(scope);
            scope.dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        } else {
            change(scope, true);
        }
    }

    private void change(Scope scope, boolean wanted) {
        scope.confirming = false;
        scope.change = new Change(scope.target.video(), scope.channel, wanted);
        scope.reconciliation.changes.put(scope.channel.id(), scope.change);
        scope.reconciliation.revision++;
        submit(scope, scope.change);
    }

    private void submit(Scope scope, Change change) {
        scope.busy = true;
        scope.revision = scope.reconciliation.revision;
        scope.message = host.getText(change == null ? R.string.tv_channel_loading : R.string.tv_channel_updating);
        // After confirming, keep the now-pending action focused, not the affirmative control of a second dialog.
        paint(scope);
        var target = scope.target;
        BooleanSupplier preparing = () -> scope.retired.get() || target.visitRetired().getAsBoolean();
        TvAccounts.WORKER.execute(() -> {
            TvAccounts.AccountRead admitted;
            try { admitted = accounts.prepareRead(target.owner(), preparing); }
            catch (TvAccounts.Failure failure) { admitted = null; }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); admitted = null; }
            var account = admitted;
            host.runOnUiThread(() -> {
                if (!owns(scope) || account == null || !account.isCurrent()) {
                    finish(scope, account, change, null, null);
                    return;
                }
                try { worker.execute(() -> run(scope, account, change)); }
                catch (RejectedExecutionException closed) { finish(scope, account, change, null, null); }
            });
        });
    }

    private void run(Scope scope, TvAccounts.AccountRead account, Change change) {
        var target = scope.target;
        VideoAccountClient.ChannelSubscription result = null;
        Catalog catalog = null;
        try {
            if (change == null) result = account.channelStatus(target.video(), scope.retired::get);
            else result = account.changeChannel(target.video(), change.expected, change.wanted, change.write, target.visitRetired());
        } catch (TvAccounts.Failure failure) { /* Keep unknown distinct from confirmed membership. */ }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        if (change != null && (change.write.wasAdmitted() || result != null) && !Thread.currentThread().isInterrupted()) {
            // Refresh the current subscription catalog even if the original card was detached or the reply was lost.
            // The browse is read-only and never runs for a retired identity/visit or for a canceled preflight.
            try {
                long order = target.nextCatalogRead().getAsLong();
                var page = account.subscriptions(null, null, target.visitRetired());
                if (page != null) catalog = new Catalog(order, page.channels());
            } catch (TvAccounts.Failure failure) { /* Leave the last usable catalog mounted. */ }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        var membership = result;
        var fresh = catalog;
        host.runOnUiThread(() -> finish(scope, account, change, membership, fresh));
    }

    private void finish(Scope scope, TvAccounts.AccountRead account, Change change, VideoAccountClient.ChannelSubscription result,
                        Catalog catalog) {
        var state = scope.reconciliation;
        boolean current = account != null && account.isCurrent();
        // Record the outcome before requiring a live dialog. Session loss may invalidate a
        // response, but cannot erase an admitted write while the verified selection is unchanged.
        if (!scope.target.owner().isCurrent()) RECONCILIATIONS.remove(scope.target.owner());
        if (change != null) {
            scope.change = null;
            if (!change.write.wasAdmitted() || current && change.matches(result)) state.remove(change);
            else {
                change.finished = true;
                state.revision++;
            }
        }
        if (catalog != null && current && !scope.target.visitRetired().getAsBoolean()) {
            scope.target.reconcile().accept(scope.target.owner(), catalog);
        }
        if (!owns(scope)) return;
        scope.busy = false;
        var pending = state.pending(scope, result);
        if (pending != null) scope.channelId = pending.expected.id();
        // A status request overlapping a mutation cannot authorize an action or resolve it,
        // even if the mutation finished before this dialog received the status reply.
        if (!current || change == null && scope.revision != state.revision
                || pending != null && (!pending.finished || !pending.matches(result))) result = null;
        if (result != null) {
            scope.channelId = result.id();
            if (pending != null) state.remove(pending);
            if (change != null || pending != null) {
                scope.message = host.getString(result.subscribed() ? R.string.tv_channel_subscribed
                        : R.string.tv_channel_unsubscribed, result.name());
            } else scope.message = result.name();
        } else scope.message = host.getText(pending == null ? R.string.tv_channel_unavailable
                : R.string.tv_channel_unconfirmed);
        scope.channel = result;
        scope.revision = state.revision;
        paint(scope);
    }

    private void paint(Scope scope) {
        var channel = scope.channel;
        var dialog = scope.dialog;
        dialog.setTitle(scope.confirming ? host.getString(R.string.tv_channel_unsubscribe_question, channel.name())
                : host.getText(R.string.tv_channel_options));
        dialog.setMessage(scope.confirming ? host.getText(R.string.tv_channel_impact) : scope.message);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText(scope.confirming ? android.R.string.cancel : R.string.tv_channel_close);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setText(scope.confirming ? host.getText(R.string.tv_channel_unsubscribe)
                : scope.busy ? scope.message : channel == null ? host.getText(R.string.tv_channel_recheck)
                : host.getString(channel.subscribed() ? R.string.tv_channel_unsubscribe_from : R.string.tv_channel_subscribe,
                        channel.name()));
    }
}
