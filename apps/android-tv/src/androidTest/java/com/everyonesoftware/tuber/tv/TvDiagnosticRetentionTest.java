package com.everyonesoftware.tuber.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvDiagnosticRetentionTest {
    private static final long NOW = Instant.parse("2026-12-17T20:00:00Z").toEpochMilli();

    @Test public void expiryAtSevenDaysAndIncompleteRowsAreRemoved() {
        long boundary = NOW - TvDiagnosticRetention.MAX_AGE_MS;
        String recent = row(boundary + 1, "INFO HOME");
        String last = row(NOW, "ERROR PLAY_PLAYER_ERROR 4001");
        String input = row(boundary, "INFO HISTORY") + recent + row(NOW + 1, "INFO SETTINGS")
                + row(NOW, "WARN user@example.test") + last + "partial";
        assertEquals(recent + last, retain(input, 0));
    }

    @Test public void sizeCapLeavesRoomForAppendAndKeepsNewestCompleteRows() {
        String old = row(NOW - 1, "INFO HOME");
        String filler = row(NOW, "INFO SEARCH");
        String recent = row(NOW, "ERROR PLAY_PLAYER_ERROR 4001");
        int reserve = 4096;
        var rows = new StringBuilder(old);
        for (int i = 0; i < 8000; i++) rows.append(filler);
        String kept = retain(rows.append(recent).toString(), reserve);
        assertFalse(kept.contains(old));
        assertTrue(kept.startsWith(filler));
        assertTrue(kept.endsWith(recent));
        assertTrue(kept.length() <= TvDiagnosticRetention.MAX_BYTES - reserve);
        assertTrue(kept.length() + filler.length() > TvDiagnosticRetention.MAX_BYTES - reserve);
    }

    private static String row(long time, String event) { return Instant.ofEpochMilli(time) + " " + event + "\n"; }

    @Test public void failedPreferenceStillStopsRecordingAndAttemptsDeletion() {
        var order = new StringBuilder();
        assertThrows(IOException.class, () -> TvDiagnostics.revoke(() -> order.append('S'),
                () -> { order.append('P'); throw new IOException(); }, () -> order.append('D')));
        assertEquals("SPD", order.toString());
    }

    @Test public void failedDeletionDoesNotUndoStoppingOrPersistedOff() {
        var order = new StringBuilder();
        assertThrows(IOException.class, () -> TvDiagnostics.revoke(() -> order.append('S'),
                () -> order.append('P'), () -> { order.append('D'); throw new IOException(); }));
        assertEquals("SPD", order.toString());
    }

    @Test public void coldConsentFailsClosedIfEitherRevocationWriteFails() throws IOException {
        var directory = InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir().toPath();
        var marker = Files.createTempFile(directory, "diagnostics-consent-", ".test");
        try {
            assertTrue(TvDiagnostics.permitted(true, marker));
            TvDiagnostics.revokeConsent(() -> Files.delete(marker), () -> { throw new IOException(); });
            assertFalse(TvDiagnostics.permitted(true, marker));
            Files.createFile(marker);
            var preference = new AtomicBoolean(true);
            TvDiagnostics.revokeConsent(() -> { throw new IOException(); }, () -> preference.set(false));
            assertTrue(Files.isRegularFile(marker));
            assertFalse(TvDiagnostics.permitted(preference.get(), marker));
            assertThrows(IOException.class, () -> TvDiagnostics.revokeConsent(
                    () -> { throw new IOException(); }, () -> { throw new IOException(); }));
        } finally { Files.deleteIfExists(marker); }
    }

    private static String retain(String input, int reserve) {
        return new String(TvDiagnosticRetention.retain(input.getBytes(StandardCharsets.US_ASCII), NOW, reserve),
                StandardCharsets.US_ASCII);
    }
}
