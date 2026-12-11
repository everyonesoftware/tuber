package com.everyonesoftware.yourtube;

import android.os.SystemClock;
import android.view.View;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** In-memory measurements for one playback attempt. All calls are on the Activity's UI thread. */
final class PlaybackStartup {
    enum Stage { RESOLVED, ATTACHED, READY, FIRST_FRAME, PLAYING }
    enum Outcome {
        STARTING(R.string.playback_progress_starting), STARTED(R.string.playback_progress_started),
        PREPARED(R.string.playback_progress_prepared), UNCONFIRMED(R.string.playback_progress_unconfirmed),
        FAILED(R.string.playback_progress_failed), NO_PAIR(R.string.playback_progress_no_pair);

        final int label;
        Outcome(int label) { this.label = label; }
    }
    record Reproduction(String videoId, int retryNumber, Outcome previousOutcome) {}

    private static final Stage[] STAGES = Stage.values();

    private final boolean online, autoplay;
    private final LongSupplier clock;
    final PlayerReadyTiming readyTiming;
    final Reproduction reproduction;
    private final long startedAt;
    private final long[] milestones = new long[STAGES.length];
    private long latestMillis;
    private boolean failed, endedUnconfirmed;
    private PlaybackProgressFlyout flyout;
    private StreamDiscovery discovery;
    boolean discoveryExpanded, readyExpanded;

    PlaybackStartup(boolean online, boolean autoplay) {
        this(online, autoplay, SystemClock::elapsedRealtime, null);
    }

    PlaybackStartup(boolean autoplay, String videoId, PlaybackStartup retried) {
        this(true, autoplay, SystemClock::elapsedRealtime, reproduction(videoId, retried));
    }

    PlaybackStartup(boolean online, LongSupplier clock) {
        this(online, true, clock, null);
    }

    private PlaybackStartup(boolean online, boolean autoplay, LongSupplier clock, Reproduction reproduction) {
        this.online = online;
        this.autoplay = autoplay;
        this.clock = clock;
        this.reproduction = reproduction;
        startedAt = clock.getAsLong();
        readyTiming = new PlayerReadyTiming(clock);
        Arrays.fill(milestones, -1);
    }

    private static Reproduction reproduction(String videoId, PlaybackStartup retried) {
        if (!HistoryResults.isVideoId(videoId)) return null;
        Reproduction previous = retried == null ? null : retried.reproduction;
        if (previous == null || !videoId.equals(previous.videoId())) return new Reproduction(videoId, 0, null);
        int retryNumber = previous.retryNumber() == Integer.MAX_VALUE ? Integer.MAX_VALUE : previous.retryNumber() + 1;
        return new Reproduction(videoId, retryNumber, retried.outcome(retried.discovery(retried.totalMillis())));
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

    Outcome outcome(StreamDiscovery.Snapshot snapshot) {
        if (endedUnconfirmed) return Outcome.UNCONFIRMED;
        if (failedToStart()) {
            if (snapshot != null && snapshot.active == StreamDiscovery.Step.COMPATIBLE_TRACKS
                    && snapshot.counts != null && (snapshot.counts.video() == 0 || snapshot.counts.audio() == 0))
                return Outcome.NO_PAIR;
            return Outcome.FAILED;
        }
        return isStarting() ? Outcome.STARTING : autoplay ? Outcome.STARTED : Outcome.PREPARED;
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