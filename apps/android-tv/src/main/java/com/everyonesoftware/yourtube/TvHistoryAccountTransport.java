package com.everyonesoftware.yourtube;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Adapts the phone's acknowledged watch protocol to one TV playback and a cached access token. */
final class TvHistoryAccountTransport implements TvHistoryReporting.Transport {
    private static final long MIN_REMAINING_MS = 60_000;

    // Create on the account worker from the exact committed selection and durable session.
    // current must be a nonblocking, non-revivable selection/session-generation check, not a vault read.
    record CachedSelection(Object epoch, BooleanSupplier current, YouTubeAuth.Identity identity,
                           String accessToken, long expiresAtMs) {
        @Override public String toString() { return "CachedSelection[redacted]"; }
    }

    private final TvYouTubeAuth phone;
    private final YouTubeAuth.Session accessOnly;
    private final YouTubeAuth.Identity identity;
    private final BooleanSupplier cachedCurrent;
    private final LongSupplier wallClock;
    private final AtomicBoolean retired = new AtomicBoolean();
    private final AtomicBoolean startAttempted = new AtomicBoolean();
    private volatile YouTubeAuth.WatchRecord acknowledged;

    static TvHistoryAccountTransport admit(Object expected, CachedSelection cache, TvYouTubeAuth phone, LongSupplier wallClock) {
        if (expected == null || cache == null || expected != cache.epoch() || cache.current() == null
                || cache.identity() == null || cache.accessToken() == null || cache.accessToken().isEmpty()
                || phone == null || wallClock == null) return null;
        var admitted = new TvHistoryAccountTransport(cache, phone, wallClock);
        return admitted.isCurrent() ? admitted : null;
    }

    private TvHistoryAccountTransport(CachedSelection cache, TvYouTubeAuth phone, LongSupplier wallClock) {
        this.phone = phone;
        this.wallClock = wallClock;
        cachedCurrent = cache.current();
        // Neither this snapshot nor the protocol session carries a refresh grant.
        accessOnly = new YouTubeAuth.Session(cache.accessToken(), null, cache.expiresAtMs());
        identity = new YouTubeAuth.Identity(cache.identity().name(), null, cache.identity().pageId());
    }

    boolean isCurrent() {
        if (retired.get()) return false;
        long now = wallClock.getAsLong();
        if (now < 0 || accessOnly.expiresAtMs() <= now || accessOnly.expiresAtMs() - now <= MIN_REMAINING_MS
                || !cachedCurrent.getAsBoolean()) {
            retired.set(true);
            acknowledged = null;
            return false;
        }
        return !retired.get();
    }

    @Override public YouTubeAuth.WatchRecord start(String id, long duration, long position, BooleanSupplier cancelled)
            throws YouTubeAuth.Failure, InterruptedException {
        // The existing phone transport carries this guard to its network admission and reply wait.
        BooleanSupplier guard = () -> cancelled.getAsBoolean() || !isCurrent();
        if (guard.getAsBoolean() || !startAttempted.compareAndSet(false, true)) return null;
        YouTubeAuth.WatchRecord result;
        try {
            result = phone.recordWatchStart(accessOnly, identity, id, duration, position, guard);
        } catch (InterruptedException interrupted) {
            if (guard.getAsBoolean()) return null; // Logical cancellation is not a worker interrupt.
            throw interrupted;
        }
        if (guard.getAsBoolean()) return null;
        acknowledged = result;
        return result;
    }

    @Override public void progress(YouTubeAuth.WatchRecord record, long start, long end, BooleanSupplier cancelled)
            throws YouTubeAuth.Failure, InterruptedException {
        BooleanSupplier guard = () -> cancelled.getAsBoolean() || !isCurrent();
        if (record == null || record != acknowledged || guard.getAsBoolean()) return;
        try {
            phone.recordWatchProgress(accessOnly, identity, record, start, end, guard);
        } catch (InterruptedException interrupted) {
            if (!guard.getAsBoolean()) throw interrupted;
        }
    }
}
