package com.everyonesoftware.yourtube;

import java.util.function.LongSupplier;

/** Attempt-owned measurements and fixed failure categories shared by the loaders and UI. */
final class PlayerReadyTiming {
    enum Track { VIDEO, AUDIO }

    enum FailureKind {
        EXPIRED, HTTP, REDIRECT, RESPONSE_HEADERS, BYTE_RANGE, BODY_LENGTH,
        DNS, TIMEOUT, TLS, CONNECT, REQUEST_IO, BODY_IO
    }

    record Failure(FailureKind kind, int status) {
        Failure { if (status < 100 || status > 599) status = 0; }
    }

    record Media(long firstByte, long complete, int retries, long retryWait,
            Failure firstFailure, Failure latestFailure) {}
    record Snapshot(Media video, Media audio, long videoDecoder, long audioDecoder,
            long buffering, boolean bufferingActive, boolean ready) {}

    private static final class Read {
        boolean dispatched;
        long firstByte = -1, complete = -1, retryWait = -1;
        int retries;

        Failure firstFailure, latestFailure;

        Media snapshot() {
            return new Media(firstByte, complete, dispatched ? retries : -1, retryWait, firstFailure, latestFailure);
        }
    }

    private final LongSupplier clock;
    private final Read video = new Read(), audio = new Read();
    private long attachedAt = -1, bufferingAt = -1, stoppedAt = -1, videoDecoder = -1, audioDecoder = -1;
    private boolean ready;

    PlayerReadyTiming(LongSupplier clock) { this.clock = clock; }

    synchronized void attached(long at) { if (attachedAt < 0 && stoppedAt < 0) attachedAt = at; }

    synchronized void buffering() {
        if (active() && bufferingAt < 0) bufferingAt = clock.getAsLong();
    }

    synchronized void decoder(Track type, long initializedAt, long duration) {
        if (!active() || duration < 0 || initializedAt < attachedAt) return;
        long measured = Math.min(duration, initializedAt - attachedAt);
        if (type == Track.VIDEO && videoDecoder < 0) videoDecoder = measured;
        if (type == Track.AUDIO && audioDecoder < 0) audioDecoder = measured;
    }

    /** Returns whether the first positive body byte still needs observing. */
    synchronized boolean dispatched(Track type, long previousFailure) {
        if (!active()) return false;
        var read = read(type);
        read.dispatched = true;
        if (previousFailure >= attachedAt) {
            if (read.retryWait < 0) read.retryWait = Math.max(0, clock.getAsLong() - previousFailure);
            if (read.retries < Integer.MAX_VALUE) read.retries++;
        }
        return read.firstByte < 0;
    }

    synchronized long failureTime() { return active() ? clock.getAsLong() : -1; }

    synchronized void failed(Track type, FailureKind kind, int status) {
        if (!active()) return;
        var read = read(type);
        read.latestFailure = new Failure(kind, status);
        if (read.firstFailure == null) read.firstFailure = read.latestFailure;
    }

    synchronized void firstByte(Track type) {
        if (!active()) return;
        var read = read(type);
        if (read.firstByte < 0) read.firstByte = sinceAttach();
    }

    synchronized void complete(Track type) {
        if (!active()) return;
        var read = read(type);
        if (read.complete < 0) read.complete = sinceAttach();
    }

    synchronized long ready() {
        long at = clock.getAsLong();
        if (active()) {
            stoppedAt = at;
            ready = true;
        }
        return at;
    }

    synchronized void freeze() { if (stoppedAt < 0) stoppedAt = clock.getAsLong(); }

    synchronized Snapshot snapshot() {
        long end = stoppedAt < 0 ? clock.getAsLong() : stoppedAt;
        return new Snapshot(video.snapshot(), audio.snapshot(), videoDecoder, audioDecoder,
                bufferingAt < 0 ? -1 : Math.max(0, end - bufferingAt), active(), ready);
    }

    private boolean active() { return attachedAt >= 0 && stoppedAt < 0; }
    private long sinceAttach() { return Math.max(0, clock.getAsLong() - attachedAt); }
    private Read read(Track type) { return type == Track.VIDEO ? video : audio; }
}
