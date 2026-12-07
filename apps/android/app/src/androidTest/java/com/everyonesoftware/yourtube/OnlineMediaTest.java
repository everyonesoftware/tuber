package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.net.Uri;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class OnlineMediaTest {
    private static final String ID = "abcdefghijk";
    private static final String CDN = "https://fixture.googlevideo.com/videoplayback";

    @Test public void bindsCatalogToVideoAndUsesOnlySafeIndexedTracks() throws Exception {
        var player = player(ID, 4096, 4096);
        var formats = player.getJSONObject("streamingData").getJSONArray("adaptiveFormats");
        for (String invalid : new String[] {"https://googlevideo.com.attacker.invalid/videoplayback?expire=4102444800",
                "https://fixture.googlevideo.com:444/videoplayback?expire=4102444800",
                CDN + "?expire=4102444800&range=0-99", CDN + "?expire=4102444800&expire=4102444801"}) {
            formats.getJSONObject(0).put("url", invalid);
            assertThrows(IOException.class, () -> PublicVideoSource.catalog(ID, player));
        }
        formats.getJSONObject(0).put("url", url("video"));
        assertThrows(IOException.class, () -> PublicVideoSource.catalog("01234567890", player));
        var result = PublicVideoSource.catalog(ID, player).manifest();
        assertTrue(result.contains("774-921"));
        assertFalse(result.contains("googlevideo.com"));
        assertFalse(result.contains("expire"));
    }

    @Test public void publishesChaptersOnlyFromTheResolvedPlayersOwnDescription() throws Exception {
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("Chapter discovery must not request anything");
        }).build();
        var attempt = new PublicVideoSource.Attempt();
        var player = player(ID, 4096, 4096);
        String description = "0:00 Intro\n0:10 Middle\n0:20 End";
        var details = player.getJSONObject("videoDetails").put("lengthSeconds", "30")
                .put("shortDescription", description);
        assertTrue(attempt.chapters().isEmpty());
        assertThrows(IOException.class, () -> PublicVideoSource.assemble("01234567890", player, attempt, http));
        assertTrue(attempt.chapters().isEmpty());

        assertNotNull(PublicVideoSource.assemble(ID, player, attempt, http));
        assertEquals(description, attempt.description());
        assertEquals(Arrays.asList(new VideoChapters.Chapter(0, "Intro"),
                new VideoChapters.Chapter(10, "Middle"), new VideoChapters.Chapter(20, "End")), attempt.chapters());
        assertThrows(UnsupportedOperationException.class, () -> attempt.chapters().clear());

        var oversized = new PublicVideoSource.Attempt();
        details.put("shortDescription", "x".repeat(16_384) + "\n" + description);
        assertNotNull(PublicVideoSource.assemble(ID, player, oversized, http));
        assertNull(oversized.description());
        assertEquals(attempt.chapters(), oversized.chapters());

        // A top-level decoy and an optional field of the wrong type have no effect on playable media.
        player.put("shortDescription", description);
        details.put("shortDescription", new JSONArray().put(description));
        var replacement = new PublicVideoSource.Attempt();
        assertNotNull(PublicVideoSource.assemble(ID, player, replacement, http));
        assertTrue(replacement.chapters().isEmpty());
        assertNull(replacement.description());
        assertThrows(IOException.class, () -> PublicVideoSource.assemble(ID, player, attempt, http));
        assertEquals(3, attempt.chapters().size());

        attempt.cancel();
        assertTrue(attempt.chapters().isEmpty());
        details.put("shortDescription", description);
        assertThrows(IOException.class, () -> PublicVideoSource.assemble(ID, player, attempt, http));
        assertTrue(attempt.chapters().isEmpty());
    }

    @Test public void invalidRequestsNeverReachTransportAndBadRepliesNeverSupplyBytes() throws Exception {
        var catalog = PublicVideoSource.catalog(ID, player(ID, 4096, 4096));
        var requests = new AtomicInteger();
        var mode = new AtomicInteger();
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
            var request = chain.request();
            assertEquals("100-103", request.url().queryParameter("range"));
            assertEquals("audio", request.url().queryParameter("track"));
            assertNull(request.header("Range"));
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
            return switch (mode.get()) {
                case 0 -> response(request, 206, new byte[4]).header("Content-Range", "bytes 100-103/4096").build();
                case 1 -> response(request, 206, new byte[4]).header("Content-Range", "bytes 101-104/4096").build();
                case 2 -> response(request, 200, new byte[3]).build();
                case 3 -> response(request, 302, new byte[4]).header("Location", url("video")).build();
                case 4 -> response(request, 206, new byte[4]).addHeader("Content-Range", "bytes 101-104/4096")
                        .addHeader("Content-Range", "bytes 100-103/4096").build();
                default -> response(request, 200, new byte[4]).addHeader("Content-Encoding", "gzip")
                        .addHeader("Content-Encoding", "identity").build();
            };
        }).build();
        var attempt = new PublicVideoSource.Attempt();
        var data = new PublicMediaDataSource(http, attempt, catalog.video(), catalog.audio());
        assertThrows(IOException.class, () -> data.open(spec(Uri.parse(url("audio")), 100, 4)));
        assertThrows(IOException.class, () -> data.open(spec(PublicMediaDataSource.AUDIO, 4095, 4)));
        assertEquals(0, requests.get());
        byte[] result = new byte[4];
        for (int i = 0; i < 6; i++) {
            mode.set(i);
            assertEquals(4, data.open(spec(PublicMediaDataSource.AUDIO, 100, 4)));
            if (i == 0) assertEquals(4, data.read(result, 0, 4));
            else assertThrows(IOException.class, () -> data.read(result, 0, 4));
            data.close();
        }
        attempt.cancel();
        assertThrows(IOException.class, () -> data.open(spec(PublicMediaDataSource.AUDIO, 100, 4)));
        assertEquals(6, requests.get());
    }

    private static DataSpec spec(Uri uri, long position, long length) {
        return new DataSpec.Builder().setUri(uri).setPosition(position).setLength(length).build();
    }

    static MediaSource incompatibleFixture(String id, PublicVideoSource.Attempt attempt) throws Exception {
        var reply = player(id, 4096, 4096);
        reply.getJSONObject("streamingData").getJSONArray("adaptiveFormats").remove(0);
        return PublicVideoSource.assemble(id, reply, attempt, new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("Catalog validation does not make reachability requests");
        }).build());
    }

    static MediaSource fixture(String id, PublicVideoSource.Attempt attempt) throws Exception {
        var assets = InstrumentationRegistry.getInstrumentation().getContext().getAssets();
        byte[] video, audio;
        try (var stream = assets.open("video.mp4")) { video = androidx.media3.common.util.Util.toByteArray(stream); }
        try (var stream = assets.open("audio.mp4")) { audio = androidx.media3.common.util.Util.toByteArray(stream); }
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            assertEquals("fixture.googlevideo.com", request.url().host());
            assertNull(request.header("Range"));
            var bytes = "audio".equals(request.url().queryParameter("track")) ? audio : video;
            String[] range = request.url().queryParameter("range").split("-");
            int start = Integer.parseInt(range[0]), end = Integer.parseInt(range[1]);
            assertTrue(start >= 0 && end < bytes.length && start <= end);
            return response(request, 200, Arrays.copyOfRange(bytes, start, end + 1)).build();
        }).build();
        return PublicVideoSource.assemble(id, player(id, video.length, audio.length), attempt, http);
    }

    private static Response.Builder response(okhttp3.Request request, int code, byte[] bytes) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("fixture").body(ResponseBody.create(bytes, null));
    }

    private static JSONObject player(String id, int videoBytes, int audioBytes) throws JSONException {
        return new JSONObject().put("videoDetails", new JSONObject().put("videoId", id).put("lengthSeconds", "18"))
                .put("playabilityStatus", new JSONObject().put("status", "OK"))
                .put("streamingData", new JSONObject().put("adaptiveFormats", new JSONArray()
                        .put(format("video", videoBytes, "video/mp4; codecs=\"avc1.4d400c\"", 774, 921)
                                .put("width", 320).put("height", 180))
                        .put(format("audio", audioBytes, "audio/mp4; codecs=\"mp4a.40.2\"", 732, 879))));
    }

    private static JSONObject format(String name, int size, String mime, int start, int end) throws JSONException {
        return new JSONObject().put("url", url(name)).put("contentLength", size).put("bitrate", 210000)
                .put("mimeType", mime).put("initRange", new JSONObject().put("start", "0").put("end", start - 1))
                .put("indexRange", new JSONObject().put("start", start).put("end", end));
    }

    private static String url(String track) { return CDN + "?expire=4102444800&track=" + track; }
}
