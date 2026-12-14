package com.everyonesoftware.yourtube;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One logical playback, independent of native source replacements. */
final class TvHistoryReporting {
    static final long CLOSE_BUDGET_MS = 1_500;
    private static final long OPERATION_BUDGET_MS = 15_000;

    // Implementations must honor cancellation before actual wire admission and while awaiting a reply.
    interface Transport {
        YouTubeAuth.WatchRecord start(String id, long duration, long position, BooleanSupplier cancelled)
                throws YouTubeAuth.Failure, InterruptedException;
        void progress(YouTubeAuth.WatchRecord record, long start, long end, BooleanSupplier cancelled)
                throws YouTubeAuth.Failure, InterruptedException;
    }

    private final String videoId;
    private final Transport transport;
    private final BooleanSupplier owner;
    private final LongSupplier clock;
    private volatile boolean retired;
    private volatile long closeDeadline = Long.MAX_VALUE;
    private boolean startAttempted, busy;
    private long durationMs;
    private YouTubeAuth.WatchRecord record;

    // Owner must represent a captured, non-revivable selection/consent epoch. Clock is monotonic ms.
    TvHistoryReporting(String videoId, Transport transport, BooleanSupplier owner, LongSupplier clock) {
        this.videoId = videoId;
        this.transport = Objects.requireNonNull(transport);
        this.owner = Objects.requireNonNull(owner);
        this.clock = Objects.requireNonNull(clock);
    }

    // Call on the reporting worker only, after confirmed native advancement. No implicit retry.
    void start(long duration, long position) {
        BooleanSupplier cancelled = operationGuard();
        synchronized (this) {
            if (startAttempted || closeDeadline != Long.MAX_VALUE || cancelled.getAsBoolean()
                    || !HistoryResults.isVideoId(videoId) || duration <= 0 || position < 0 || position >= duration) return;
            startAttempted = busy = true;
            durationMs = duration;
        }
        YouTubeAuth.WatchRecord acknowledgement = null;
        try {
            if (!cancelled.getAsBoolean()) acknowledgement = transport.start(videoId, duration, position, cancelled);
        } catch (YouTubeAuth.Failure ignored) {
            // A failed or ambiguous start cannot be replayed or authorize progress.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                if (acknowledgement != null && !cancelled.getAsBoolean()) record = acknowledgement;
                busy = false;
            }
        }
    }

    // The reporting worker consumes qualified FIFO ranges once; this seam does not queue or resample.
    void progress(long start, long end) {
        progress(start, end, Long.MAX_VALUE);
    }

    void progress(long start, long end, long checkpointDeadline) {
        BooleanSupplier operationCancelled = operationGuard();
        BooleanSupplier cancelled = () -> clock.getAsLong() >= checkpointDeadline || operationCancelled.getAsBoolean();
        YouTubeAuth.WatchRecord acknowledged;
        synchronized (this) {
            if (busy || record == null || cancelled.getAsBoolean() || start < 0 || end <= start || end > durationMs) return;
            acknowledged = record;
            busy = true;
        }
        try {
            if (!cancelled.getAsBoolean()) transport.progress(acknowledged, start, end, cancelled);
        } catch (YouTubeAuth.Failure ignored) {
            // The next distinct range may still be sent; do not replay this one.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) { busy = false; }
        }
    }

    // Only an acknowledgement published before close can authorize the progress drain. Serialize
    // this decision with start's acknowledgement, and revoke unacknowledged starts at transport admission.
    synchronized boolean beginClose() {
        if (record == null || !isCurrent()) { retire(); return false; }
        if (closeDeadline == Long.MAX_VALUE) closeDeadline = clock.getAsLong() + CLOSE_BUDGET_MS;
        return true;
    }

    synchronized void retire() {
        retired = true;
        record = null;
    }

    synchronized boolean acknowledged() { return record != null; }

    boolean isCurrent() { return !retired && clock.getAsLong() < closeDeadline && owner.getAsBoolean(); }

    private BooleanSupplier operationGuard() {
        long deadline = clock.getAsLong() + OPERATION_BUDGET_MS;
        return () -> retired || clock.getAsLong() >= Math.min(deadline, closeDeadline) || !owner.getAsBoolean();
    }
}
