package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;

public final class TvHistoryTransportTest {
    private static final String VIDEO = "synthetic01";
    private static final String LOOKUP = "/youtubei/v1/player";
    private static final String START = "/api/stats/playback";
    private static final String PROGRESS = "/api/stats/watchtime";
    private static final String SCRIPT = "/s/player/abc123/player_ias.vflset/en_US/base.js";
    private static final YouTubeAuth.WatchRecord UNKNOWN = new YouTubeAuth.WatchRecord() {};

    @Test public void differentOrRetiredSelectionCannotAdmitEvenWithTheSameRoute() {
        Fixture f = new Fixture();
        Epoch sameValues = new Epoch("slot", "brand-page");
        assertEquals(f.epoch, sameValues);
        assertNull(f.admit(sameValues));
        f.selection.set(sameValues);
        assertNull(f.admit(f.epoch));
        assertTrue(f.calls.isEmpty());
    }

    @Test public void switchAwayAndBackDuringLookupNeverDispatchesStart() {
        Fixture f = new Fixture();
        TvHistoryReporting reporter = f.reporter();
        f.beforeReply = path -> {
            if (LOOKUP.equals(path)) {
                f.selection.set(new Epoch("slot", null));
                f.selection.set(new Epoch("slot", "brand-page"));
            }
        };
        reporter.start(12_000, 250);
        reporter.progress(250, 1000);
        assertEquals(List.of("/tv", "/fixture-tv.js", "/watch", SCRIPT, LOOKUP), f.paths());
    }

    @Test public void thresholdAndExpiryAtWriteBoundaryDropWithoutRefresh() {
        Fixture f = new Fixture();
        f.now.set(60_000); // exactly 60s remaining is already too stale
        assertNull(f.admit(f.epoch));
        assertTrue(f.calls.isEmpty());
        f.now.set(59_999);
        TvHistoryReporting reporter = f.reporter();
        f.beforeReply = path -> { if (LOOKUP.equals(path)) f.now.set(60_000); };
        reporter.start(12_000, 250);
        reporter.progress(250, 1000);
        assertEquals(List.of("/tv", "/fixture-tv.js", "/watch", SCRIPT, LOOKUP), f.paths());
    }

    @Test public void progressWaitsForAcknowledgementAndUsesTheSameBrandAndNonce() throws Exception {
        Fixture f = new Fixture();
        TvHistoryAccountTransport adapter = f.admit(f.epoch);
        assertNotNull(adapter);
        TvHistoryReporting reporter = f.reporter(adapter);
        CountDownLatch startSent = new CountDownLatch(1), acknowledge = new CountDownLatch(1);
        f.beforeReply = path -> {
            if (START.equals(path)) {
                startSent.countDown();
                assertTrue(acknowledge.await(4, TimeUnit.SECONDS));
            }
        };
        var start = new FutureTask<Void>(() -> { reporter.start(12_000, 250); return null; });
        new Thread(start, "fixture-watch-start").start();
        try {
            assertTrue(startSent.await(4, TimeUnit.SECONDS));
            reporter.progress(250, 1000);
            adapter.progress(UNKNOWN, 250, 1000, () -> false);
            assertEquals(0, Collections.frequency(f.paths(), PROGRESS));
        } finally {
            acknowledge.countDown();
            start.get(5, TimeUnit.SECONDS);
        }
        reporter.progress(250, 1000);
        assertEquals(List.of("/tv", "/fixture-tv.js", "/watch", SCRIPT, LOOKUP, START, PROGRESS), f.paths());
        for (Request request : f.calls.subList(0, 4)) assertFalse(request.headers().containsKey("Authorization"));
        for (Request request : f.calls.subList(4, 7)) {
            assertEquals("Bearer fixture-access", request.headers().get("Authorization"));
            assertEquals("brand-page", request.headers().get("X-Goog-PageId"));
            assertFalse(request.headers().containsKey("Cookie"));
        }
        String nonce = new JSONObject(f.calls.get(4).body()).getString("cpn");
        assertTrue(f.calls.get(5).uri().getRawQuery().contains("&cmt=0.25&cpn=" + nonce + "&"));
        assertTrue(f.calls.get(6).uri().getRawQuery().contains("&st=0.25&et=1&cmt=1&cpn=" + nonce + "&"));
    }

    @Test public void ambiguousStartIsNotReplayedAndNeverAuthorizesProgress() {
        Fixture f = new Fixture();
        f.beforeReply = path -> { if (START.equals(path)) throw new IOException(); };
        TvHistoryReporting reporter = f.reporter();
        reporter.start(12_000, 250);
        reporter.start(12_000, 500);
        reporter.progress(250, 1000);
        assertEquals(List.of("/tv", "/fixture-tv.js", "/watch", SCRIPT, LOOKUP, START), f.paths());
    }

    @Test public void ambiguousProgressDoesNotReplayAndSessionRetirementStopsLaterRanges() {
        Fixture f = new Fixture();
        var reporter = f.reporter();
        reporter.start(12_000, 250);
        f.beforeReply = path -> { if (PROGRESS.equals(path)) throw new IOException(); };
        reporter.progress(250, 1000);
        f.beforeReply = path -> {};
        reporter.progress(2000, 3000);
        f.sessionCurrent.set(false); // rotation/sign-out may invalidate a token without changing the route
        reporter.progress(3000, 4000);
        List<String> progress = f.calls.stream().filter(r -> PROGRESS.equals(r.uri().getRawPath()))
                .map(r -> r.uri().getRawQuery()).collect(java.util.stream.Collectors.toList());
        assertEquals(2, progress.size());
        assertTrue(progress.get(0).contains("&st=0.25&et=1&"));
        assertTrue(progress.get(1).contains("&st=2&et=3&"));
    }

    private record Epoch(String slot, String route) {}
    private record Request(URI uri, Map<String, String> headers, String body) {}
    private interface Hook { void beforeReply(String path) throws IOException, InterruptedException; }

    private static final class Fixture {
        final AtomicLong now = new AtomicLong();
        final Epoch epoch = new Epoch("slot", "brand-page");
        final AtomicReference<Epoch> selection = new AtomicReference<>(epoch);
        final AtomicBoolean sessionCurrent = new AtomicBoolean(true);
        final List<Request> calls = Collections.synchronizedList(new ArrayList<>());
        Hook beforeReply = path -> {};
        final TvYouTubeAuth client = new TvYouTubeAuth(this::fetch, now::get, ignored -> fail("Unexpected polling"));

        TvHistoryAccountTransport admit(Epoch expected) {
            var snapshot = new TvHistoryAccountTransport.CachedSelection(epoch,
                    () -> selection.get() == epoch && sessionCurrent.get(),
                    new YouTubeAuth.Identity("Fixture", null, epoch.route()), "fixture-access", 120_000);
            return TvHistoryAccountTransport.admit(expected, snapshot, client, now::get);
        }

        TvHistoryReporting reporter() { return reporter(admit(epoch)); }
        TvHistoryReporting reporter(TvHistoryAccountTransport adapter) {
            assertNotNull(adapter);
            return new TvHistoryReporting(VIDEO, adapter, adapter::isCurrent, () -> 0);
        }
        List<String> paths() {
            synchronized (calls) {
                return calls.stream().map(r -> r.uri().getRawPath()).collect(java.util.stream.Collectors.toList());
            }
        }

        private TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws IOException, InterruptedException {
            assertEquals("https", uri.getScheme());
            assertEquals("www.youtube.com", uri.getHost());
            String path = uri.getRawPath();
            calls.add(new Request(uri, headers, body));
            beforeReply.beforeReply(path);
            return switch (path) {
                case "/tv" -> new TvYouTubeAuth.Reply(200, "id=\"base-js\" src=\"/fixture-tv.js\" \"visitorData\":\"fixture-visitor\"");
                case "/fixture-tv.js" -> new TvYouTubeAuth.Reply(200, "clientId:\"fixture.apps.googleusercontent.com\",abc:\"fixtureSecret\"");
                case "/watch" -> new TvYouTubeAuth.Reply(200, "{\"jsUrl\":\"" + SCRIPT + "\"}");
                case SCRIPT -> new TvYouTubeAuth.Reply(200, "{signatureTimestamp:24321,other:1}");
                case LOOKUP -> new TvYouTubeAuth.Reply(200, "{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\""
                        + VIDEO + "\"},\"playbackTracking\":{\"videostatsWatchtimeUrl\":{\"baseUrl\":"
                        + "\"https://s.youtube.com/api/stats/watchtime?ei=one&vm=two&of=three\"}}}");
                case START, PROGRESS -> new TvYouTubeAuth.Reply(204, "");
                default -> throw new AssertionError("Unexpected reporting route (including refresh)");
            };
        }
    }
}
