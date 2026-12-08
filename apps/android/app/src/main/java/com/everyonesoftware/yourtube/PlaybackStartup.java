package com.everyonesoftware.yourtube;

import android.os.SystemClock;
import android.view.View;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** In-memory measurements for one playback attempt. All calls are on the Activity's UI thread. */
final class PlaybackStartup {
    enum Stage { RESOLVED, ATTACHED, READY, FIRST_FRAME, PLAYING }

    private static final Stage[] STAGES = Stage.values();

    private final boolean online, autoplay;
    private final LongSupplier clock;
    final PlayerReadyTiming readyTiming;
    private final long startedAt;
    private final long[] milestones = new long[STAGES.length];
    private long latestMillis;
    private boolean failed, endedUnconfirmed;
    private PlaybackProgressFlyout flyout;
    private StreamDiscovery discovery;
    boolean discoveryExpanded, readyExpanded;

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
        readyTiming = new PlayerReadyTiming(clock);
        Arrays.fill(milestones, -1);
    }

    void mark(Stage stage) {
        if (failed || endedUnconfirmed || !includes(stage) || milestoneMillis(stage) >= 0 || !autoplay && !isStarting()) return;
        long at = stage == Stage.READY ? readyTiming.ready() : clock.getAsLong();
        long measured = at - startedAt;
        if (stage == Stage.ATTACHED) readyTiming.attached(at);
        milestones[stage.ordinal()] = measured;
        latestMillis = measured;
        refresh();
    }

    void ended() {
        if (!isStarting()) return;
        readyTiming.freeze();
        latestMillis = sinceStart();
        endedUnconfirmed = true;
        refresh();
    }

    void failed() {
        if (failed || endedUnconfirmed) return;
        readyTiming.freeze();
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

    boolean includes(Stage stage) {
        return (online || stage != Stage.RESOLVED) && (autoplay || stage != Stage.PLAYING);
    }

    boolean isStarting() {
        return !failed && !endedUnconfirmed && endpointMillis() < 0;
    }

    private long endpointMillis() { return milestoneMillis(autoplay ? Stage.PLAYING : Stage.READY); }

    long totalMillis() { return endpointMillis() >= 0 ? endpointMillis() : elapsedMillis(); }

    boolean failedToStart() { return failed && endpointMillis() < 0; }

    int resultLabel(StreamDiscovery.Snapshot snapshot) {
        if (endedUnconfirmed) return R.string.playback_progress_unconfirmed;
        if (failedToStart()) {
            if (snapshot != null && snapshot.active == StreamDiscovery.Step.COMPATIBLE_TRACKS
                    && snapshot.counts != null && (snapshot.counts.video() == 0 || snapshot.counts.audio() == 0))
                return R.string.playback_progress_no_pair;
            return R.string.playback_progress_failed;
        }
        return isStarting() ? R.string.playback_progress_starting
                : autoplay ? R.string.playback_progress_started : R.string.playback_progress_prepared;
    }

    void setDiscovery(StreamDiscovery discovery) { this.discovery = discovery; }

    StreamDiscovery.Snapshot discovery(long total) {
        return discovery == null ? null : discovery.snapshot(startedAt + total);
    }

    Stage pendingStage() {
        if (!isStarting() && !failedToStart()) return null;
        for (Stage stage : STAGES) {
            if (includes(stage) && milestoneMillis(stage) < 0) return stage;
        }
        return null;
    }

    void show(View anchor, PhoneTheme.Palette palette, Runnable dismissed, BooleanSupplier canRetry, Runnable retry) {
        if (flyout != null) return;
        var opening = new PlaybackProgressFlyout(this, anchor, palette, canRetry, retry);
        if (!opening.open(() -> {
            if (flyout == opening) flyout = null;
            dismissed.run();
        })) return;
        flyout = opening;
    }

    void dismiss() {
        if (flyout != null) flyout.dismiss();
    }

    boolean showing() { return flyout != null; }

    private void refresh() {
        if (flyout != null) flyout.refresh();
    }

    static int label(Stage stage) {
        return switch (stage) {
            case RESOLVED -> R.string.playback_progress_resolved;
            case ATTACHED -> R.string.playback_progress_attached;
            case READY -> R.string.playback_progress_ready;
            case FIRST_FRAME -> R.string.playback_progress_first_frame;
            case PLAYING -> R.string.playback_progress_playing;
        };
    }
}