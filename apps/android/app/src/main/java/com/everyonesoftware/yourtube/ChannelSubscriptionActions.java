package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.util.function.Consumer;

/** Owns the explicit channel action on a watch visit or a single native card-menu opening. */
final class ChannelSubscriptionActions {
    private final Activity activity;
    private final SignInModel model;
    private final PhoneTheme theme;
    private final VideoAccountClient client;
    private final Button watchButton;
    private final Runnable bylineChanged;
    private Scope watch, card, writing;

    private final class Scope implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        final YouTubeAuth.Video video;
        final YouTubeAuth.Identity identity;
        final View anchor;
        final Button action;
        final boolean watching;
        volatile boolean retired;
        boolean loading, uncertain;
        VideoAccountClient.ChannelSubscription channel;
        VideoAccountClient.SubscriptionWrite write;
        ViewTreeObserver cardTree;
        final Rect visibleBounds = new Rect();
        PlayerFlyout popup;
        AlertDialog confirmation;

        Scope(YouTubeAuth.Video video, YouTubeAuth.Identity identity, View anchor, Button action, boolean watching) {
            this.video = video;
            this.identity = identity;
            this.anchor = anchor;
            this.action = action;
            this.watching = watching;
        }

        @Override public void onViewAttachedToWindow(View view) { }
        @Override public void onViewDetachedFromWindow(View view) { retire(this); }
        @Override public boolean onPreDraw() {
            if (!anchorVisible()) retire(this);
            return true;
        }

        boolean anchorVisible() {
            return anchor.isAttachedToWindow() && anchor.isShown() && (watching || anchor.getGlobalVisibleRect(visibleBounds));
        }
    }

    ChannelSubscriptionActions(Activity activity, SignInModel model, PhoneTheme theme, VideoAccountClient client,
                               Button watchButton, Runnable bylineChanged) {
        this.activity = activity;
        this.model = model;
        this.theme = theme;
        this.client = client;
        this.watchButton = watchButton;
        this.bylineChanged = bylineChanged;
        style(watchButton);
        watchButton.setOnClickListener(v -> { if (watch != null) activate(watch); });
    }

    void renderWatch(YouTubeAuth.Video video, YouTubeAuth.Identity identity) {
        if (watch != null && (watch.video != video || watch.identity != identity)) retire(watch);
        if (client != null && watch == null && video != null && identity != null) {
            watch = new Scope(video, identity, watchButton, watchButton, true);
            read(watch, false);
        }
    }

    String watchChannelName() { return watch == null || watch.channel == null ? null : watch.channel.name(); }

    void openCard(View anchor, YouTubeAuth.Video video) {
        if (model.selected == null || !HistoryResults.isVideoId(video.videoId()) || !anchor.isAttachedToWindow() || !anchor.isShown()) return;
        clearCard();
        var opening = new PlayerFlyout(anchor, theme.current(), R.string.card_subscription_more, 230);
        var action = new Button(activity);
        action.setTag("cardSubscriptionAction");
        style(action);
        var scope = new Scope(video, model.selected, anchor, action, false);
        card = scope;
        scope.popup = opening;
        anchor.addOnAttachStateChangeListener(scope);
        scope.cardTree = anchor.getViewTreeObserver();
        scope.cardTree.addOnPreDrawListener(scope);
        action.setOnClickListener(v -> activate(scope));
        opening.body.addView(action, new LinearLayout.LayoutParams(-1, -2));
        scope.loading = client != null;
        paint(scope);
        if (!opening.open(false, () -> { if (scope.popup == opening) retire(scope); })) {
            retire(scope);
            return;
        }
        if (client != null) read(scope, true);
    }

    void clearCard() { if (card != null) retire(card); }
    void clearWatch() { if (watch != null) retire(watch); }
    void retireOldCard() { if (card != null && card.identity != model.selected) retire(card); }
    void presenterChanged() {
        clearCard();
        if (watch != null && watch.confirmation != null) watch.confirmation.cancel();
    }

    private void retire(Scope scope) {
        if (scope.write != null) scope.write.retireLauncher();
        scope.retired = true;
        // A credential/identity transition can suppress delivery entirely. Do not leave the UI locked.
        if (writing == scope) writing = null;
        if (scope.watching) {
            if (watch == scope) watch = null;
            watchButton.setVisibility(View.GONE);
            bylineChanged.run();
        } else {
            if (card == scope) card = null;
            scope.anchor.removeOnAttachStateChangeListener(scope);
            if (scope.cardTree != null && scope.cardTree.isAlive()) scope.cardTree.removeOnPreDrawListener(scope);
            dismissPopup(scope);
        }
        if (scope.confirmation != null) scope.confirmation.dismiss();
    }

    private boolean owns(Scope scope) {
        return !scope.retired && scope.identity == model.selected && (scope.watching ? watch == scope : card == scope);
    }

    private void activate(Scope scope) {
        if (!owns(scope) || !scope.anchorVisible() || scope.loading || writing != null || scope.confirmation != null) return;
        var channel = scope.channel;
        if (channel == null) {
            if (scope.uncertain) read(scope, true);
        } else if (channel.subscribed()) confirm(scope, channel);
        else change(scope, channel, true);
    }

    private void read(Scope scope, boolean explicit) {
        scope.loading = true;
        paint(scope);
        model.runVideoAction(scope.identity, () -> scope.retired, explicit,
                (session, retired) -> client.readSubscription(session, scope.identity, scope.video.videoId(), retired), result -> {
                    if (!owns(scope)) return;
                    scope.loading = false;
                    scope.channel = result;
                    if (result != null) scope.uncertain = false;
                    paint(scope);
                    if (scope.popup != null) scope.popup.resize();
                });
    }

    private void confirm(Scope scope, VideoAccountClient.ChannelSubscription channel) {
        dismissPopup(scope);
        var dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.channel_subscription_confirm, channel.name()))
                .setMessage(R.string.channel_subscription_impact)
                .setNegativeButton(R.string.channel_subscription_cancel, null)
                .setPositiveButton(R.string.channel_unsubscribe, (ignored, which) -> {
                    if (scope.confirmation != null && owns(scope) && scope.anchorVisible() && scope.channel == channel)
                        change(scope, channel, false);
                }).create();
        scope.confirmation = dialog;
        dialog.setOnKeyListener((ignored, key, event) -> {
            if (key != KeyEvent.KEYCODE_ESCAPE) return false;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) dialog.cancel();
            return true;
        });
        dialog.setOnDismissListener(ignored -> {
            if (scope.confirmation == dialog) scope.confirmation = null;
            if (!owns(scope)) return;
            if (!scope.anchor.isInTouchMode() && scope.anchor.isShown()) scope.anchor.requestFocus();
            if (!scope.watching && writing != scope) retire(scope);
        });
        dialog.show();
        var cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        cancel.setTag("cancelChannelUnsubscribe");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTag("confirmChannelUnsubscribe");
        cancel.requestFocus();
    }

    private void change(Scope scope, VideoAccountClient.ChannelSubscription expected, boolean want) {
        if (!owns(scope) || !scope.anchorVisible() || writing != null) return;
        dismissPopup(scope);
        var write = new VideoAccountClient.SubscriptionWrite();
        scope.write = write;
        writing = scope;
        paint(scope);
        model.runChannelSubscriptionWrite(scope.identity, write,
                (session, retired) -> client.changeSubscription(session, scope.identity, scope.video.videoId(), expected, want, retired, write), result -> {
                    if (writing == scope) writing = null;
                    if (!owns(scope)) return;
                    scope.write = null;
                    scope.channel = result;
                    scope.uncertain = result == null;
                    if (scope.watching) paint(scope);
                    else {
                        if (result == null) Toast.makeText(activity, R.string.channel_subscription_unconfirmed, Toast.LENGTH_SHORT).show();
                        retire(scope);
                    }
                });
    }

    private static void dismissPopup(Scope scope) {
        var popup = scope.popup;
        scope.popup = null; // A confirmation or an explicit mutation may take ownership of this opening.
        if (popup != null) popup.dismiss();
    }

    private void paint(Scope scope) {
        boolean pending = writing == scope;
        var channel = scope.channel;
        int label = pending ? R.string.playback_action_working : scope.loading ? R.string.channel_subscription_loading
                : channel == null ? scope.uncertain ? R.string.channel_subscription_recheck : R.string.channel_subscription_unavailable
                : !channel.subscribed() ? R.string.channel_subscribe : scope.watching ? R.string.channel_subscribed : R.string.channel_unsubscribe;
        scope.action.setText(label);
        scope.action.setContentDescription(!pending && channel != null ? activity.getString(!channel.subscribed()
                ? R.string.channel_subscribe_to : scope.watching ? R.string.channel_subscribed_to : R.string.channel_unsubscribe_from, channel.name()) : null);
        scope.action.setEnabled(!scope.loading && !pending && (channel != null || scope.uncertain));
        if (scope.watching) {
            scope.action.setVisibility(channel != null || scope.uncertain || pending ? View.VISIBLE : View.GONE);
            bylineChanged.run();
        }
    }

    private void style(Button button) {
        button.setAllCaps(false);
        button.setMinHeight(PhoneTheme.dp(button, 48));
        theme.bind(button, p -> PhoneTheme.styleAction(button, p, false));
    }
}
