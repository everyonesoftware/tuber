package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.media3.common.Player;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One logical playback's watch sampler. The main thread owns ranges; the worker owns writes. */
final class TvNativeHistory {
    private static final long SAMPLE_MS = 200;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final WatchProgress progress = new WatchProgress();
    private final Runnable tick = this::sample;
    private final Runnable timeout = this::retire;
    private final Runnable checkpointTimeout = this::expireCheckpoint;
    private TvHistoryReporting reporting;
    private Player player;
    private boolean startAttempted, busy, closing, suspended = true, seekPending;
    private long checkpointDeadline;
    private volatile boolean retired;
    private Runnable done;

    TvNativeHistory(TvHistoryPolicy policy, TvAccounts accounts, TvAccounts.Selection selection, String video) {
        var consent = policy.capture();
        TvAccounts.WORKER.execute(() -> {
            var admitted = retired || !consent.getAsBoolean() ? null : accounts.captureHistoryReporting(selection);
            main.post(() -> {
                if (retired) return;
                if (admitted == null || !consent.getAsBoolean()) { retire(); return; }
                reporting = new TvHistoryReporting(video, admitted,
                        () -> !retired && consent.getAsBoolean() && admitted.isCurrent(), SystemClock::elapsedRealtime);
                schedule();
            });
        });
    }

    void bind(Player player) {
        discontinuity();
        this.player = player;
        seekPending = false;
        schedule();
    }

    void foreground(boolean foreground) {
        if (suspended == !foreground) return;
        suspended = !foreground;
        discontinuity();
        if (!foreground) checkpoint();
        schedule();
    }

    void discontinuity() { progress.breakSegment(); }

    void seekStarted(Player source) {
        if (source != player) return;
        seekPending = true;
        discontinuity();
    }

    void positionDiscontinuity(Player source, int reason) {
        if (source != player) return;
        // A seek adjustment or an unrelated discontinuity cannot acknowledge a seek intent.
        if (reason == Player.DISCONTINUITY_REASON_SEEK) seekPending = false;
        discontinuity();
    }

    void checkpoint() {
        discontinuity();
        if (retired || closing || !startAttempted) return;
        // Pause and Stop share an existing budget; repeated events cannot extend it.
        progress.flushAfterCurrentWrite();
        if (checkpointDeadline == 0) {
            checkpointDeadline = SystemClock.elapsedRealtime() + TvHistoryReporting.CLOSE_BUDGET_MS;
            main.postDelayed(checkpointTimeout, TvHistoryReporting.CLOSE_BUDGET_MS);
        }
        drain();
    }

    private void expireCheckpoint() {
        // Consume (never replay) unsent, already-qualified ranges after the checkpoint expires.
        while (progress.take(false) != null) { }
        checkpointDeadline = 0;
    }

    private void schedule() {
        main.removeCallbacks(tick);
        if (!retired && !closing && !suspended && reporting != null && player != null) {
            main.postDelayed(tick, SAMPLE_MS);
        }
    }

    private void sample() {
        if (retired || closing || suspended || player == null || reporting == null) return;
        if (!reporting.isCurrent()) { retire(); return; }
        // ExoPlayer's SEEK notification masks the position immediately, but READY/playing
        // cannot return until its playback thread acknowledges every outstanding seek.
        if (!seekPending && player.isPlaying() && player.getPlaybackState() == Player.STATE_READY) {
            long duration = player.getDuration();
            Long first = progress.observe(player.getCurrentPosition(), duration, SystemClock.elapsedRealtime(),
                    player.getPlaybackParameters().speed);
            if (first != null && !startAttempted) {
                startAttempted = true;
                var active = reporting;
                submit(() -> active.start(duration, first));
            } else if (first != null) drain();
        } else discontinuity();
        schedule();
    }

    void close(Runnable detach, Runnable complete) {
        if (closing) return;
        closing = true;
        done = complete;
        main.removeCallbacks(tick);
        main.removeCallbacks(checkpointTimeout);
        checkpointDeadline = 0;
        boolean drainAcknowledged = !retired && reporting != null && reporting.beginClose();
        if (drainAcknowledged) main.postDelayed(timeout, TvHistoryReporting.CLOSE_BUDGET_MS);
        detach.run();
        if (!drainAcknowledged) { retire(); return; }
        progress.flushAfterCurrentWrite();
        drain();
    }

    void retire() {
        retired = true;
        player = null;
        main.removeCallbacks(tick);
        main.removeCallbacks(timeout);
        main.removeCallbacks(checkpointTimeout);
        if (reporting != null) reporting.retire();
        worker.shutdownNow();
        var complete = done;
        done = null;
        if (complete != null) complete.run();
    }

    private void drain() {
        if (retired || busy || !startAttempted || reporting == null) return;
        if (!reporting.isCurrent() || !reporting.acknowledged()) { retire(); return; }
        if (checkpointDeadline > 0 && SystemClock.elapsedRealtime() >= checkpointDeadline) {
            main.removeCallbacks(checkpointTimeout);
            expireCheckpoint();
        }
        var range = progress.take(false);
        if (range == null) {
            if (closing) retire();
            main.removeCallbacks(checkpointTimeout);
            checkpointDeadline = 0;
            return;
        }
        var active = reporting;
        long deadline = checkpointDeadline == 0 ? Long.MAX_VALUE : checkpointDeadline;
        submit(() -> active.progress(range.start(), range.end(), deadline));
    }

    private void submit(Runnable write) {
        busy = true;
        worker.execute(() -> {
            try { write.run(); }
            finally { main.post(() -> { busy = false; drain(); }); }
        });
    }
}
