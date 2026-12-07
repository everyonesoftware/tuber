package com.everyonesoftware.yourtube;

import android.os.SystemClock;
import java.util.Arrays;

/** Numeric observations only, shared by one resolver worker and its startup flyout. */
final class StreamDiscovery {
    enum Step { STREAM_LIST, COMPATIBLE_TRACKS, MEDIA_SOURCE }

    private final long[] durations = new long[Step.values().length];
    private Step active;
    private long began, failedAt = Long.MAX_VALUE;
    private Counts counts;

    StreamDiscovery() { Arrays.fill(durations, -1); }

    synchronized void begin(Step step) {
        long now = SystemClock.elapsedRealtime();
        finish(now);
        active = step;
        began = now;
    }

    synchronized void finish() { finish(SystemClock.elapsedRealtime()); }

    synchronized void fail() { failedAt = SystemClock.elapsedRealtime(); }

    private void finish(long now) {
        if (active != null) durations[active.ordinal()] = now - began;
        active = null;
    }

    synchronized void counts(int inspected, int video, int audio) {
        counts = new Counts(inspected, video, audio);
    }

    synchronized Snapshot snapshot(long now) {
        long[] measured = durations.clone();
        if (active != null) measured[active.ordinal()] = Math.max(0, Math.min(now, failedAt) - began);
        return new Snapshot(measured, active, counts);
    }

    record Counts(int inspected, int video, int audio) {}

    static final class Snapshot {
        private final long[] durations;
        final Step active;
        final Counts counts;

        private Snapshot(long[] durations, Step active, Counts counts) {
            this.durations = durations;
            this.active = active;
            this.counts = counts;
        }

        long duration(Step step) { return durations[step.ordinal()]; }
    }
}
