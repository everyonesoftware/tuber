package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class TvSeekPreviewStateTest {
    @Test public void targetClampsAndFormatsTheSelectedTimestamp() {
        var state = new TvSeekPreviewState();
        assertEquals("0:00", state.target(-1, 900_000).time());
        assertEquals("1:05", state.target(65_999, 900_000).time());
        assertEquals("1:01:01", state.target(Long.MAX_VALUE, 3_661_999).time());
        assertNull(state.target(0, -1));
    }

    @Test public void cardFollowsTheSeekTrackAndClampsAtEitherStageEdge() {
        var state = new TvSeekPreviewState();
        assertEquals(12, state.target(0, 120_000).left(30, 970, 1_000, 200, 12));
        assertEquals(400, state.target(60_000, 120_000).left(30, 970, 1_000, 200, 12));
        assertEquals(788, state.target(120_000, 120_000).left(30, 970, 1_000, 200, 12));
        assertEquals(100, state.target(60_000, 120_000).left(80, 560, 720, 440, 12));
    }

    @Test public void retargetingAndDismissalRetireLateFramesEvenAtTheSameTimestamp() {
        var state = new TvSeekPreviewState();
        var original = state.target(1000, 9000);
        assertSame(original, state.target(1000, 9000));
        var newer = state.target(3000, 9000);
        assertFalse(state.owns(original));
        assertTrue(state.owns(newer));
        state.clear();
        assertFalse(state.owns(newer));
        var reopened = state.target(3000, 9000);
        assertFalse(state.owns(newer));
        assertTrue(state.owns(reopened));
        assertNull(state.target(0, 0));
        assertFalse(state.owns(reopened));
    }

    @Test public void oneActivationPerPressWithPairConsumedEvenAfterFocusMoves() {
        var state = new TvSeekPreviewState();
        var toggles = new AtomicInteger();
        assertFalse(state.activation(66, 2, true, true, false, toggles::incrementAndGet));
        assertTrue(state.activation(66, 3, true, true, true, toggles::incrementAndGet));
        assertTrue(state.activation(66, 3, true, false, true, toggles::incrementAndGet));
        assertFalse(state.activation(23, 3, false, false, false, toggles::incrementAndGet));
        assertTrue(state.activation(66, 3, false, false, false, toggles::incrementAndGet));
        assertEquals(1, toggles.get());
        assertTrue(state.activation(23, 4, true, true, true, toggles::incrementAndGet));
        assertTrue(state.activation(23, 4, false, false, true, toggles::incrementAndGet));
        assertEquals(2, toggles.get());
    }
}
