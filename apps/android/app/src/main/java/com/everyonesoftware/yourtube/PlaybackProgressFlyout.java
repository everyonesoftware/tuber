package com.everyonesoftware.yourtube;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.EnumMap;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Anchored startup checklist. The clipboard is built from measurements, never from rendered UI. */
final class PlaybackProgressFlyout {
    private static final int ERROR_COLOR = 0xffffb4ab;
    private enum State {
        DONE("✓", R.string.playback_progress_complete), RUNNING("◷", R.string.playback_progress_in_progress),
        FAILED("!", R.string.playback_progress_step_failed), WAITING("·", R.string.playback_progress_not_reached),
        UNMEASURED("·", R.string.playback_progress_not_measured);
        final String mark;
        final int label;
        State(String mark, int label) { this.mark = mark; this.label = label; }
    }
    private record Measure(long millis, State state) {}

    private final PlaybackStartup startup;
    private final PlayerFlyout window;
    private final Context context;
    private final PhoneTheme.Palette palette;
    private final TextView status, total, counts, tracks, copyError;
    private final LinearLayout branch;
    private final Button copy, retryButton;
    private final BooleanSupplier canRetry;
    private final EnumMap<PlaybackStartup.Stage, Row> milestones = new EnumMap<>(PlaybackStartup.Stage.class);
    private final EnumMap<StreamDiscovery.Step, Row> steps = new EnumMap<>(StreamDiscovery.Step.class);
    private final Runnable tick = this::refresh;

    PlaybackProgressFlyout(PlaybackStartup startup, View anchor, PhoneTheme.Palette palette,
            BooleanSupplier canRetry, Runnable retry) {
        this.startup = startup;
        this.context = anchor.getContext();
        this.palette = palette;
        this.canRetry = canRetry;
        window = new PlayerFlyout(anchor, palette, R.string.playback_progress_title, 328, true);
        window.body.setPaddingRelative(dp(8), dp(4), dp(8), dp(6));
        total = text(13, palette.accent);
        total.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        total.setPaddingRelative(dp(4), dp(4), dp(4), 0);
        window.titleRow.addView(total);
        status = caption(window.header, 14, 0);
        caption(window.body, 11, R.string.playback_progress_milestones);
        branch = new LinearLayout(context);
        branch.setOrientation(LinearLayout.VERTICAL);
        branch.setPaddingRelative(dp(8), dp(2), dp(2), dp(4));
        for (var stage : PlaybackStartup.Stage.values()) {
            if (!startup.includes(stage)) continue;
            boolean disclose = stage == PlaybackStartup.Stage.RESOLVED;
            var row = new Row(PlaybackStartup.label(stage), 14, disclose);
            milestones.put(stage, row);
            window.body.addView(row.layout);
            if (disclose) window.body.addView(branch);
        }
        caption(branch, 11, R.string.playback_progress_step_time);
        for (var step : StreamDiscovery.Step.values()) {
            var row = new Row(label(step), 12, false);
            steps.put(step, row);
            branch.addView(row.layout);
        }
        counts = caption(branch, 12, 0);
        tracks = caption(branch, 12, 0);
        counts.setPaddingRelative(dp(25), dp(3), dp(4), 0);
        tracks.setPaddingRelative(dp(25), 0, dp(4), dp(4));
        branch.setVisibility(startup.discoveryExpanded ? View.VISIBLE : View.GONE);

        var actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPaddingRelative(dp(8), dp(4), dp(8), dp(8));
        window.footer.addView(actions);
        copy = action(R.string.playback_progress_copy, false);
        actions.addView(copy, new LinearLayout.LayoutParams(-2, -2));
        copy.setOnClickListener(view -> copySummary());
        retryButton = action(R.string.playback_progress_retry, true);
        var size = new LinearLayout.LayoutParams(0, -2, 1);
        size.setMarginStart(dp(6));
        actions.addView(retryButton, size);
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(view -> { if (window.isShowing() && canRetry.getAsBoolean()) retry.run(); });
        copyError = caption(window.footer, 12, R.string.playback_progress_copy_failed);
        copyError.setTextColor(ERROR_COLOR);
        copyError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        copyError.setVisibility(View.GONE);
    }

    boolean open(Runnable dismissed) {
        refresh();
        if (!window.open(false, () -> {
            window.body.removeCallbacks(tick);
            dismissed.run();
        })) return false;
        if (startup.isStarting()) window.body.postDelayed(tick, 200);
        return true;
    }

    void dismiss() { window.dismiss(); }

    void refresh() {
        window.body.removeCallbacks(tick);
        long elapsed = startup.totalMillis();
        var discovery = startup.discovery(elapsed);
        int message = startup.resultLabel(discovery);
        setText(status, context.getString(message));
        status.setTextColor(startup.failedToStart() ? ERROR_COLOR : palette.muted);
        setText(total, context.getString(message == R.string.playback_progress_started
                ? R.string.playback_progress_to_start : R.string.playback_progress_elapsed, seconds(elapsed)));
        for (var entry : milestones.entrySet()) entry.getValue().render(milestone(entry.getKey(), elapsed));
        for (var entry : steps.entrySet()) entry.getValue().render(step(entry.getKey(), discovery));
        var observed = discovery == null ? null : discovery.counts;
        int visibility = observed == null ? View.GONE : View.VISIBLE;
        boolean resized = counts.getVisibility() != visibility;
        counts.setVisibility(visibility);
        tracks.setVisibility(visibility);
        if (observed != null) {
            setText(counts, formatCount(observed));
            setText(tracks, formatTracks(observed));
        }
        int retryVisibility = canRetry.getAsBoolean() ? View.VISIBLE : View.GONE;
        boolean retryChanged = retryButton.getVisibility() != retryVisibility;
        if (retryChanged) {
            retryButton.setVisibility(retryVisibility);
            copy.setLayoutParams(new LinearLayout.LayoutParams(retryVisibility == View.VISIBLE ? 0 : -2, -2,
                    retryVisibility == View.VISIBLE ? 1 : 0));
        }
        if (retryChanged || resized && startup.discoveryExpanded) window.resize();
        if (window.isShowing() && startup.isStarting()) window.body.postDelayed(tick, 200);
    }

    private Measure milestone(PlaybackStartup.Stage stage, long elapsed) {
        long time = startup.milestoneMillis(stage);
        if (time >= 0) return new Measure(time, State.DONE);
        if (stage == startup.pendingStage()) return new Measure(elapsed, activeState());
        return new Measure(-1, startup.failedToStart() ? State.WAITING : State.UNMEASURED);
    }

    private Measure step(StreamDiscovery.Step step, StreamDiscovery.Snapshot discovery) {
        if (discovery != null) {
            long time = discovery.duration(step);
            if (step == discovery.active) return new Measure(time, activeState());
            if (time >= 0) return new Measure(time, State.DONE);
            if (discovery.active != null && step.ordinal() > discovery.active.ordinal()) return new Measure(-1, State.WAITING);
        }
        return new Measure(-1, State.UNMEASURED);
    }

    private State activeState() { return startup.failedToStart() ? State.FAILED : State.RUNNING; }

    private void copySummary() {
        if (!window.isShowing()) return;
        var clipboard = context.getSystemService(ClipboardManager.class);
        String title = context.getString(R.string.playback_progress_summary_title);
        var clip = ClipData.newPlainText(title, summary(title));
        var extras = new PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        if (clipboard != null) {
            try {
                clipboard.setPrimaryClip(clip);
                if (copyError.getVisibility() == View.VISIBLE) {
                    copyError.setVisibility(View.GONE);
                    window.resize();
                }
                window.footer.announceForAccessibility(context.getString(R.string.playback_progress_copied));
                return;
            } catch (SecurityException ignored) { /* Keep the summary available for explicit retry. */ }
        }
        copyError.setVisibility(View.VISIBLE);
        window.resize();
    }

    private String summary(String title) {
        long elapsed = startup.totalMillis();
        var discovery = startup.discovery(elapsed);
        String totalText = invariantSeconds(elapsed);
        if (startup.isStarting()) totalText = context.getString(R.string.playback_progress_step_status,
                totalText, context.getString(State.RUNNING.label));
        var text = new StringBuilder(title).append('\n')
                .append(context.getString(R.string.playback_progress_summary_result, context.getString(startup.resultLabel(discovery))))
                .append('\n').append(context.getString(R.string.playback_progress_summary_total, totalText))
                .append("\n\n").append(context.getString(R.string.playback_progress_milestones));
        for (var stage : milestones.keySet()) append(text, PlaybackStartup.label(stage), milestone(stage, elapsed), "");
        if (discovery != null) {
            text.append("\n\n").append(context.getString(R.string.playback_progress_discovery));
            for (var step : steps.keySet()) append(text, label(step), step(step, discovery), "  ");
            if (discovery.counts != null) text.append("\n  ").append(formatCount(discovery.counts))
                    .append("\n  ").append(formatTracks(discovery.counts));
        }
        return text.toString();
    }

    private void append(StringBuilder text, int label, Measure measure, String indent) {
        text.append('\n').append(indent).append(context.getString(R.string.playback_progress_summary_line,
                context.getString(label), describe(measure, true)));
    }

    private String describe(Measure measure, boolean invariant) {
        if (measure.millis < 0) return context.getString(measure.state.label);
        String value = invariant ? invariantSeconds(measure.millis) : seconds(measure.millis);
        return measure.state == State.DONE ? value : context.getString(R.string.playback_progress_step_status,
                value, context.getString(measure.state.label));
    }

    private String formatCount(StreamDiscovery.Counts stats) { return context.getString(R.string.playback_progress_formats, stats.inspected()); }
    private String formatTracks(StreamDiscovery.Counts stats) { return context.getString(R.string.playback_progress_tracks, stats.video(), stats.audio()); }
    private String seconds(long millis) { return context.getString(R.string.playback_progress_seconds, millis / 1_000.0); }
    private String invariantSeconds(long millis) { return String.format(Locale.ROOT, context.getString(R.string.playback_progress_seconds), millis / 1_000.0); }
    private int dp(int n) { return PhoneTheme.dp(window.body, n); }

    private static int label(StreamDiscovery.Step step) {
        return switch (step) {
            case STREAM_LIST -> R.string.playback_progress_stream_list;
            case COMPATIBLE_TRACKS -> R.string.playback_progress_compatible;
            case MEDIA_SOURCE -> R.string.playback_progress_source;
        };
    }

    private Button action(int label, boolean primary) {
        var button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPaddingRelative(dp(10), dp(4), dp(10), dp(4));
        PhoneTheme.styleAction(button, palette, primary);
        return button;
    }

    private TextView caption(LinearLayout parent, int size, int label) {
        var result = text(size, palette.muted);
        if (label != 0) result.setText(label);
        result.setPaddingRelative(dp(4), dp(1), dp(4), dp(4));
        parent.addView(result, new LinearLayout.LayoutParams(-1, -2));
        return result;
    }

    private TextView text(int size, int color) {
        var view = new TextView(context);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private static void setText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private final class Row {
        final LinearLayout layout;
        final TextView mark, value, arrow;
        private final boolean disclosure;
        private Measure measure = new Measure(-1, State.UNMEASURED);

        Row(int label, int size, boolean disclosure) {
            this.disclosure = disclosure;
            layout = new LinearLayout(context);
            layout.setGravity(Gravity.CENTER_VERTICAL);
            layout.setBaselineAligned(false);
            layout.setMinimumHeight(dp(disclosure ? 48 : size == 12 ? 29 : 34));
            layout.setPaddingRelative(dp(6), dp(2), dp(6), dp(2));
            mark = text(14, palette.accent);
            mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            layout.addView(mark, new LinearLayout.LayoutParams(dp(19), -2));
            var name = text(size, palette.text);
            name.setText(label);
            name.setPaddingRelative(0, 0, dp(5), 0);
            layout.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            arrow = disclosure ? text(14, palette.accent) : null;
            if (disclosure) layout.addView(arrow, new LinearLayout.LayoutParams(dp(19), -2));
            value = text(size, palette.muted);
            value.setGravity(Gravity.END);
            value.setFontFeatureSettings("tnum");
            layout.addView(value, new LinearLayout.LayoutParams(-2, -2));
            if (!disclosure) return;
            for (int i = 0; i < layout.getChildCount(); i++)
                layout.getChildAt(i).setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            layout.setContentDescription(context.getString(label));
            layout.setFocusable(true);
            layout.setOnClickListener(view -> {
                startup.discoveryExpanded = !startup.discoveryExpanded;
                branch.setVisibility(startup.discoveryExpanded ? View.VISIBLE : View.GONE);
                updateDisclosure();
                window.resize();
            });
            layout.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                    info.setCheckable(true);
                    info.setChecked(startup.discoveryExpanded);
                    info.setText(describe(measure, false));
                }
            });
            updateDisclosure();
        }

        private void updateDisclosure() {
            setText(arrow, startup.discoveryExpanded ? "⌃" : "⌄");
            layout.setBackground(PhoneTheme.actionBackground(layout, palette, false, false));
            if (startup.discoveryExpanded) layout.setBackgroundTintList(android.content.res.ColorStateList.valueOf(palette.selected));
            else layout.setBackgroundTintList(null);
        }

        void render(Measure next) {
            measure = next;
            setText(mark, next.state.mark);
            setText(value, next.millis < 0 ? context.getString(R.string.playback_progress_unmeasured) : seconds(next.millis));
            int color = next.state == State.FAILED ? ERROR_COLOR : next.millis < 0 ? palette.muted : palette.accent;
            mark.setTextColor(color);
            value.setTextColor(color);
            if (!disclosure) value.setContentDescription(describe(next, false));
        }
    }
}
