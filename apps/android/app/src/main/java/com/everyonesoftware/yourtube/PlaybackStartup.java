package com.everyonesoftware.yourtube;

import android.content.Context;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.function.LongSupplier;

/** In-memory measurements for one playback attempt. All calls are on the Activity's UI thread. */
final class PlaybackStartup {
    enum Stage { RESOLVED, ATTACHED, READY, FIRST_FRAME, PLAYING }

    private static final Stage[] STAGES = Stage.values();

    private final boolean online, autoplay;
    private final LongSupplier clock;
    private final long startedAt;
    private final long[] milestones = new long[STAGES.length];
    private long latestMillis;
    private boolean failed;
    private ProgressFlyout flyout;

    PlaybackStartup(boolean online, boolean autoplay) {
        this(online, autoplay, SystemClock::elapsedRealtime);
    }

    PlaybackStartup(boolean online, LongSupplier clock) {
        this(online, true, clock);
    }

    private PlaybackStartup(boolean online, boolean autoplay, LongSupplier clock) {
        this.online = online;
        this.autoplay = autoplay;
        this.clock = clock;
        startedAt = clock.getAsLong();
        Arrays.fill(milestones, -1);
    }

    void mark(Stage stage) {
        if (failed || !includes(stage) || milestoneMillis(stage) >= 0 || !autoplay && !isStarting()) return;
        long measured = sinceStart();
        milestones[stage.ordinal()] = measured;
        latestMillis = measured;
        refresh();
    }

    void failed() {
        if (failed) return;
        // A later playback error must not turn the startup total into watch time.
        latestMillis = elapsedMillis();
        failed = true;
        refresh();
    }

    long milestoneMillis(Stage stage) {
        return milestones[stage.ordinal()];
    }

    long elapsedMillis() {
        return isStarting() ? sinceStart() : latestMillis;
    }

    private long sinceStart() {
        return clock.getAsLong() - startedAt;
    }

    private boolean includes(Stage stage) {
        return (online || stage != Stage.RESOLVED) && (autoplay || stage != Stage.PLAYING);
    }

    private boolean isStarting() {
        return !failed && milestoneMillis(autoplay ? Stage.PLAYING : Stage.READY) < 0;
    }

    void show(View anchor, PhoneTheme.Palette palette, Runnable dismissed) {
        if (flyout != null) return;
        var opening = new ProgressFlyout(anchor, palette);
        opening.refresh();
        if (!opening.window.open(false, () -> {
            opening.body.removeCallbacks(opening.tick);
            if (flyout == opening) flyout = null;
            dismissed.run();
        })) return;
        flyout = opening;
        opening.refresh();
    }

    void dismiss() {
        if (flyout != null) flyout.window.dismiss();
    }

    private void refresh() {
        if (flyout != null) flyout.refresh();
    }

    private static int label(Stage stage) {
        return switch (stage) {
            case RESOLVED -> R.string.playback_progress_resolved;
            case ATTACHED -> R.string.playback_progress_attached;
            case READY -> R.string.playback_progress_ready;
            case FIRST_FRAME -> R.string.playback_progress_first_frame;
            case PLAYING -> R.string.playback_progress_playing;
        };
    }

    private final class ProgressFlyout {
        private final Context context;
        private final PhoneTheme.Palette palette;
        private final PlayerFlyout window;
        private final LinearLayout body;
        private final TextView status;
        private final TextView[] values = new TextView[STAGES.length];
        private final Runnable tick = this::refresh;

        ProgressFlyout(View anchor, PhoneTheme.Palette palette) {
            context = anchor.getContext();
            this.palette = palette;
            window = new PlayerFlyout(anchor, palette, R.string.playback_progress_title, 300);
            body = window.body;
            body.setPaddingRelative(dp(16), dp(8), dp(16), dp(12));
            status = text(14, palette.muted);
            status.setPadding(0, 0, 0, dp(8));
            body.addView(status, new LinearLayout.LayoutParams(-1, -2));

            for (Stage stage : STAGES) {
                if (!includes(stage)) continue;
                LinearLayout row = new LinearLayout(context);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBaselineAligned(false);
                row.setMinimumHeight(dp(30));
                TextView name = text(15, palette.text);
                name.setText(label(stage));
                name.setPaddingRelative(0, dp(4), dp(12), dp(4));
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                TextView value = text(15, palette.muted);
                value.setGravity(Gravity.END);
                row.addView(value, new LinearLayout.LayoutParams(-2, -2));
                values[stage.ordinal()] = value;
                body.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
        }

        private void refresh() {
            body.removeCallbacks(tick);
            int state = failed ? R.string.playback_progress_failed
                    : isStarting() ? R.string.playback_progress_starting
                    : autoplay ? R.string.playback_progress_started : R.string.playback_progress_prepared;
            setText(status, context.getString(state, seconds(elapsedMillis())));
            for (Stage stage : STAGES) {
                TextView value = values[stage.ordinal()];
                if (value == null) continue;
                long observed = milestoneMillis(stage);
                if (observed < 0) {
                    setText(value, context.getString(R.string.playback_progress_unmeasured));
                    value.setContentDescription(context.getString(R.string.playback_progress_not_reached));
                } else {
                    setText(value, seconds(observed));
                    value.setTextColor(palette.accent);
                    value.setContentDescription(null);
                }
            }
            if (window.isShowing() && isStarting()) body.postDelayed(tick, 200);
        }

        private void setText(TextView view, String text) {
            if (!text.contentEquals(view.getText())) view.setText(text);
        }

        private String seconds(long millis) {
            return context.getString(R.string.playback_progress_seconds, millis / 1_000.0);
        }

        private TextView text(int size, int color) {
            TextView label = new TextView(context);
            label.setTextSize(size);
            label.setTextColor(color);
            return label;
        }

        private int dp(int value) { return PhoneTheme.dp(body, value); }
    }
}