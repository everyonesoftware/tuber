package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.core.view.ViewCompat;

/** Owns the explicit channel action on a watch visit or a single native card-menu opening. */
final class ChannelSubscriptionActions {
    private final Activity activity;
    private final SignInModel model;
    private final PhoneTheme theme;
    private final VideoAccountClient client;
    private final ImageButton portraitButton, dockButton;
    private final SubscriptionGlyph portraitGlyph, dockGlyph;
    private final Runnable bylineChanged;
    private final Runnable onWatchDismiss;
    private boolean watchVisible, docked;
    private Scope watch, card, writing;

    private final class Scope implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        final YouTubeAuth.Video video;
        final YouTubeAuth.Identity identity;
        final View anchor;
        final Button action;
        final boolean watching;
        volatile boolean retired;
        boolean loading, uncertain;
        long workingSince = -1;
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
            return anchor.isAttachedToWindow() && anchor.isShown() && anchor.getGlobalVisibleRect(visibleBounds);
        }
    }

    ChannelSubscriptionActions(Activity activity, SignInModel model, PhoneTheme theme, VideoAccountClient client,
                               ImageButton portraitButton, ImageButton dockButton, Runnable bylineChanged,
                               Runnable onWatchDismiss) {
        this.activity = activity;
        this.model = model;
        this.theme = theme;
        this.client = client;
        this.portraitButton = portraitButton;
        this.dockButton = dockButton;
        this.bylineChanged = bylineChanged;
        this.onWatchDismiss = onWatchDismiss;
        portraitGlyph = SubscriptionGlyph.attach(portraitButton);
        dockGlyph = SubscriptionGlyph.attach(dockButton);
        portraitButton.setOnClickListener(this::activateWatch);
        theme.bind(portraitButton, p -> { if (watch != null) paintWatch(watch); });
    }

    void renderWatch(YouTubeAuth.Video video, YouTubeAuth.Identity identity, boolean visible, boolean docked) {
        watchVisible = visible;
        this.docked = docked;
        if (watch != null && (watch.video != video || watch.identity != identity)) retire(watch);
        if (visible && client != null && watch == null && video != null && identity != null) {
            watch = new Scope(video, identity, null, null, true);
            read(watch, false);
        } else if (watch != null) paintWatch(watch);
    }

    void activateWatch(View source) {
        if (watch != null) activate(watch, source);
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
        action.setOnClickListener(v -> activate(scope, anchor));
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
        if (watch != null && watch.confirmation != null) {
            var closing = watch.confirmation;
            watch.confirmation = null;
            closing.cancel();
        }
    }

    private void retire(Scope scope) {
        if (scope.write != null) scope.write.retireLauncher();
        scope.retired = true;
        // A credential/identity transition can suppress delivery entirely. Do not leave the UI locked.
        if (writing == scope) writing = null;
        if (scope.watching) {
            if (watch == scope) watch = null;
            scope.workingSince = -1;
            scope.channel = null;
            scope.uncertain = false;
            paintWatch(scope);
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

    private boolean launcherVisible(Scope scope, View launcher) {
        return scope.watching ? watchVisible && launcher == (docked ? dockButton : portraitButton)
                && launcher.isAttachedToWindow() && launcher.isShown() : scope.anchorVisible();
    }

    private void activate(Scope scope, View launcher) {
        if (!owns(scope) || !launcherVisible(scope, launcher) || scope.loading || writing != null || scope.confirmation != null) return;
        var channel = scope.channel;
        if (channel == null) {
            if (scope.uncertain) read(scope, true);
        } else if (channel.subscribed()) confirm(scope, channel, launcher);
        else change(scope, channel, true, launcher);
        if (scope.watching && scope.confirmation == null) onWatchDismiss.run();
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

    private void confirm(Scope scope, VideoAccountClient.ChannelSubscription channel, View launcher) {
        dismissPopup(scope);
        var dialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.channel_subscription_confirm, channel.name()))
                .setMessage(R.string.channel_subscription_impact)
                .setNegativeButton(R.string.channel_subscription_cancel, null)
                .setPositiveButton(R.string.channel_unsubscribe, (ignored, which) -> {
                    if (scope.confirmation == ignored && scope.confirmation.isShowing()
                            && owns(scope) && launcherVisible(scope, launcher) && scope.channel == channel)
                        change(scope, channel, false, launcher);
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
            if (!launcher.isInTouchMode() && launcherVisible(scope, launcher)) launcher.requestFocus();
            if (scope.watching) onWatchDismiss.run();
            if (!scope.watching && writing != scope) retire(scope);
        });
        dialog.show();
        var cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        cancel.setTag("cancelChannelUnsubscribe");
        cancel.setFocusableInTouchMode(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTag("confirmChannelUnsubscribe");
        cancel.requestFocus();
    }

    private void change(Scope scope, VideoAccountClient.ChannelSubscription expected, boolean want, View launcher) {
        if (!owns(scope) || !launcherVisible(scope, launcher) || writing != null) return;
        dismissPopup(scope);
        var write = new VideoAccountClient.SubscriptionWrite();
        scope.write = write;
        writing = scope;
        if (scope.watching) scope.workingSince = SystemClock.uptimeMillis();
        paint(scope);
        model.runChannelSubscriptionWrite(scope.identity, write,
                (session, retired) -> client.changeSubscription(session, scope.identity, scope.video.videoId(), expected, want, retired, write), result -> {
                    if (writing == scope) writing = null;
                    if (!owns(scope)) return;
                    scope.write = null;
                    scope.workingSince = -1;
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
        if (scope.watching) {
            paintWatch(scope);
            bylineChanged.run();
            return;
        }
        boolean pending = writing == scope;
        var channel = scope.channel;
        int label = pending ? R.string.playback_action_working : scope.loading ? R.string.channel_subscription_loading
                : channel == null ? scope.uncertain ? R.string.channel_subscription_recheck : R.string.channel_subscription_unavailable
                : !channel.subscribed() ? R.string.channel_subscribe : R.string.channel_unsubscribe;
        scope.action.setText(label);
        scope.action.setContentDescription(!pending && channel != null ? activity.getString(!channel.subscribed()
                ? R.string.channel_subscribe_to : R.string.channel_unsubscribe_from, channel.name()) : null);
        scope.action.setEnabled(!scope.loading && !pending && (channel != null || scope.uncertain));
    }

    private void paintWatch(Scope scope) {
        var p = theme.current();
        var channel = scope.channel;
        boolean pending = writing == scope;
        boolean subscribed = channel != null && channel.subscribed();
        int state = pending ? R.string.playback_action_working : scope.loading ? R.string.channel_subscription_loading
                : channel == null ? R.string.playback_action_unknown
                : subscribed ? R.string.channel_subscribed : R.string.channel_not_subscribed;
        CharSequence label = channel == null ? activity.getText(R.string.channel_subscription_recheck)
                : activity.getString(subscribed ? R.string.channel_unsubscribe_from : R.string.channel_subscribe_to, channel.name());
        portraitGlyph.setState(p.text, p.accent, p.background, subscribed, scope.workingSince);
        dockGlyph.setState(Color.WHITE, p.accent, p.background, subscribed, scope.workingSince);
        for (ImageButton button : new ImageButton[]{portraitButton, dockButton}) {
            button.setContentDescription(label);
            button.setTooltipText(label);
            ViewCompat.setStateDescription(button, activity.getText(state));
            // Keep keyboard focus during readback. Activation itself rejects every busy action.
            button.setEnabled(channel != null || scope.uncertain);
            button.setVisibility(!scope.retired && watchVisible && button == (docked ? dockButton : portraitButton)
                    && (channel != null || scope.uncertain || pending) ? View.VISIBLE : View.GONE);
        }
    }

    private void style(Button button) {
        button.setAllCaps(false);
        button.setMinHeight(PhoneTheme.dp(button, 48));
        theme.bind(button, p -> PhoneTheme.styleAction(button, p, false));
    }
}
