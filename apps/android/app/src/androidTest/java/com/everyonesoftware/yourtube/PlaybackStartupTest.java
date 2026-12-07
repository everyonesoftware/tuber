package com.everyonesoftware.yourtube;

import static com.everyonesoftware.yourtube.PlaybackStartup.Stage.ATTACHED;
import static com.everyonesoftware.yourtube.PlaybackStartup.Stage.FIRST_FRAME;
import static com.everyonesoftware.yourtube.PlaybackStartup.Stage.PLAYING;
import static com.everyonesoftware.yourtube.PlaybackStartup.Stage.READY;
import static com.everyonesoftware.yourtube.PlaybackStartup.Stage.RESOLVED;
import static org.junit.Assert.*;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class PlaybackStartupTest {
    private final AtomicLong clock = new AtomicLong(1_000);

    @Test public void retainsFirstTimestampPerMilestoneEvenWhenCallbacksArriveOutOfOrder() {
        PlaybackStartup startup = new PlaybackStartup(true, clock::get);
        startup.mark(RESOLVED);
        clock.set(1_012);
        startup.mark(ATTACHED);
        clock.set(1_020);
        startup.mark(PLAYING);
        assertEquals(-1, startup.milestoneMillis(FIRST_FRAME));
        clock.set(1_024);
        startup.mark(FIRST_FRAME);
        clock.set(1_028);
        startup.mark(READY);
        startup.mark(ATTACHED);
        assertEquals(0, startup.milestoneMillis(RESOLVED));
        assertEquals(12, startup.milestoneMillis(ATTACHED));
        assertEquals(20, startup.milestoneMillis(PLAYING));
        assertEquals(24, startup.milestoneMillis(FIRST_FRAME));
        assertEquals(28, startup.milestoneMillis(READY));
    }

    @Test public void localAttemptDoesNotRecordStreamResolution() {
        PlaybackStartup startup = new PlaybackStartup(false, clock::get);
        startup.mark(RESOLVED);
        assertEquals(-1, startup.milestoneMillis(RESOLVED));
    }

    @Test public void elapsedAdvancesOnlyWhileStartingOrRecordingLateMilestones() {
        PlaybackStartup startup = new PlaybackStartup(true, clock::get);
        clock.set(1_017);
        assertEquals(17, startup.elapsedMillis());
        startup.mark(PLAYING);
        clock.set(1_021);
        assertEquals(17, startup.elapsedMillis());
        startup.mark(FIRST_FRAME);
        clock.set(3_000);
        assertEquals(21, startup.elapsedMillis());
        assertEquals("Time to start stays at playback started, not the late first frame", 17, startup.totalMillis());
    }

    @Test public void failureFreezesElapsedAndKeepsOnlyMilestonesAlreadySeen() {
        PlaybackStartup startup = new PlaybackStartup(true, clock::get);
        clock.set(1_010);
        startup.mark(ATTACHED);
        clock.set(1_100);
        startup.failed();
        clock.set(3_000);
        startup.failed();
        startup.mark(READY);
        assertEquals(100, startup.elapsedMillis());
        assertEquals(10, startup.milestoneMillis(ATTACHED));
        assertEquals(-1, startup.milestoneMillis(READY));
    }

    @Test public void attemptsDoNotShareMilestones() {
        PlaybackStartup previous = new PlaybackStartup(true, clock::get);
        previous.mark(PLAYING);
        PlaybackStartup next = new PlaybackStartup(true, clock::get);
        assertEquals(-1, next.milestoneMillis(PLAYING));
    }
}
