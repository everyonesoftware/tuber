package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ImageButton;
import androidx.core.view.ViewCompat;

/** Owns the explicit channel action for the current watch visit. */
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
    private Scope watch, writing;

    private static final class Scope {
        final YouTubeAuth.Video video;
        final YouTubeAuth.Identity identity;
        volatile boolean retired;
        boolean loading, uncertain;
        long workingSince = -1;
        VideoAccountClient.ChannelSubscription channel;
        VideoAccountClient.SubscriptionWrite write;
        AlertDialog confirmation;

        Scope(YouTubeAuth.Video video, YouTubeAuth.Identity identity) {
            this.video = video;
            this.identity = identity;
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
            watch = new Scope(video, identity);
            read(watch, false);
        } else if (watch != null) paintWatch(watch);
    }

    void activateWatch(View source) {
        if (watch != null) activate(watch, source);
    }
    String watchChannelName() { return watch == null || watch.channel == null ? null : watch.channel.name(); }

    void clearWatch() { if (watch != null) retire(watch); }
    void presenterChanged() {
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
        if (watch == scope) watch = null;
        scope.workingSince = -1;
        scope.channel = null;
        scope.uncertain = false;
        paint(scope);
        if (scope.confirmation != null) scope.confirmation.dismiss();
    }

    private boolean owns(Scope scope) {
        return !scope.retired && scope.identity == model.selected && watch == scope;
    }

    private boolean launcherVisible(Scope scope, View launcher) {
        return watchVisible && launcher == (docked ? dockButton : portraitButton)
                && launcher.isAttachedToWindow() && launcher.isShown();
    }

    private void activate(Scope scope, View launcher) {
        if (!owns(scope) || !launcherVisible(scope, launcher) || scope.loading || writing != null || scope.confirmation != null) return;
        var channel = scope.channel;
        if (channel == null) {
            if (scope.uncertain) read(scope, true);
        } else if (channel.subscribed()) confirm(scope, channel, launcher);
        else change(scope, channel, true, launcher);
        if (scope.confirmation == null) onWatchDismiss.run();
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
                });
    }

    private void confirm(Scope scope, VideoAccountClient.ChannelSubscription channel, View launcher) {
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
            onWatchDismiss.run();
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
        var write = new VideoAccountClient.SubscriptionWrite();
        scope.write = write;
        writing = scope;
        scope.workingSince = SystemClock.uptimeMillis();
        paint(scope);
        model.runChannelSubscriptionWrite(scope.identity, write,
                (session, retired) -> client.changeSubscription(session, scope.identity, scope.video.videoId(), expected, want, retired, write), result -> {
                    if (writing == scope) writing = null;
                    if (!owns(scope)) return;
                    scope.write = null;
                    scope.workingSince = -1;
                    scope.channel = result;
                    scope.uncertain = result == null;
                    paint(scope);
                });
    }

    private void paint(Scope scope) {
        paintWatch(scope);
        bylineChanged.run();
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
}
