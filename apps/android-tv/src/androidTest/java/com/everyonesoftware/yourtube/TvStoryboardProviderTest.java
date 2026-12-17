package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

public final class TvStoryboardProviderTest {
    private static final String VIDEO = "AbCdEf123_-";
    private static final String TEMPLATE = "https://i.ytimg.com/sb/" + VIDEO + "/storyboard3_L$L/$N.jpg?sqp=fixture%3D";
    private static final String LEVELS = "|48#27#100#10#10#0#default#rs$zero"
            + "|80#45#128#5#5#5000#M$M#rs$one|159#90#128#5#5#5000#M$M#rs$two";
    private static final long EXPIRES = 2000;

    @Test public void discoversTimedFramesWithoutRequestingImages() throws Exception {
        var requests = new AtomicInteger();
        var provider = new TvStoryboardProvider(VIDEO, client -> client.addInterceptor(chain -> {
            requests.incrementAndGet();
            throw new AssertionError("Discovery must not request images");
        }), () -> 1000);
        provider.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
        var first = provider.frameAt(0);
        assertNotNull("The current player response supplies a timed sheet", first);
        assertFrame(first, 0, 0, 0);
        assertFrame(provider.frameAt(124_999), 0, 640, 360);
        assertFrame(provider.frameAt(125_000), 1, 0, 0);
        assertFrame(provider.frameAt(639_999), 5, 320, 0);
        assertNull(provider.frameAt(640_000));
        assertNull(provider.frameAt(-1));
        assertEquals(0, requests.get());
    }

    @Test public void acceptsOnlyAnExactPlayableSameVideoVodSpec() throws Exception {
        for (String template : new String[]{
                TEMPLATE.replace("https:", "http:"), TEMPLATE.replace("i.ytimg.com", "i.ytimg.com.other.net"),
                TEMPLATE.replace("i.ytimg.com", "i.ytimg.com:443"), TEMPLATE.replace("i.ytimg.com", "user@i.ytimg.com"),
                TEMPLATE.replace("i.ytimg.com", "i.ytimg.com."), TEMPLATE.replace(VIDEO, "01234567890"),
                TEMPLATE.replace("/sb/", "/%73b/"), TEMPLATE + "&token=fixture", TEMPLATE + "&sqp=other", TEMPLATE + "#fragment",
                TEMPLATE + "%26cookie", TEMPLATE.replace("$N", "../$N"), TEMPLATE + "\n", TEMPLATE + new String(new char[8192])}) {
            var provider = provider();
            provider.acceptPlayerResponse(player(template + LEVELS), EXPIRES);
            assertNull(provider.frameAt(0));
        }
        var missing = player(TEMPLATE + LEVELS);
        missing.remove("storyboards");
        var live = player(TEMPLATE + LEVELS);
        live.getJSONObject("videoDetails").put("isLiveContent", true);
        var upcoming = player(TEMPLATE + LEVELS);
        upcoming.getJSONObject("videoDetails").put("isUpcoming", "false");
        var other = player(TEMPLATE + LEVELS);
        other.getJSONObject("videoDetails").put("videoId", "01234567890");
        var blocked = player(TEMPLATE + LEVELS);
        blocked.getJSONObject("playabilityStatus").put("status", "ERROR");
        for (var invalid : new JSONObject[]{missing, live, upcoming, other, blocked}) {
            var provider = provider();
            provider.acceptPlayerResponse(invalid, EXPIRES);
            assertNull(provider.frameAt(0));
        }
    }

    @Test public void rejectsUnboundedLevelsAndKeepsTheirOriginalIndices() throws Exception {
        var provider = provider();
        provider.acceptPlayerResponse(player(TEMPLATE + "|512#512#100#20#20#5000#M$M#rs$large"
                + "|80#45#128#5#5#5000#M$M#rs$valid|160#90#128#5#5#5000#M$M#rs$bad&extra=yes"), EXPIRES);
        assertEquals(80, provider.frameAt(0).width());
    }

    @Test public void downloadsOnlyTheRequestedSheetWithNoCredentials() throws Exception {
        var requests = new AtomicInteger();
        var provider = new TvStoryboardProvider(VIDEO, client -> client.addInterceptor(chain -> {
            requests.incrementAndGet();
            var request = chain.request();
            assertTrue(request.url().toString().equals("https://i.ytimg.com/sb/" + VIDEO
                    + "/storyboard3_L2/M5.jpg?sqp=fixture%3D&sigh=rs$two"));
            assertEquals("GET", request.method());
            assertEquals("image/jpeg", request.header("Accept"));
            assertEquals("identity", request.header("Accept-Encoding"));
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
            return response(request, 200, "image/jpeg", jpegHeader(480, 90));
        }), () -> 1000);
        provider.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
        assertEquals(0, requests.get());
        assertNotNull(load(provider, provider.frameAt(639_999)));
        assertEquals(1, requests.get());
    }

    @Test public void treatsUnsafeOrUnavailableImagesAsMissing() throws Exception {
        for (int kind = 0; kind < 7; kind++) {
            final int error = kind;
            var provider = new TvStoryboardProvider(VIDEO, client -> client.addInterceptor(chain -> {
                var request = chain.request();
                return switch (error) {
                    case 0 -> response(request, 302, "image/jpeg", jpegHeader(480, 90));
                    case 1 -> response(request, 200, "text/html", jpegHeader(480, 90));
                    case 2 -> response(request, 200, "image/jpeg", jpegHeader(900, 90));
                    case 3 -> response(request, 200, "image/jpeg", jpegHeader(320, 90));
                    case 4 -> response(request, 200, "image/jpeg", new byte[]{1, 2, 3, 4});
                    case 5 -> response(request, 200, "image/jpeg", jpegHeader(480, 90)).newBuilder()
                            .header("Content-Encoding", "gzip").build();
                    default -> response(request, 200, "image/jpeg", new byte[0]).newBuilder().body(new ResponseBody() {
                        @Override public MediaType contentType() { return MediaType.get("image/jpeg"); }
                        @Override public long contentLength() { return 2 * 1024 * 1024 + 1; }
                        @Override public okio.BufferedSource source() { throw new AssertionError("Oversized body was opened"); }
                        @Override public void close() { }
                    }).build();
                };
            }), () -> 1000);
            provider.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
            assertNull(load(provider, provider.frameAt(639_999)));
        }
    }

    @Test public void refusesFramesFromAnotherAttemptOrAfterExpiryOrRetirement() throws Exception {
        var now = new AtomicLong(1000);
        var provider = new TvStoryboardProvider(VIDEO, client -> client.addInterceptor(chain -> {
            throw new AssertionError("Unowned frame reached transport");
        }), now::get);
        var other = provider();
        provider.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
        other.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
        var frame = provider.frameAt(0);
        assertNull(provider.load(other.frameAt(0), bytes -> fail("Foreign frame delivered")));
        now.set(EXPIRES);
        assertNull(provider.frameAt(0));
        assertNull(provider.load(frame, bytes -> fail("Expired frame delivered")));
        now.set(1000);
        provider.retire();
        provider.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
        assertNull(provider.frameAt(0));
        assertNull(provider.load(frame, bytes -> fail("Retired frame delivered")));
    }

    @Test public void cancellationAndRetirementSuppressAnAlreadyAdmittedResponse() throws Exception {
        for (boolean retire : new boolean[]{false, true}) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var replies = new AtomicInteger();
            var worker = Executors.newSingleThreadExecutor();
            try {
                var provider = new TvStoryboardProvider(VIDEO, client -> client.dispatcher(new okhttp3.Dispatcher(worker))
                        .addInterceptor(chain -> {
                            entered.countDown();
                            try {
                                if (!release.await(4, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture expired");
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new java.io.IOException("Fixture interrupted");
                            }
                            return response(chain.request(), 200, "image/jpeg", jpegHeader(800, 450));
                        }), () -> 1000);
                provider.acceptPlayerResponse(player(TEMPLATE + LEVELS), EXPIRES);
                var cancel = provider.load(provider.frameAt(0), bytes -> replies.incrementAndGet());
                assertNotNull(cancel);
                assertTrue(entered.await(4, TimeUnit.SECONDS));
                if (retire) provider.retire(); else cancel.run();
                release.countDown();
                worker.submit(() -> {}).get(4, TimeUnit.SECONDS);
                assertEquals(0, replies.get());
            } finally {
                release.countDown();
                worker.shutdownNow();
            }
        }
    }

    private static TvStoryboardProvider provider() {
        return new TvStoryboardProvider(VIDEO, client -> {}, () -> 1000);
    }

    private static byte[] load(TvStoryboardProvider provider, TvStoryboardProvider.Frame frame) throws Exception {
        var done = new CountDownLatch(1);
        var result = new AtomicReference<byte[]>();
        assertNotNull(provider.load(frame, bytes -> { result.set(bytes); done.countDown(); }));
        assertTrue("Storyboard load must finish", done.await(5, TimeUnit.SECONDS));
        return result.get();
    }

    private static void assertFrame(TvStoryboardProvider.Frame frame, int sheet, int x, int y) {
        assertNotNull(frame);
        assertEquals(sheet, frame.sheet());
        assertEquals(x, frame.x());
        assertEquals(y, frame.y());
        assertEquals(160, frame.width());
        assertEquals(90, frame.height());
    }

    private static JSONObject player(String spec) throws Exception {
        return new JSONObject().put("videoDetails", new JSONObject().put("videoId", VIDEO))
                .put("playabilityStatus", new JSONObject().put("status", "OK"))
                .put("storyboards", new JSONObject().put("playerStoryboardSpecRenderer", new JSONObject().put("spec", spec)));
    }

    private static Response response(okhttp3.Request request, int status, String type, byte[] body) {
        return new Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(status).message("Fixture").body(ResponseBody.create(body, MediaType.get(type))).build();
    }

    // Synthetic JPEG dimensions marker: this exercises the header gate, not native bitmap decoding.
    private static byte[] jpegHeader(int width, int height) {
        return new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xc0, 0, 11, 8,
                (byte) (height >> 8), (byte) height, (byte) (width >> 8), (byte) width, 1, 1, 0x11, 0,
                (byte) 0xff, (byte) 0xd9};
    }
}
