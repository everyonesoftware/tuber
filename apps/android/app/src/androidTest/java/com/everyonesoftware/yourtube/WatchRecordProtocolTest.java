package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.OkHttpClient;
import org.json.JSONObject;
import org.junit.Test;

public final class WatchRecordProtocolTest {
    private static final String ORIGIN = "https://www.youtube.com";
    private static final String VIDEO = "abcdefghijk";
    private static final String SCRIPT = "/s/player/abc123/player_ias.vflset/en_US/base.js";
    private static final String AGENT = "Mozilla/5.0 (DirectFB; Linux x86_64) Cobalt/4.13031-qa (unlike Gecko) Starboard/1";
    private static final String TRACKING = "https://s.youtube.com/api/stats/watchtime?ei=one%2Btwo&vm=a%26b%3Dc&of=opaque+value&docid=decoy";
    private static final YouTubeAuth.Session SESSION = new YouTubeAuth.Session("fixture-access", "fixture-refresh", 60000);

    @Test public void startUsesExactFallbackProfileAndFixedEndpointForOwnerAndBrand() throws Exception {
        for (String page : new String[] {null, "brand-page"}) {
            var fixture = new Fixture();
            var identity = new YouTubeAuth.Identity("Identity", null, page);
            var record = fixture.client.recordWatchStart(SESSION, identity, VIDEO, 180125, 250, () -> false);
            assertNotNull(record);
            assertEquals(6, fixture.requests.size());
            assertEquals(ORIGIN + "/watch?v=" + VIDEO, fixture.requests.get(2).uri().toString());
            assertEquals(ORIGIN + SCRIPT, fixture.requests.get(3).uri().toString());
            for (Request request : fixture.requests.subList(0, 4)) {
                assertNull(request.body());
                assertFalse(request.headers().containsKey("Authorization"));
                assertFalse(request.headers().containsKey("X-Goog-PageId"));
            }
            for (Request request : fixture.requests) assertFalse(request.headers().containsKey("Cookie"));
            Request lookup = fixture.requests.get(4);
            assertEquals(ORIGIN + "/youtubei/v1/player", lookup.uri().toString());
            assertEquals(AGENT, lookup.headers().get("User-Agent"));
            assertEquals("7", lookup.headers().get("X-Youtube-Client-Name"));
            assertEquals("5.20260901", lookup.headers().get("X-Youtube-Client-Version"));
            assertEquals("fixture-visitor", lookup.headers().get("X-Goog-Visitor-Id"));
            JSONObject body = new JSONObject(lookup.body());
            assertEquals(VIDEO, body.getString("videoId"));
            String nonce = body.getString("cpn");
            assertTrue(nonce.matches("[A-Za-z0-9_-]{16}"));
            JSONObject context = body.getJSONObject("context"), client = context.getJSONObject("client"), user = context.getJSONObject("user");
            assertEquals(8, client.length());
            assertEquals("TVHTML5", client.getString("clientName"));
            assertEquals("5.20260901", client.getString("clientVersion"));
            assertEquals("WATCH", client.getString("clientScreen"));
            assertEquals(AGENT, client.getString("userAgent"));
            assertEquals("en", client.getString("acceptLanguage"));
            assertEquals("US", client.getString("acceptRegion"));
            assertEquals("0", client.getString("utcOffsetMinutes"));
            assertEquals("fixture-visitor", client.getString("visitorData"));
            assertEquals(page != null, user.has("onBehalfOfUser"));
            if (page != null) assertEquals(page, user.getString("onBehalfOfUser"));
            assertFalse(user.getBoolean("enableSafetyMode"));
            assertFalse(user.getBoolean("lockedSafetyMode"));
            JSONObject playback = body.getJSONObject("playbackContext");
            JSONObject content = playback.getJSONObject("contentPlaybackContext");
            assertEquals(24321, content.getInt("signatureTimestamp"));
            assertEquals(60000, content.getInt("lactMilliseconds"));
            assertEquals("HTML5_PREF_WANTS", content.getString("html5Preference"));
            JSONObject device = playback.getJSONObject("devicePlaybackCapabilities");
            assertTrue(device.getBoolean("supportsVp9Encoding"));
            assertFalse(device.getBoolean("supportXhr"));
            Request start = fixture.requests.get(5);
            assertEquals(ORIGIN + "/api/stats/playback?ns=yt&ver=2&docid=" + VIDEO
                    + "&len=180.125&cmt=0.25&cpn=" + nonce + "&ei=one%2Btwo&vm=a%26b%3Dc&of=opaque%20value", start.uri().toString());
            assertNull(start.body());
            assertNotEquals(AGENT, start.headers().get("User-Agent"));
            for (Request request : fixture.requests.subList(4, 6)) {
                assertEquals("Bearer fixture-access", request.headers().get("Authorization"));
                assertEquals(page, request.headers().get("X-Goog-PageId"));
                assertEquals(ORIGIN + "/tv", request.headers().get("Referer"));
            }
        }
    }

    @Test public void progressReusesAcknowledgedStartWithRotatedTokenAndExactDisjointRanges() throws Exception {
        var fixture = new Fixture();
        var identity = new YouTubeAuth.Identity("Brand", null, "brand-page");
        var record = fixture.client.recordWatchStart(SESSION, identity, VIDEO, 180125, 250, () -> false);
        assertEquals("WatchRecord[redacted]", record.toString());
        var refreshed = new YouTubeAuth.Session("fixture-rotated", "fixture-rotated-refresh", 60000);
        fixture.client.recordWatchProgress(refreshed, identity, record, 250, 10125, () -> false);
        fixture.client.recordWatchProgress(refreshed, identity, record, 175000, 180125, () -> false);
        // The 500-ms gate qualifies a batch; an individual disjoint interval can be shorter.
        fixture.client.recordWatchProgress(refreshed, identity, record, 11000, 11010, () -> false);
        assertEquals(9, fixture.requests.size());
        String nonce = new JSONObject(fixture.requests.get(4).body()).getString("cpn");
        String prefix = ORIGIN + "/api/stats/watchtime?ns=yt&ver=2&docid=" + VIDEO + "&len=180.125";
        String suffix = "&cpn=" + nonce + "&ei=one%2Btwo&vm=a%26b%3Dc&of=opaque%20value";
        assertEquals(prefix + "&st=0.25&et=10.125&cmt=10.125" + suffix, fixture.requests.get(6).uri().toString());
        assertEquals(prefix + "&st=175&et=180.125&cmt=180.125" + suffix, fixture.requests.get(7).uri().toString());
        assertEquals(prefix + "&st=11&et=11.01&cmt=11.01" + suffix, fixture.requests.get(8).uri().toString());
        for (Request request : fixture.requests.subList(6, 9)) {
            assertEquals("Bearer fixture-rotated", request.headers().get("Authorization"));
            assertEquals("brand-page", request.headers().get("X-Goog-PageId"));
            assertEquals(ORIGIN + "/tv", request.headers().get("Referer"));
            assertEquals(fixture.requests.get(5).headers().get("User-Agent"), request.headers().get("User-Agent"));
            assertNull(request.body());
            assertEquals(0, request.limit());
        }
    }

    @Test public void invalidRangesAndForeignHandlesNeverDispatch() throws Exception {
        var fixture = new Fixture();
        var identity = new YouTubeAuth.Identity("Owner", null, null);
        var record = fixture.client.recordWatchStart(SESSION, identity, VIDEO, 180000, 0, () -> false);
        for (long[] range : new long[][] {{-1, 1}, {10, 9}, {0, 0}, {179999, 180001}}) {
            assertThrows(YouTubeAuth.Failure.class,
                    () -> fixture.client.recordWatchProgress(SESSION, identity, record, range[0], range[1], () -> false));
        }
        assertThrows(YouTubeAuth.Failure.class, () -> fixture.client.recordWatchProgress(SESSION,
                new YouTubeAuth.Identity("Owner", null, null), record, 0, 1, () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> fixture.client.recordWatchProgress(SESSION, identity, null, 0, 1, () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> fixture.client.recordWatchProgress(SESSION, identity,
                new YouTubeAuth.WatchRecord() { }, 0, 1, () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> fixture.client.recordWatchProgress(
                new YouTubeAuth.Session("expired", "fixture-refresh", 0), identity, record, 0, 1, () -> false));
        var foreign = new Fixture();
        assertThrows(YouTubeAuth.Failure.class, () -> foreign.client.recordWatchProgress(SESSION, identity, record, 0, 1, () -> false));
        assertEquals(6, fixture.requests.size());
        assertTrue(foreign.requests.isEmpty());
    }

    @Test public void unsupportedDiscoveryNeverUsesTheBearerOrWrites() {
        String[] pages = {"{}", "{\"jsUrl\":\"https://example.invalid" + SCRIPT + "\"}",
                "{\"jsUrl\":\"" + SCRIPT + "\",\"PLAYER_JS_URL\":\"" + SCRIPT.replace("abc123", "other") + "\"}"};
        for (String page : pages) {
            var fixture = new Fixture();
            fixture.page = page;
            assertThrows(YouTubeAuth.Failure.class, () -> fixture.start(() -> false));
            assertEquals(3, fixture.requests.size());
        }
        for (String script : new String[] {"{}", "{signatureTimestamp:0}", "{signatureTimestamp:123.4}",
                "{signatureTimestamp:24321,'signatureTimestamp':24322}", "{signatureTimestamp:24321,\"signatureTimestamp\":24321x}"}) {
            var fixture = new Fixture();
            fixture.script = script;
            assertThrows(YouTubeAuth.Failure.class, () -> fixture.start(() -> false));
            assertEquals(4, fixture.requests.size());
        }
    }

    @Test public void escapedScriptPathAndMatchingQuotedTimestampsAreAccepted() throws Exception {
        var fixture = new Fixture();
        fixture.page = "{\"PLAYER_JS_URL\":\"" + SCRIPT.replace("/", "\\/") + "\",\"jsUrl\":\"" + SCRIPT + "\"}";
        fixture.script = "{'signatureTimestamp' : 24321, \"signatureTimestamp\" : 24321 }";
        fixture.start(() -> false);
        assertEquals(6, fixture.requests.size());
    }

    @Test public void playerMustBePlayableAndMatchVideoBeforeSendingAnyTracking() {
        String[] replies = {player("UNPLAYABLE", VIDEO, TRACKING), player("OK", "zyxwvutsrqp", TRACKING),
                player("OK", VIDEO, TRACKING).replace("videostatsWatchtimeUrl", "videostatsPlaybackUrl"),
                player("OK", VIDEO, TRACKING).replace("\"playbackTracking\"", "\"loggedOut\":false,\"decoy\":{\"loggedOut\":true},\"playbackTracking\""),
                player("OK", VIDEO, TRACKING).replace("\"playbackTracking\"", "\"tvSignInRenderer\":{},\"playbackTracking\"")};
        for (String reply : replies) {
            var fixture = new Fixture();
            fixture.player = reply;
            assertThrows(YouTubeAuth.Failure.class, () -> fixture.start(() -> false));
            assertEquals(5, fixture.requests.size());
        }
    }

    @Test public void invalidTrackingOriginsOrOpaqueFieldsNeverWrite() {
        String[] urls = {TRACKING.replace("https:", "http:"), TRACKING.replace("s.youtube.com", "s.youtube.com.example.invalid"),
                TRACKING.replace("s.youtube.com", "s.youtube.com:444"), TRACKING.replace("s.youtube.com", "user@s.youtube.com"),
                TRACKING.replace("/watchtime", "/playback"), TRACKING + "#fragment", TRACKING + "&%65i=second",
                TRACKING.replace("&of=opaque+value", ""), TRACKING.replace("&of=opaque+value", "&of=+%20"),
                TRACKING.replace("&of=opaque+value", "&of=bad%0A"), TRACKING.replace("&of=opaque+value", "&of=bad%FF")};
        for (String url : urls) {
            var fixture = new Fixture();
            fixture.player = player("OK", VIDEO, url);
            assertThrows(YouTubeAuth.Failure.class, () -> fixture.start(() -> false));
            assertEquals(5, fixture.requests.size());
        }
    }

    @Test public void unsuccessfulOrAmbiguousWritesAreNeverRepeated() throws Exception {
        var rejected = new Fixture();
        rejected.startStatus = 302;
        assertSanitized(assertThrows(YouTubeAuth.Failure.class, () -> rejected.start(() -> false)));
        assertEquals(6, rejected.requests.size());

        var fixture = new Fixture();
        var record = fixture.start(() -> false);
        fixture.progressStatus = 503;
        assertSanitized(assertThrows(YouTubeAuth.Failure.class,
                () -> fixture.client.recordWatchProgress(SESSION, fixture.owner, record, 0, 1, () -> false)));
        assertEquals(7, fixture.requests.size());
        fixture.writeFailure = true;
        assertSanitized(assertThrows(YouTubeAuth.Failure.class,
                () -> fixture.client.recordWatchProgress(SESSION, fixture.owner, record, 1, 2, () -> false)));
        assertEquals(8, fixture.requests.size());
    }

    @Test public void cancelledGuardRejectsLookupReturnAndLateAcknowledgementWithoutThreadInterruption() throws Exception {
        var cancelled = new AtomicBoolean();
        var lookup = new Fixture();
        lookup.afterLookup = () -> cancelled.set(true);
        assertThrows(InterruptedException.class, () -> lookup.start(cancelled::get));
        assertEquals(5, lookup.requests.size());

        cancelled.set(false);
        var write = new Fixture();
        write.afterWrite = () -> cancelled.set(true);
        assertThrows(InterruptedException.class, () -> write.start(cancelled::get));
        assertEquals(6, write.requests.size());

        var progress = new Fixture();
        var record = progress.start(() -> false);
        assertThrows(InterruptedException.class, () -> progress.client.recordWatchProgress(
                SESSION, progress.owner, record, 0, 1, cancelled::get));
        assertEquals(6, progress.requests.size());
    }

    @Test public void cancellationGuardCancelsAnInFlightOkHttpCallWithoutThreadInterruption() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            entered.countDown();
            try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException(); }
            catch (InterruptedException e) { throw new IOException(); }
            throw new IOException();
        }).build();
        var call = new java.util.concurrent.atomic.AtomicReference<okhttp3.Call>();
        var transport = new TvYouTubeAuth.HttpTransport(request -> {
            var created = client.newCall(request);
            call.set(created);
            return created;
        });
        var worker = new FutureTask<>(() -> assertThrows(InterruptedException.class, () ->
                transport.fetch(URI.create(ORIGIN + "/watch?v=" + VIDEO), Collections.emptyMap(), null, 1024, cancelled::get)));
        Thread thread = new Thread(worker);
        thread.start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            cancelled.set(true);
            assertNotNull(worker.get(2, TimeUnit.SECONDS));
            assertTrue(call.get().isCanceled());
        } finally {
            release.countDown();
            client.dispatcher().executorService().shutdown();
        }
    }

    private static void assertSanitized(YouTubeAuth.Failure error) {
        assertNull(error.getCause());
        assertFalse(error.toString().contains("fixture-response-marker"));
    }

    private record Request(URI uri, Map<String, String> headers, String body, int limit) { }
    private static final class Fixture {
        final ArrayList<Request> requests = new ArrayList<>();
        final TvYouTubeAuth client = new TvYouTubeAuth(this::fetch, () -> 0, ignored -> fail("Unexpected delay"));
        final YouTubeAuth.Identity owner = new YouTubeAuth.Identity("Owner", null, null);
        String page = "{\"jsUrl\":\"" + SCRIPT + "\"}";
        String script = "{signatureTimestamp:24321,other:1}";
        String player = player("OK", VIDEO, TRACKING);
        int startStatus = 204;
        int progressStatus = 204;
        Runnable afterLookup = () -> { };
        Runnable afterWrite = () -> { };
        boolean writeFailure;

        YouTubeAuth.WatchRecord start(java.util.function.BooleanSupplier cancelled) throws YouTubeAuth.Failure, InterruptedException {
            return client.recordWatchStart(SESSION, owner, VIDEO, 180000, 0, cancelled);
        }

        TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit) throws IOException {
            requests.add(new Request(uri, headers, body, limit));
            return switch (uri.getRawPath()) {
                case "/tv" -> new TvYouTubeAuth.Reply(200, "id=\"base-js\" src=\"/fixture-tv.js\" \"visitorData\":\"fixture-visitor\"");
                case "/fixture-tv.js" -> new TvYouTubeAuth.Reply(200, "clientId:\"fixture.apps.googleusercontent.com\",abc:\"fixtureSecret\"");
                case "/watch" -> new TvYouTubeAuth.Reply(200, page);
                case SCRIPT -> new TvYouTubeAuth.Reply(200, script);
                case "/youtubei/v1/player" -> {
                    afterLookup.run();
                    yield new TvYouTubeAuth.Reply(200, player);
                }
                case "/api/stats/playback", "/api/stats/watchtime" -> {
                    afterWrite.run();
                    if (writeFailure) throw new IOException("fixture-response-marker");
                    yield new TvYouTubeAuth.Reply("/api/stats/playback".equals(uri.getRawPath()) ? startStatus : progressStatus, "fixture-response-marker");
                }
                default -> throw new AssertionError("Unexpected fixture route");
            };
        }
    }

    private static String player(String status, String id, String url) {
        return "{\"playabilityStatus\":{\"status\":\"" + status + "\"},\"videoDetails\":{\"videoId\":\"" + id
                + "\"},\"playbackTracking\":{\"videostatsWatchtimeUrl\":{\"baseUrl\":" + JSONObject.quote(url) + "}}}";
    }
}
