package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class TvHistoryCaptureTest {
    private static final String VIDEO = "synthetic01";
    private static final String FIRST = "fixture-route-one", SECOND = "fixture-route-two";
    private static final String SCRIPT = "/s/player/abc123/player_ias.vflset/en_US/base.js";

    @Test public void coldAndNearExpiryCaptureNeverRefreshOrRewriteVault() throws Exception {
        try (Fixture f = new Fixture(60)) {
            var accounts = f.accounts();
            var selected = worker(accounts::load).selection();
            byte[] coldVault = Files.readAllBytes(f.vault);
            assertNull(worker(() -> accounts.captureHistoryReporting(selected)));
            assertEquals(0, f.requests.get());
            assertArrayEquals(coldVault, Files.readAllBytes(f.vault));
            assertNotNull(worker(() -> accounts.prepareRead(selected, () -> false)));
            byte[] warmVault = Files.readAllBytes(f.vault);
            int before = f.requests.get();
            assertNull(worker(() -> accounts.captureHistoryReporting(selected)));
            assertEquals(before, f.requests.get());
            assertEquals(1, f.refreshes.get());
            assertArrayEquals(warmVault, Files.readAllBytes(f.vault));
        }
    }

    @Test public void sameLabelSwitchAwayAndBackDuringLookupRetiresReporting() throws Exception {
        try (Fixture f = new Fixture(3600)) {
            var reader = f.accounts();
            var writer = f.accounts();
            var first = worker(reader::load);
            assertNotNull(worker(() -> reader.prepareRead(first.selection(), () -> false)));
            int before = f.requests.get();
            var old = worker(() -> reader.captureHistoryReporting(first.selection()));
            assertNotNull(old);
            assertEquals(before, f.requests.get());
            f.holdLookup = true;
            var pending = new FutureTask<>(() -> old.start(VIDEO, 12_000, 250, () -> false));
            new Thread(pending, "fixture-reporting").start();
            TvAccounts.Directory back;
            try {
                assertTrue(f.lookup.await(8, TimeUnit.SECONDS));
                var switched = worker(() -> writer.switchTo(f.secondSlot));
                assertEquals(first.active().profileLabel(), switched.active().profileLabel());
                assertNotSame(first.selection(), switched.selection());
                assertFalse(old.isCurrent());
                back = worker(() -> writer.switchTo(f.firstSlot));
                assertNotSame(first.selection(), back.selection());
                assertFalse(old.isCurrent());
            } finally {
                f.release.countDown();
            }
            assertNull(pending.get(8, TimeUnit.SECONDS));
            assertEquals(0, f.starts.get());
            assertEquals(1, f.refreshes.get());
            assertNull(worker(() -> reader.captureHistoryReporting(first.selection())));
            var current = worker(() -> reader.captureHistoryReporting(back.selection()));
            assertNotNull(current);
            assertNotNull(current.start(VIDEO, 12_000, 250, () -> false));
            assertEquals(FIRST, f.startRoute);
            assertEquals(1, f.refreshes.get());
            var switched = worker(() -> writer.switchTo(f.secondSlot));
            assertNotNull(worker(() -> writer.prepareRead(switched.selection(), () -> false)));
            var second = worker(() -> writer.captureHistoryReporting(switched.selection()));
            assertNotNull(second);
            assertNotNull(second.start(VIDEO, 12_000, 250, () -> false));
            assertEquals(SECOND, f.startRoute);
            assertEquals(2, f.refreshes.get());
        }
    }

    @Test public void newSessionOnSameSelectionRetiresOldCacheAndSignOutRetiresNewCache() throws Exception {
        try (Fixture f = new Fixture(3600)) {
            var first = f.accounts();
            var second = f.accounts();
            var selection = worker(first::load).selection();
            assertNotNull(worker(() -> first.prepareRead(selection, () -> false)));
            var old = worker(() -> first.captureHistoryReporting(selection));
            assertNotNull(old);
            assertNotNull(worker(() -> second.prepareRead(selection, () -> false)));
            assertSame(selection, worker(second::load).selection());
            assertFalse(old.isCurrent());
            assertNull(worker(() -> first.captureHistoryReporting(selection)));
            var current = worker(() -> second.captureHistoryReporting(selection));
            assertNotNull(current);
            assertTrue(current.isCurrent());
            worker(() -> first.signOut(f.firstSlot));
            assertFalse(current.isCurrent());
            assertNull(current.start(VIDEO, 12_000, 250, () -> false));
            assertEquals(0, f.starts.get());
            assertEquals(2, f.refreshes.get());
        }
    }

    private static <T> T worker(Callable<T> operation) throws Exception {
        return TvAccounts.WORKER.submit(operation).get(8, TimeUnit.SECONDS);
    }

    private static final class Fixture implements TvAccounts.HistoryFixtureTransport, AutoCloseable {
        final File root = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getCacheDir().toPath(), "tv-history-capture-").toFile();
        final Path vault = root.toPath().resolve("accounts.enc");
        final String alias = "tv-history-capture." + UUID.randomUUID();
        final String firstSlot = UUID.randomUUID().toString(), secondSlot = UUID.randomUUID().toString();
        final AtomicInteger requests = new AtomicInteger(), refreshes = new AtomicInteger(), starts = new AtomicInteger();
        final CountDownLatch lookup = new CountDownLatch(1), release = new CountDownLatch(1);
        final int lifetime;
        volatile boolean holdLookup;
        volatile String startRoute;

        Fixture(int lifetime) throws Exception {
            this.lifetime = lifetime;
            var rows = new JSONArray().put(row(firstSlot, FIRST)).put(row(secondSlot, SECOND));
            new TvAccountStore(root, alias).save(rows.toString().getBytes(StandardCharsets.UTF_8));
        }
        TvAccounts accounts() { return new TvAccounts(root, alias, this); }
        private static JSONObject row(String slot, String page) throws Exception {
            return new JSONObject().put("slot", slot).put("account", "Same Account Label").put("profile", "Same Profile Label")
                    .put("grant", "fixture-grant").put("route", page).put("refreshing", false);
        }
        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws InterruptedException {
            assertEquals("https", uri.getScheme());
            assertEquals("www.youtube.com", uri.getHost());
            requests.incrementAndGet();
            return switch (uri.getRawPath()) {
                case "/tv" -> ok("id=\"base-js\" src=\"/fixture-tv.js\"");
                case "/fixture-tv.js" -> ok("clientId:\"fixture.apps.googleusercontent.com\",abc:\"fixtureSecret\"");
                case "/o/oauth2/token" -> {
                    refreshes.incrementAndGet();
                    yield ok("{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-grant\",\"expires_in\":" + lifetime + "}");
                }
                case "/watch" -> ok("{\"jsUrl\":\"" + SCRIPT + "\"}");
                case SCRIPT -> ok("{signatureTimestamp:24321,other:1}");
                case "/youtubei/v1/player" -> {
                    assertEquals("Bearer fixture-access", headers.get("Authorization"));
                    if (holdLookup) {
                        holdLookup = false;
                        lookup.countDown();
                        assertTrue(release.await(12, TimeUnit.SECONDS));
                    }
                    yield ok("{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"" + VIDEO
                            + "\"},\"playbackTracking\":{\"videostatsWatchtimeUrl\":{\"baseUrl\":"
                            + "\"https://s.youtube.com/api/stats/watchtime?ei=one&vm=two&of=three\"}}}");
                }
                case "/api/stats/playback" -> {
                    starts.incrementAndGet();
                    startRoute = headers.get("X-Goog-PageId");
                    yield new TvYouTubeAuth.Reply(204, "");
                }
                default -> throw new AssertionError("Unexpected synthetic route");
            };
        }
        private static TvYouTubeAuth.Reply ok(String body) { return new TvYouTubeAuth.Reply(200, body); }
        @Override public void close() throws Exception {
            release.countDown();
            TvAccountStore.keyStore().deleteEntry(alias + TvAccountStore.KEY_SUFFIX);
            try (var files = Files.walk(root.toPath())) {
                for (Path path : files.sorted(java.util.Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList())) {
                    Files.delete(path);
                }
            }
        }
    }
}
