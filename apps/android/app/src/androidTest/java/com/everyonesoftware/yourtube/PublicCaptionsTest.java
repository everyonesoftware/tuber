package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@androidx.media3.common.util.UnstableApi
public final class PublicCaptionsTest {
    private static final String ID = "abcdefghijk";
    private static final String TARGET = "https://www.youtube.com/api/timedtext?v=" + ID;
    private static final long FUTURE = 4102444800L;

    @Test public void validatesExactVideoAndDoesNotDispatchForeignOrExpiredTracks() throws Exception {
        var requests = new AtomicInteger();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
            throw new AssertionError("Discovery and rejected tracks must not dispatch");
        }).build();
        var tracks = new JSONArray();
        for (String url : new String[]{TARGET + "&lang=en&fmt=legacy", TARGET + "&lang=en&fmt=legacy", TARGET + "&lang=fr&expire=1",
                TARGET + "&%56=abcdefghijk", TARGET + ";other=1", TARGET + "#fragment", TARGET + "&expire=-1",
                TARGET.replace(ID, "01234567890"), TARGET.replace("www.youtube.com", "www.youtube.com.invalid"),
                TARGET.replace("/api/", "/other/../api/"), TARGET.replace("www.youtube.com", "@www.youtube.com"),
                TARGET.replace("www.youtube.com", "www.youtube.com:444")}) {
            tracks.put(track(url));
        }
        var response = player(ID, tracks);
        assertNull(PublicCaptions.discover(response, "01234567890", client, FUTURE));
        assertNull(PublicCaptions.discover(player(ID, new JSONArray()), ID, client, FUTURE));
        var catalog = PublicCaptions.discover(response, ID, client, FUTURE);
        assertNotNull(catalog);
        assertEquals(2, catalog.tracks.size());
        var other = PublicCaptions.discover(response, ID, client, FUTURE);
        assertNull(catalog.request(other.tracks.get(0)));
        assertNull(catalog.request(catalog.tracks.get(1)));
        var retired = PublicCaptions.discover(response, ID, client, 1);
        assertNull(retired.request(retired.tracks.get(0)));
        var request = catalog.request(catalog.tracks.get(0)).request();
        assertEquals(TARGET + "&lang=en&format=3&fmt=3", request.url().toString());
        assertEquals("identity", request.header("Accept-Encoding"));
        assertEquals(0, requests.get());
    }

    @Test public void parsesAutomaticTrackWithGapsAndRejectsUnusableResponses() throws Exception {
        var body = new AtomicReference<>("<timedtext><body><p t='0' d='1000'>Older</p>"
                + "<p t='0' d='500'>Tie wins</p><p t='broken' d='100'>Never</p>"
                + "<p t='2500.5' d='1000'>Later</p></body></timedtext>");
        var status = new AtomicInteger(200);
        var requests = new AtomicInteger();
        var reportedLength = new AtomicInteger(0);
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
            ResponseBody payload = reportedLength.get() == 0 ? ResponseBody.create(body.get(), null) : new ResponseBody() {
                @Override public okhttp3.MediaType contentType() { return null; }
                @Override public long contentLength() { return reportedLength.get(); }
                @Override public okio.BufferedSource source() { throw new AssertionError("Oversized body must not be read"); }
                @Override public void close() { }
            };
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status.get())
                    .header("Location", "https://youtube.com/other").message("Fixture")
                    .body(payload).build();
        }).build();
        var player = player(ID, new JSONArray().put(track(TARGET).put("kind", "asr")));
        var catalog = PublicCaptions.discover(player, ID, client, FUTURE);
        var track = catalog.tracks.get(0);
        assertTrue(track.automatic);
        var cues = read(catalog.request(track));
        assertNotNull(cues);
        assertEquals("Tie wins", cues.textAt(0));
        assertEquals("Older", cues.textAt(500));
        assertNull(cues.textAt(1000));
        assertNull(cues.textAt(2500));
        assertEquals("Later", cues.textAt(2501));
        assertNull(cues.textAt(3501));
        status.set(302);
        assertNull(read(catalog.request(track)));
        assertEquals(2, requests.get());
        status.set(200);
        for (String invalid : new String[]{"", "<timedtext><body><p t='1' d='-1'>Invalid</p></body></timedtext>",
                "<!DOCTYPE timedtext [<!ENTITY external SYSTEM 'file:///invalid'>]><timedtext><body><p t='0' d='1'>&external;</p></body></timedtext>",
                "<timedtext xmlns='urn:foreign'><body><p t='0' d='1'>Wrong namespace</p></body></timedtext>",
                "<timedtext><body><p t='0' d='5000'>" + "x".repeat(4097) + "</p></body></timedtext>",
                "<timedtext><body><p t='0' d='3000'>Unclosed"}) {
            body.set(invalid);
            assertNull(read(catalog.request(track)));
        }
        reportedLength.set(4 * 1024 * 1024 + 1);
        assertNull(read(catalog.request(track)));
    }

    @Test public void liveCaptionDeliveryWhenRequested() throws Exception {
        if (!"true".equals(InstrumentationRegistry.getArguments().getString("publicCaptions"))) return;
        boolean manual = false, automatic = false;
        int resolved = 0, manualTracks = 0, autoTracks = 0;
        for (String id : new String[]{"k68rAwize_Y", "3LQCDt1dZWA", "xMj_P_6H69g", "jNQXAC9IVRw", "YE7VzlLtp-4"}) {
            var attempt = new PublicVideoSource.Attempt();
            try {
                try { PublicVideoSource.resolve(id, attempt); }
                catch (Exception ignored) { continue; } // No IDs, raw errors, bodies, or signed URLs in evidence.
                resolved++;
                var catalog = attempt.captions();
                if (catalog == null) continue;
                var firstManual = catalog.tracks.stream().filter(track -> !track.automatic).findFirst().orElse(null);
                var firstAuto = catalog.tracks.stream().filter(track -> track.automatic).findFirst().orElse(null);
                if (firstManual != null) { manualTracks++; manual |= read(catalog.request(firstManual)) != null; }
                if (firstAuto != null) { autoTracks++; automatic |= read(catalog.request(firstAuto)) != null; }
            } finally { attempt.cancel(); }
        }
        assertTrue("Public caption delivery incomplete: resolved=" + resolved + ", manual tracks=" + manualTracks
                + ", automatic tracks=" + autoTracks + ", manual cues=" + manual + ", automatic cues=" + automatic,
                manual && automatic);
    }

    private static PublicCaptions.Timeline read(Call call) throws Exception {
        if (call == null) return null;
        var complete = new CountDownLatch(1);
        var result = new AtomicReference<PublicCaptions.Timeline>();
        try {
            PublicCaptions.load(call, cues -> { result.set(cues); complete.countDown(); });
            assertTrue("Caption response did not finish", complete.await(8, TimeUnit.SECONDS));
            return result.get();
        } finally { call.cancel(); }
    }

    private static JSONObject track(String target) throws Exception {
        return new JSONObject().put("languageCode", "en").put("baseUrl", target);
    }

    private static JSONObject player(String id, JSONArray tracks) throws Exception {
        return new JSONObject().put("videoDetails", new JSONObject().put("videoId", id)).put("captions",
                new JSONObject().put("playerCaptionsTracklistRenderer", new JSONObject().put("captionTracks", tracks)));
    }
}
