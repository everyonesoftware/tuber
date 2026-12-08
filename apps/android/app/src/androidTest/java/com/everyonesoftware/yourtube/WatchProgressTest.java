package com.everyonesoftware.yourtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public final class WatchProgressTest {
    private static final long DURATION = 180_000;

    @Test public void establishesBaselineBeforeReturningTheStartOfEachAdvancement() {
        var progress = new WatchProgress();
        assertNull(progress.observe(30_000, DURATION, 0, 1));
        assertNull(progress.observe(30_000, DURATION, 100, 1));
        assertEquals(Long.valueOf(30_000), progress.observe(30_500, DURATION, 600, 1));
        assertEquals(Long.valueOf(30_500), progress.observe(31_000, DURATION, 1100, 1));
    }

    @Test public void takesContiguousPlaybackExactlyAtTheCheckpointThreshold() {
        var progress = new WatchProgress();
        for (int second = 0; second <= 14; second++) {
            progress.observe(second * 1000L, DURATION, second * 1000L, 1);
        }
        progress.observe(14_999, DURATION, 14_999, 1);
        assertNull(progress.take(false));
        progress.observe(15_000, DURATION, 15_000, 1);
        assertEquals(new WatchProgress.Range(0, 15_000), progress.take(false));
        assertNull(progress.take(true));
    }

    @Test public void flushesAtExactlyHalfASecondOfMediaTime() {
        var progress = new WatchProgress();
        progress.observe(5000, DURATION, 0, 2);
        progress.observe(5499, DURATION, 250, 2);
        assertNull(progress.take(true));
        progress.observe(5500, DURATION, 251, 2);
        assertNull(progress.take(false));
        assertEquals(new WatchProgress.Range(5000, 5500), progress.take(true));
        assertNull(progress.take(true));
    }

    @Test public void checkpointQualifiesSeparateRangesByTheirCombinedWatchedTime() {
        var progress = new WatchProgress();
        for (int second = 0; second <= 14; second++) {
            progress.observe(second * 1000L, DURATION, second * 1000L, 1);
        }
        progress.breakSegment(); // Native buffering, then continuation at the same position.
        assertNull(progress.observe(14_000, DURATION, 16_000, 1));
        progress.observe(14_150, DURATION, 16_150, 1);
        progress.breakSegment(); // A source replacement lands much farther along the video.
        assertNull(progress.observe(90_000, DURATION, 17_000, 1));
        progress.observe(90_849, DURATION, 17_849, 1);
        assertNull(progress.take(false));
        progress.observe(90_850, DURATION, 17_850, 1);
        assertEquals(new WatchProgress.Range(0, 14_000), progress.take(false));
        assertEquals(new WatchProgress.Range(14_000, 14_150), progress.take(false));
        assertEquals(new WatchProgress.Range(90_000, 90_850), progress.take(false));
        assertNull(progress.take(true));
    }

    @Test public void rejectsClockDiscontinuitiesWithoutLosingAlreadyWatchedPlayback() {
        assertDiscontinuity(10_000, 1100, 1); // Forward jump exceeds the rate tolerance.
        assertDiscontinuity(500, 1100, 1); // Backwards seek.
        assertDiscontinuity(1000, 3001, 1); // First sample after a long polling gap.
        assertDiscontinuity(1000, 1000, 1); // Repeated clock tick.
        assertDiscontinuity(1000, 999, 1); // Reversed clock tick.
        assertDiscontinuity(1500, 1500, Double.NaN);
        assertDiscontinuity(1500, 1500, Double.POSITIVE_INFINITY);
        assertDiscontinuity(1500, 1500, 0);
        assertDiscontinuity(1500, 1500, -1);
    }

    @Test public void invalidMediaClockClearsTheSamplingBaseline() {
        assertInvalidMediaClock(-1, DURATION);
        assertInvalidMediaClock(DURATION + 1, DURATION);
        assertInvalidMediaClock(1500, 0);
    }

    @Test public void acceptsTheExactClockGapAndSpeedToleranceBoundaries() {
        var progress = new WatchProgress();
        progress.observe(0, DURATION, 0, 2);
        assertEquals(Long.valueOf(0), progress.observe(4350, DURATION, 2000, 2));
        assertNull(progress.observe(5701, DURATION, 2500, 2));
        assertEquals(new WatchProgress.Range(0, 4350), progress.take(true));
        assertNull(progress.take(true));
    }

    @Test public void fullQueueMakesTheOldest64RangesEligibleWithoutEvictingThem() {
        var progress = new WatchProgress();
        for (int i = 0; i < 63; i++) addRange(progress, i * 1000L, i * 10L, 1);
        assertNull(progress.take(false));

        addRange(progress, 63_000, 630, 1);
        // A contiguous sample may extend the last range even when no new range would fit.
        assertEquals(Long.valueOf(63_001), progress.observe(63_002, DURATION, 632, 1));
        progress.breakSegment();
        progress.observe(64_000, DURATION, 640, 1);
        assertEquals(Long.valueOf(64_000), progress.observe(64_001, DURATION, 641, 1));

        for (int i = 0; i < 63; i++) {
            assertEquals(new WatchProgress.Range(i * 1000L, i * 1000L + 1), progress.take(false));
        }
        assertEquals(new WatchProgress.Range(63_000, 63_002), progress.take(false));
        assertNull(progress.take(false));
        assertNull(progress.take(true));
    }

    @Test public void pauseMakesItsQualifiedTailAvailableToTheCurrentRegularDrain() {
        var progress = new WatchProgress();
        for (int second = 0; second <= 15; second++) {
            progress.observe(second * 1000L, DURATION, second * 1000L, 1);
        }
        assertEquals(new WatchProgress.Range(0, 15_000), progress.take(false));
        // The caller holds that write in flight; pausing can qualify its pending tail.
        addRange(progress, 40_000, 16_000, 249);
        progress.flushAfterCurrentWrite();
        assertNull(progress.take(false));
        addRange(progress, 60_000, 17_000, 251);
        progress.flushAfterCurrentWrite();
        addRange(progress, 80_000, 18_000, 300); // New playback after the pause.

        assertEquals(new WatchProgress.Range(40_000, 40_249), progress.take(false));
        assertEquals(new WatchProgress.Range(60_000, 60_251), progress.take(false));
        assertNull(progress.take(false));
        assertNull(progress.take(true));
        assertEquals(Long.valueOf(80_300), progress.observe(80_500, DURATION, 18_500, 1));
        assertEquals(new WatchProgress.Range(80_000, 80_500), progress.take(true));
        assertNull(progress.take(true));
    }

    private static void addRange(WatchProgress progress, long start, long tick, long length) {
        progress.breakSegment();
        progress.observe(start, DURATION, tick, 1);
        progress.observe(start + length, DURATION, tick + length, 1);
    }

    private static void assertDiscontinuity(long position, long tick, double rate) {
        var progress = new WatchProgress();
        progress.observe(0, DURATION, 0, 1);
        progress.observe(1000, DURATION, 1000, 1);
        assertNull(progress.observe(position, DURATION, tick, rate));
        assertEquals(Long.valueOf(position), progress.observe(position + 500, DURATION, tick + 500, 1));
        assertEquals(new WatchProgress.Range(0, 1000), progress.take(true));
        assertEquals(new WatchProgress.Range(position, position + 500), progress.take(true));
        assertNull(progress.take(true));
    }

    private static void assertInvalidMediaClock(long position, long duration) {
        var progress = new WatchProgress();
        progress.observe(500, DURATION, 0, 1);
        progress.observe(1000, DURATION, 500, 1);
        assertNull(progress.observe(position, duration, 1000, 1));
        assertNull(progress.observe(1000, DURATION, 1500, 1));
        assertEquals(Long.valueOf(1000), progress.observe(1500, DURATION, 2000, 1));
        assertEquals(new WatchProgress.Range(500, 1000), progress.take(true));
        assertEquals(new WatchProgress.Range(1000, 1500), progress.take(true));
        assertNull(progress.take(true));
    }
}
