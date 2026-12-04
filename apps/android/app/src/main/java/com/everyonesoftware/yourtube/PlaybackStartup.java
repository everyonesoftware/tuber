package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.function.LongSupplier;

/** In-memory measurements for one playback attempt. All calls are on the Activity's UI thread. */
final class PlaybackStartup {
    enum Stage { RESOLVED, ATTACHED, READY, FIRST_FRAME, PLAYING }

    private static final Stage[] STAGES = Stage.values();
    private static final int SURFACE = 0xff22291f;
    private static final int TEXT = 0xfff2f1e4;
    private static final int MUTED = 0xffc5cbba;
    private static final int ACCENT = 0xffc8df9f;

    private final boolean online, autoplay;
    private final LongSupplier clock;
    private final long startedAt;
    private final long[] milestones = new long[STAGES.length];
    private long latestMillis;
    private boolean failed;
    private Sheet sheet;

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

    void show(Activity activity, View anchor) {
        if (activity.isFinishing() || activity.isDestroyed() || !anchor.isAttachedToWindow()) return;
        if (sheet != null && sheet.dialog.isShowing()) return;
        Sheet opening = new Sheet(activity);
        sheet = opening;
        opening.dialog.setOnDismissListener(ignored -> {
            opening.stopRefreshing();
            if (sheet == opening) sheet = null;
        });
        opening.show();
    }

    boolean dismiss() {
        if (sheet == null) return false;
        Sheet closing = sheet;
        sheet = null;
        closing.stopRefreshing();
        boolean handled = closing.dialog.isShowing();
        closing.dialog.dismiss();
        return handled;
    }

    private void refresh() {
        if (sheet != null) sheet.refresh();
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

    private final class Sheet {
        private final Activity activity;
        private final Dialog dialog;
        private final LinearLayout body;
        private final TextView status;
        private final TextView[] values = new TextView[STAGES.length];
        private final Runnable tick = this::refresh;

        Sheet(Activity activity) {
            this.activity = activity;
            dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar);
            dialog.setTitle(R.string.playback_progress_title);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(true);

            ScrollView scroll = new ScrollView(activity);
            scroll.setClipToPadding(false);
            body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPaddingRelative(dp(24), dp(16), dp(24), dp(16));
            GradientDrawable background = new GradientDrawable();
            float radius = dp(24);
            background.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
            background.setColor(SURFACE);
            scroll.setBackground(background);
            scroll.addView(body);
            dialog.setContentView(scroll);

            TextView title = text(22, TEXT);
            title.setText(R.string.playback_progress_title);
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) title.setAccessibilityHeading(true);
            body.addView(title);

            status = text(14, MUTED);
            status.setPadding(0, dp(4), 0, dp(8));
            body.addView(status);

            for (Stage stage : STAGES) {
                if (!includes(stage)) continue;
                LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBaselineAligned(false);
                row.setMinimumHeight(dp(30));
                TextView name = text(15, TEXT);
                name.setText(label(stage));
                name.setPaddingRelative(0, dp(4), dp(12), dp(4));
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                TextView value = text(15, MUTED);
                value.setGravity(Gravity.END);
                row.addView(value, new LinearLayout.LayoutParams(-2, -2));
                values[stage.ordinal()] = value;
                body.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
        }

        private void show() {
            Window window = dialog.getWindow();
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
            dialog.show();
            refresh();
        }

        private void refresh() {
            stopRefreshing();
            if (!dialog.isShowing()) return;
            int state = failed ? R.string.playback_progress_failed
                    : isStarting() ? R.string.playback_progress_starting
                    : autoplay ? R.string.playback_progress_started : R.string.playback_progress_prepared;
            setText(status, activity.getString(state, seconds(elapsedMillis())));
            for (Stage stage : STAGES) {
                TextView value = values[stage.ordinal()];
                if (value == null) continue;
                long observed = milestoneMillis(stage);
                if (observed < 0) {
                    setText(value, activity.getString(R.string.playback_progress_unmeasured));
                    value.setContentDescription(activity.getString(R.string.playback_progress_not_reached));
                } else {
                    setText(value, seconds(observed));
                    value.setTextColor(ACCENT);
                    value.setContentDescription(null);
                }
            }
            if (isStarting()) body.postDelayed(tick, 200);
        }

        private void stopRefreshing() {
            body.removeCallbacks(tick);
        }

        private void setText(TextView view, String text) {
            if (!text.contentEquals(view.getText())) view.setText(text);
        }

        private String seconds(long millis) {
            return activity.getString(R.string.playback_progress_seconds, millis / 1_000.0);
        }

        private TextView text(int size, int color) {
            TextView label = new TextView(activity);
            label.setTextSize(size);
            label.setTextColor(color);
            return label;
        }

        private int dp(int value) {
            return Math.round(value * activity.getResources().getDisplayMetrics().density);
        }
    }
}
