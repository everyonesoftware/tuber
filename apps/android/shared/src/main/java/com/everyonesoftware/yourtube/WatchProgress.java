package com.everyonesoftware.yourtube;

import java.util.ArrayDeque;

// Main-thread state for one logical playback. Positions and monotonic ticks are in milliseconds.
// The caller stops sampling during seeks and breaks the segment on player discontinuities.
final class WatchProgress {
    private static final int MAX_PENDING_RANGES = 64;
    private static final long CHECKPOINT_MS = 15_000;
    private static final long FINAL_FLUSH_MS = 500;
    private static final long MAX_SAMPLE_GAP_MS = 2000;
    private static final long ADVANCEMENT_TOLERANCE_MS = 350;

    record Range(long start, long end) {}

    private long samplePosition = -1;
    private long sampleTick;
    private boolean discontinuity;
    private final ArrayDeque<Range> pending = new ArrayDeque<>();
    private long pendingDuration;
    private int readyCount;

    // Returns the previous position only when this sample confirms real playback advancement.
    Long observe(long position, long duration, long tick, double rate) {
        if (duration <= 0 || position < 0 || position > duration) {
            breakSegment();
            return null;
        }
        long previous = samplePosition;
        long elapsed = tick - sampleTick;
        samplePosition = position;
        sampleTick = tick;
        if (previous < 0) return null;

        long delta = position - previous;
        if (elapsed <= 0 || elapsed > MAX_SAMPLE_GAP_MS || delta < 0 || !Double.isFinite(rate)
                || rate <= 0 || delta > elapsed * rate + ADVANCEMENT_TOLERANCE_MS) {
            discontinuity = true;
            return null;
        }
        if (delta == 0) return null;

        Range tail = pending.peekLast();
        if (!discontinuity && tail != null && tail.end() == previous) {
            pending.removeLast();
            pending.addLast(new Range(tail.start(), position));
        } else if (pending.size() < MAX_PENDING_RANGES) {
            pending.addLast(new Range(previous, position));
        } else {
            // A slow write must not displace the oldest unsent intervals.
            discontinuity = true;
            return previous;
        }
        pendingDuration += delta;
        discontinuity = false;
        return previous;
    }

    void breakSegment() {
        samplePosition = -1;
        discontinuity = true;
    }

    Range take(boolean finalFlush) {
        if (readyCount == 0) {
            if (pending.size() < MAX_PENDING_RANGES
                    && pendingDuration < (finalFlush ? FINAL_FLUSH_MS : CHECKPOINT_MS)) return null;
            // Once qualified, even short ranges in this checkpoint stay eligible.
            readyCount = pending.size();
        }
        Range range = pending.removeFirst();
        pendingDuration -= range.end() - range.start();
        readyCount--;
        return range;
    }

    // A pause can qualify ranges for the current regular drain without starting another write.
    void flushAfterCurrentWrite() {
        if (hasFinalCheckpoint()) readyCount = pending.size();
    }

    private boolean hasFinalCheckpoint() { return pendingDuration >= FINAL_FLUSH_MS; }

    java.util.List<Range> finalCheckpointForTest() {
        return hasFinalCheckpoint() ? new java.util.ArrayList<>(pending) : java.util.Collections.emptyList();
    }
}
