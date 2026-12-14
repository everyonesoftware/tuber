package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/** Main-thread reporting for one logical video; native source changes only break its sample. */
final class PlaybackHistory {
    private static final long CLOSE_BUDGET_MS = 1_500;
    private static final long OPERATION_BUDGET_MS = 15_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SignInModel account;
    private final YouTubeAuth.Identity identity;
    private final String videoId;
    private final WatchProgress progress = new WatchProgress();
    private volatile boolean retired;
    private volatile long closeDeadline = Long.MAX_VALUE;
    private boolean startAttempted;
    private boolean busy;
    private YouTubeAuth.WatchRecord record;
    private Runnable closed;
    private final Runnable closeTimeout = this::retire;

    PlaybackHistory(SignInModel account, YouTubeAuth.Identity identity, String videoId) {
        this.account = account;
        this.identity = identity;
        this.videoId = videoId;
    }

    // Return the first accepted range's start to the native fixture observer.
    Long observe(long position, long duration, double speed) {
        if (retired || closeDeadline != Long.MAX_VALUE || account.selected != identity) return null;
        Long start = progress.observe(position, duration, SystemClock.elapsedRealtime(), speed);
        if (start == null) return null;
        if (!startAttempted) {
            startAttempted = busy = true;
            long deadline = SystemClock.elapsedRealtime() + OPERATION_BUDGET_MS;
            account.reportWatch(identity, () -> cancelled(deadline),
                    (api, session, guard) -> api.recordWatchStart(session, identity, videoId, duration, start, guard),
                    result -> {
                        if (retired) return;
                        busy = false;
                        record = result;
                        if (record == null) retire();
                        else drain();
                    });
            return start;
        }
        drain();
        return null;
    }

    void breakSegment() { progress.breakSegment(); }
    java.util.List<WatchProgress.Range> finalCheckpointForTest() { return progress.finalCheckpointForTest(); }

    void flush() {
        progress.breakSegment();
        progress.flushAfterCurrentWrite();
        drain();
    }

    void close() { close(null); }

    void close(Runnable done) {
        if (done != null) closed = done;
        if (retired) { retire(); return; }
        if (closeDeadline != Long.MAX_VALUE) return;
        if (!startAttempted) { retire(); return; }
        closeDeadline = SystemClock.elapsedRealtime() + CLOSE_BUDGET_MS;
        main.postDelayed(closeTimeout, CLOSE_BUDGET_MS);
        flush();
    }

    void retire() {
        retired = true;
        record = null;
        main.removeCallbacks(closeTimeout);
        var done = closed;
        closed = null;
        if (done != null) done.run();
    }

    void disable() {
        if (startAttempted) retire();
        else progress.breakSegment();
    }

    private boolean cancelled(long operationDeadline) {
        return retired || SystemClock.elapsedRealtime() >= Math.min(closeDeadline, operationDeadline);
    }

    private void drain() {
        if (busy || record == null || cancelled(Long.MAX_VALUE)) return;
        var range = progress.take(false);
        if (range == null) {
            if (closeDeadline != Long.MAX_VALUE) retire();
            return;
        }
        var active = record;
        busy = true;
        long deadline = SystemClock.elapsedRealtime() + OPERATION_BUDGET_MS;
        account.reportWatch(identity, () -> cancelled(deadline), (api, session, guard) -> {
            api.recordWatchProgress(session, identity, active, range.start(), range.end(), guard);
            return Boolean.TRUE;
        }, result -> {
            if (retired) return;
            busy = false;
            // Do not replay this range on failure; later observed ranges remain independent.
            drain();
        });
    }
}
