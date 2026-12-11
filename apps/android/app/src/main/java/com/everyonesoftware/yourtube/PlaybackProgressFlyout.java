package com.everyonesoftware.yourtube;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Anchored startup checklist. The clipboard is built from measurements, never from rendered UI. */
final class PlaybackProgressFlyout {
    private static final int ERROR_COLOR = 0xffffb4ab;
    private enum State {
        DONE("✓", R.string.playback_progress_complete), RUNNING("◷", R.string.playback_progress_in_progress),
        FAILED("!", R.string.playback_progress_step_failed), WAITING("·", R.string.playback_progress_not_reached),
        UNMEASURED("·", R.string.playback_progress_not_measured), INTERRUPTED("!", R.string.playback_progress_buffering_interrupted);
        final String mark;
        final int label;
        State(String mark, int label) { this.mark = mark; this.label = label; }
    }
    private record Measure(long value, State state, boolean count) {
        Measure(long millis, State state) { this(millis, state, false); }
    }

    private enum ReadyMetric {
        VIDEO_BYTE(R.string.playback_progress_video_byte, R.string.playback_progress_from_attach, true),
        VIDEO_RANGE(R.string.playback_progress_video_range, R.string.playback_progress_from_attach, true),
        AUDIO_BYTE(R.string.playback_progress_audio_byte, R.string.playback_progress_from_attach, true),
        AUDIO_RANGE(R.string.playback_progress_audio_range, R.string.playback_progress_from_attach, true),
        VIDEO_DECODER(R.string.playback_progress_video_decoder, R.string.playback_progress_ready_durations, false),
        AUDIO_DECODER(R.string.playback_progress_audio_decoder, R.string.playback_progress_ready_durations, false),
        BUFFERING(R.string.playback_progress_initial_buffering, R.string.playback_progress_ready_durations, false),
        VIDEO_RETRY_WAIT(R.string.playback_progress_video_retry_wait, R.string.playback_progress_ready_durations, true),
        AUDIO_RETRY_WAIT(R.string.playback_progress_audio_retry_wait, R.string.playback_progress_ready_durations, true),
        VIDEO_RETRIES(R.string.playback_progress_video_retries, R.string.playback_progress_retry_counts, true),
        AUDIO_RETRIES(R.string.playback_progress_audio_retries, R.string.playback_progress_retry_counts, true);

        final int label, heading;
        final boolean online;

        ReadyMetric(int label, int heading, boolean online) {
            this.label = label;
            this.heading = heading;
            this.online = online;
        }

        Measure measure(PlayerReadyTiming.Snapshot snapshot) {
            long value = switch (this) {
                case VIDEO_BYTE -> snapshot.video().firstByte();
                case VIDEO_RANGE -> snapshot.video().complete();
                case AUDIO_BYTE -> snapshot.audio().firstByte();
                case AUDIO_RANGE -> snapshot.audio().complete();
                case VIDEO_DECODER -> snapshot.videoDecoder();
                case AUDIO_DECODER -> snapshot.audioDecoder();
                case BUFFERING -> snapshot.buffering();
                case VIDEO_RETRY_WAIT -> snapshot.video().retryWait();
                case AUDIO_RETRY_WAIT -> snapshot.audio().retryWait();
                case VIDEO_RETRIES -> snapshot.video().retries();
                case AUDIO_RETRIES -> snapshot.audio().retries();
            };
            State state = value < 0 ? State.UNMEASURED : this != BUFFERING || snapshot.ready() ? State.DONE
                    : snapshot.bufferingActive() ? State.RUNNING : State.INTERRUPTED;
            return new Measure(value, state, heading == R.string.playback_progress_retry_counts);
        }
    }

    private final PlaybackStartup startup;
    private final PlayerFlyout window;
    private final Context context;
    private final PhoneTheme.Palette palette;
    private final TextView status, total, counts, tracks, copyError;
    private final TextView rangeFailureDetails;
    private final LinearLayout branch, readyBranch;
    private final Button copy, retryButton;
    private final BooleanSupplier canRetry;
    private final EnumMap<PlaybackStartup.Stage, Row> milestones = new EnumMap<>(PlaybackStartup.Stage.class);
    private final EnumMap<StreamDiscovery.Step, Row> steps = new EnumMap<>(StreamDiscovery.Step.class);
    private final EnumMap<ReadyMetric, Row> readyMetrics = new EnumMap<>(ReadyMetric.class);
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
        branch = detailBranch(startup.discoveryExpanded);
        readyBranch = detailBranch(startup.readyExpanded);
        for (var stage : PlaybackStartup.Stage.values()) {
            if (!startup.includes(stage)) continue;
            var details = stage == PlaybackStartup.Stage.RESOLVED ? branch : stage == PlaybackStartup.Stage.READY ? readyBranch : null;
            var row = new Row(PlaybackStartup.label(stage), 14, details);
            milestones.put(stage, row);
            window.body.addView(row.layout);
            if (details != null) window.body.addView(details);
        }
        caption(branch, 11, R.string.playback_progress_step_time);
        for (var step : StreamDiscovery.Step.values()) {
            var row = new Row(label(step), 12, null);
            steps.put(step, row);
            branch.addView(row.layout);
        }
        counts = caption(branch, 12, 0);
        tracks = caption(branch, 12, 0);
        counts.setPaddingRelative(dp(25), dp(3), dp(4), 0);
        tracks.setPaddingRelative(dp(25), 0, dp(4), dp(4));
        int heading = 0;
        for (var metric : ReadyMetric.values()) {
            if (metric.online && !startup.includes(PlaybackStartup.Stage.RESOLVED)) continue;
            if (metric.heading != heading) {
                heading = metric.heading;
                caption(readyBranch, 11, heading);
            }
            var row = new Row(metric.label, 12, null);
            readyMetrics.put(metric, row);
            readyBranch.addView(row.layout);
        }
        rangeFailureDetails = caption(readyBranch, 12, 0);
        rangeFailureDetails.setVisibility(View.GONE);

        if (startup.reproduction != null) {
            var notice = caption(window.footer, 12, R.string.playback_progress_copy_video_notice);
            notice.setPaddingRelative(dp(12), dp(4), dp(12), 0);
        }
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

    private LinearLayout detailBranch(boolean expanded) {
        var detail = new LinearLayout(context);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setPaddingRelative(dp(8), dp(2), dp(2), dp(4));
        detail.setVisibility(expanded ? View.VISIBLE : View.GONE);
        return detail;
    }

    void refresh() {
        window.body.removeCallbacks(tick);
        var ready = startup.readyTiming.snapshot();
        long elapsed = startup.totalMillis();
        var discovery = startup.discovery(elapsed);
        var outcome = startup.outcome(discovery);
        setText(status, context.getString(outcome.label));
        status.setTextColor(startup.failedToStart() ? ERROR_COLOR : palette.muted);
        setText(total, context.getString(outcome == PlaybackStartup.Outcome.STARTED
                ? R.string.playback_progress_to_start : R.string.playback_progress_elapsed, seconds(elapsed)));
        for (var entry : milestones.entrySet()) entry.getValue().render(milestone(entry.getKey(), elapsed));
        for (var entry : steps.entrySet()) entry.getValue().render(step(entry.getKey(), discovery));
        for (var entry : readyMetrics.entrySet()) entry.getValue().render(entry.getKey().measure(ready));
        var failures = rangeFailureLines(ready);
        String failureText = failures.isEmpty() ? "" : context.getString(R.string.playback_progress_range_failures)
                + "\n" + String.join("\n", failures);
        boolean failuresChanged = !failureText.contentEquals(rangeFailureDetails.getText());
        setText(rangeFailureDetails, failureText);
        rangeFailureDetails.setVisibility(failures.isEmpty() ? View.GONE : View.VISIBLE);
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
        if (retryChanged || resized && startup.discoveryExpanded || failuresChanged && startup.readyExpanded) window.resize();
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
        var ready = startup.readyTiming.snapshot();
        long elapsed = startup.totalMillis();
        var discovery = startup.discovery(elapsed);
        String totalText = invariantSeconds(elapsed);
        if (startup.isStarting()) totalText = context.getString(R.string.playback_progress_step_status,
                totalText, context.getString(State.RUNNING.label));
        var text = new StringBuilder(title);
        try {
            var version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            if (version != null && version.matches("0\\.1\\.[0-9]{1,9}(-dev)?")) {
                text.append('\n').append(context.getString(R.string.playback_progress_app_version, version));
            }
        } catch (PackageManager.NameNotFoundException ignored) { /* Version is optional. */ }
        var reproduction = startup.reproduction;
        if (reproduction != null) {
            text.append('\n').append(context.getString(R.string.playback_progress_summary_video_id, reproduction.videoId()));
            text.append('\n').append(reproduction.retryNumber() == 0
                    ? context.getString(R.string.playback_progress_summary_initial)
                    : context.getString(R.string.playback_progress_summary_retry, Integer.toString(reproduction.retryNumber())));
            if (reproduction.previousOutcome() != null) {
                text.append('\n').append(context.getString(R.string.playback_progress_summary_previous,
                        context.getString(reproduction.previousOutcome().label)));
            }
            text.append('\n').append(context.getString(R.string.playback_progress_summary_cpu_note));
        }
        text.append('\n')
                .append(context.getString(R.string.playback_progress_summary_result, context.getString(startup.outcome(discovery).label)))
                .append('\n').append(context.getString(R.string.playback_progress_summary_total, totalText))
                .append("\n\n").append(context.getString(R.string.playback_progress_milestones));
        for (var stage : milestones.keySet()) append(text, PlaybackStartup.label(stage), milestone(stage, elapsed), "");
        if (discovery != null) {
            text.append("\n\n").append(context.getString(R.string.playback_progress_discovery));
            for (var step : steps.keySet()) append(text, label(step), step(step, discovery), "  ");
            if (discovery.counts != null) text.append("\n  ").append(formatCount(discovery.counts))
                    .append("\n  ").append(formatTracks(discovery.counts));
        }
        text.append("\n\n").append(context.getString(R.string.playback_progress_ready_details));
        int heading = 0;
        for (var metric : readyMetrics.keySet()) {
            if (metric.heading != heading) {
                heading = metric.heading;
                text.append('\n').append(context.getString(heading));
            }
            append(text, metric.label, metric.measure(ready), "  ");
        }
        var failures = rangeFailureLines(ready);
        if (!failures.isEmpty()) text.append('\n').append(context.getString(R.string.playback_progress_range_failures));
        for (String line : failures) text.append("\n  ").append(line);
        return text.toString();
    }

    private List<String> rangeFailureLines(PlayerReadyTiming.Snapshot ready) {
        var lines = new ArrayList<String>(4);
        addFailureLines(lines, ready.video(), R.string.playback_progress_video_first_failure,
                R.string.playback_progress_video_latest_failure);
        addFailureLines(lines, ready.audio(), R.string.playback_progress_audio_first_failure,
                R.string.playback_progress_audio_latest_failure);
        return lines;
    }

    private void addFailureLines(List<String> lines, PlayerReadyTiming.Media media, int first, int latest) {
        if (media.firstFailure() == null) return;
        lines.add(failureLine(first, media.firstFailure()));
        if (!media.firstFailure().equals(media.latestFailure())) lines.add(failureLine(latest, media.latestFailure()));
    }

    private String failureLine(int label, PlayerReadyTiming.Failure failure) {
        int reason = switch (failure.kind()) {
            case HTTP -> 0;
            case REDIRECT -> R.string.playback_progress_failure_redirect;
            case EXPIRED -> R.string.playback_progress_failure_expired;
            case RESPONSE_HEADERS -> R.string.playback_progress_failure_headers;
            case BYTE_RANGE -> R.string.playback_progress_failure_range;
            case BODY_LENGTH -> R.string.playback_progress_failure_length;
            case DNS -> R.string.playback_progress_failure_dns;
            case TIMEOUT -> R.string.playback_progress_failure_timeout;
            case TLS -> R.string.playback_progress_failure_tls;
            case CONNECT -> R.string.playback_progress_failure_connect;
            case REQUEST_IO -> R.string.playback_progress_failure_request_io;
            case BODY_IO -> R.string.playback_progress_failure_body_io;
        };
        String detail = reason == 0 ? context.getString(R.string.playback_progress_failure_request_io) : context.getString(reason);
        if (failure.status() != 0) {
            String http = context.getString(R.string.playback_progress_http_status, Integer.toString(failure.status()));
            detail = reason == 0 ? http : context.getString(R.string.playback_progress_step_status, detail, http);
        }
        return context.getString(R.string.playback_progress_summary_line, context.getString(label), detail);
    }

    private void append(StringBuilder text, int label, Measure measure, String indent) {
        text.append('\n').append(indent).append(context.getString(R.string.playback_progress_summary_line,
                context.getString(label), describe(measure, true)));
    }

    private String describe(Measure measure, boolean invariant) {
        if (measure.value < 0) return context.getString(measure.state.label);
        String value = formatValue(measure, invariant);
        return measure.state == State.DONE ? value : context.getString(R.string.playback_progress_step_status,
                value, context.getString(measure.state.label));
    }

    private String formatValue(Measure measure, boolean invariant) {
        return measure.count ? Long.toString(measure.value)
                : invariant ? invariantSeconds(measure.value) : seconds(measure.value);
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
        private final LinearLayout details;
        private Measure measure = new Measure(-1, State.UNMEASURED);

        Row(int label, int size, LinearLayout details) {
            this.details = details;
            boolean disclosure = details != null;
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
                boolean expand = !expanded();
                if (details == readyBranch) startup.readyExpanded = expand;
                else startup.discoveryExpanded = expand;
                details.setVisibility(expand ? View.VISIBLE : View.GONE);
                updateDisclosure();
                window.resize();
            });
            layout.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                    info.setCheckable(true);
                    info.setChecked(expanded());
                    info.setText(describe(measure, false));
                }
            });
            updateDisclosure();
        }

        private boolean expanded() { return details.getVisibility() == View.VISIBLE; }

        private void updateDisclosure() {
            setText(arrow, expanded() ? "⌃" : "⌄");
            layout.setBackground(PhoneTheme.actionBackground(layout, palette, false, false));
            if (expanded()) layout.setBackgroundTintList(android.content.res.ColorStateList.valueOf(palette.selected));
            else layout.setBackgroundTintList(null);
        }

        void render(Measure next) {
            measure = next;
            setText(mark, next.state.mark);
            setText(value, next.value < 0 ? context.getString(R.string.playback_progress_unmeasured) : formatValue(next, false));
            int color = next.state == State.FAILED || next.state == State.INTERRUPTED ? ERROR_COLOR
                    : next.value < 0 ? palette.muted : palette.accent;
            mark.setTextColor(color);
            value.setTextColor(color);
            if (details == null) value.setContentDescription(describe(next, false));
        }
    }
}
