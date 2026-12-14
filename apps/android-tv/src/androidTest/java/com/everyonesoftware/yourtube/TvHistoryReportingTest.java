package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class TvHistoryReportingTest {
    private static final String VIDEO = "synthetic01";
    private static final YouTubeAuth.WatchRecord RECORD = new YouTubeAuth.WatchRecord() {};

    @Test public void policyDefaultsOnButCannotEnableAnUnwiredTransport() {
        var prefs = prefs();
        try {
            var policy = new TvHistoryPolicy(prefs);
            assertTrue("Phone parity defaults to requested", policy.requested());
            assertFalse("An unavailable transport is never enabled", policy.enabled(false));
            assertTrue(policy.enabled(true));
        } finally {
            assertTrue(prefs.edit().clear().commit());
        }
    }

    @Test public void policyCommitsOptOutAndOptInAndNewInstancesReadThem() {
        var prefs = prefs();
        try {
            assertTrue(new TvHistoryPolicy(prefs).setRequested(false));
            var restored = new TvHistoryPolicy(prefs());
            assertFalse(restored.requested());
            assertFalse(restored.enabled(true));
            assertTrue(restored.setRequested(true));
            assertTrue(new TvHistoryPolicy(prefs()).requested());
        } finally {
            assertTrue(prefs.edit().clear().commit());
        }
    }

    private static android.content.SharedPreferences prefs() {
        // Instrumentation runs as the target UID. Use a dedicated fixture file, not TV Settings.
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        return context.getSharedPreferences("history-reporting-test", Context.MODE_PRIVATE);
    }

    @Test public void oneAcknowledgedStartOwnsSubsequentDisjointRanges() {
        var transport = new Fixture();
        var reporter = new TvHistoryReporting(VIDEO, transport, () -> true, () -> 100);
        reporter.progress(100, 800);
        reporter.start(12_000, 100);
        reporter.start(12_000, 900);
        reporter.progress(100, 800);
        reporter.progress(6_000, 7_000);
        reporter.progress(11_000, 13_000);
        assertEquals(List.of("start:12000:100", "100:800", "6000:7000"), transport.calls);
    }

    @Test public void unacknowledgedStartNeverReplaysOrAdmitsProgress() {
        var transport = new Fixture();
        transport.reply = null;
        var reporter = new TvHistoryReporting(VIDEO, transport, () -> true, () -> 100);
        reporter.start(12_000, 100);
        reporter.start(12_000, 100);
        reporter.progress(100, 800);
        assertEquals(List.of("start:12000:100"), transport.calls);
    }

    @Test public void retiredOwnershipDuringStartCannotAdmitAnotherWriteOrAcceptLateRecord() throws Exception {
        var owner = new AtomicBoolean(true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var transport = new Fixture() {
            @Override public YouTubeAuth.WatchRecord start(String id, long duration, long position, BooleanSupplier cancelled)
                    throws InterruptedException {
                var result = super.start(id, duration, position, cancelled);
                entered.countDown();
                assertTrue(release.await(4, TimeUnit.SECONDS));
                assertTrue("Retirement also reaches an in-flight transport", cancelled.getAsBoolean());
                return result; // Deliberately return even after cancellation.
            }
        };
        var reporter = new TvHistoryReporting(VIDEO, transport, owner::get, () -> 100);
        var write = new FutureTask<Void>(() -> { reporter.start(12_000, 100); return null; });
        new Thread(write).start();
        try {
            assertTrue(entered.await(4, TimeUnit.SECONDS));
            reporter.progress(100, 800);
            owner.set(false);
        } finally {
            release.countDown();
            write.get(5, TimeUnit.SECONDS);
        }
        // Even if a misbehaving caller reuses a predicate after a switch-back, the stale result is gone.
        owner.set(true);
        reporter.progress(100, 800);
        assertEquals(List.of("start:12000:100"), transport.calls);
    }

    @Test public void closeUsesOneDeadlineAcrossAnInflightWriteAndLaterFlush() {
        long[] now = { 100 };
        var transport = new Fixture() {
            @Override public void progress(YouTubeAuth.WatchRecord record, long start, long end, BooleanSupplier cancelled) {
                super.progress(record, start, end, cancelled);
                now[0] = 1600;
                assertTrue("The close deadline expires the active write", cancelled.getAsBoolean());
            }
        };
        var reporter = new TvHistoryReporting(VIDEO, transport, () -> true, () -> now[0]);
        reporter.start(12_000, 100);
        reporter.beginClose();
        now[0] = 1599;
        reporter.beginClose(); // Joining close cannot renew the budget.
        reporter.progress(100, 800);
        reporter.progress(800, 1500);
        assertEquals(List.of("start:12000:100", "100:800"), transport.calls);
    }

    @Test public void unavailableOwnerAndInvalidVideoSendNothing() {
        var transport = new Fixture();
        var disabled = new TvHistoryReporting(VIDEO, transport, () -> false, () -> 100);
        disabled.start(12_000, 100);
        var invalid = new TvHistoryReporting("bad id", transport, () -> true, () -> 100);
        invalid.start(12_000, 100);
        assertEquals(List.of(), transport.calls);
    }

    private static class Fixture implements TvHistoryReporting.Transport {
        final List<String> calls = new ArrayList<>();
        YouTubeAuth.WatchRecord reply = RECORD;

        @Override public YouTubeAuth.WatchRecord start(String id, long duration, long position, BooleanSupplier cancelled)
                throws InterruptedException {
            assertEquals(VIDEO, id);
            assertFalse(cancelled.getAsBoolean());
            calls.add("start:" + duration + ":" + position);
            return reply;
        }

        @Override public void progress(YouTubeAuth.WatchRecord record, long start, long end, BooleanSupplier cancelled) {
            assertSame(RECORD, record);
            assertFalse(cancelled.getAsBoolean());
            calls.add(start + ":" + end);
        }
    }
}
