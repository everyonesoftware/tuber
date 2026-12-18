package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public final class TvStartupDiagnosticsTest {
    private static final String ID = "fixture0001";
    private static final String PRIVATE = "private-fixture-value";
    private static final String LAUNCHER = "Startup diagnostics";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @Test public void remoteChecklistTracksHeldFailureAndFreshNativeRetry() throws Exception {
        var attempts = new AtomicInteger();
        var ranges = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var retryEntered = new CountDownLatch(1);
        var releaseRetry = new CountDownLatch(1);
        byte[] video = asset("video.mp4"), audio = asset("audio.mp4");
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            var url = request.url();
            assertTrue(url.host().equals("fixture.googlevideo.com") && url.encodedPath().equals("/videoplayback"));
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
            byte[] track = switch (url.queryParameter("track")) {
                case "video" -> video;
                case "audio" -> audio;
                default -> throw new AssertionError("Unexpected fixture track");
            };
            var range = url.queryParameter("range").split("-");
            int first = Integer.parseInt(range[0]), last = Integer.parseInt(range[1]);
            assertTrue(first >= 0 && first <= last && last < track.length);
            ranges.incrementAndGet();
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Fixture").body(ResponseBody.create(Arrays.copyOfRange(track, first, last + 1), null)).build();
        }).build();
        var formats = new JSONArray().put(format("video", video.length, "video/mp4; codecs=\"avc1.4d400c\"", 774, 921)
                .put("width", 320).put("height", 180))
                .put(format("audio", audio.length, "audio/mp4; codecs=\"mp4a.40.2\"", 732, 879));
        var reply = new JSONObject().put("videoDetails", new JSONObject().put("videoId", ID).put("lengthSeconds", "18"))
                .put("playabilityStatus", new JSONObject().put("status", "OK"))
                .put("streamingData", new JSONObject().put("adaptiveFormats", formats));
        TvPlaybackActivity.resolverForTest = (id, owner) -> {
            owner.discovery.begin(StreamDiscovery.Step.STREAM_LIST);
            if (attempts.incrementAndGet() == 1) {
                entered.countDown();
                release.await();
                throw new IOException(PRIVATE);
            }
            retryEntered.countDown();
            releaseRetry.await();
            return PublicVideoSource.assemble(id, reply, owner, http);
        };
        var host = new AtomicReference<TvPlaybackActivity>();
        try (var scenario = ActivityScenario.<TvPlaybackActivity>launch(new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                .putExtra("video-id", ID).putExtra("video-title", PRIVATE))) {
            scenario.onActivity(host::set);
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            focus("Close video");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focus(LAUNCHER);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("Stream discovery details");
            assertTrue(text().contains("Starting playback"));
            assertFalse(text().contains("Read stream list:"));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("live discovery row", () -> windowText().contains("Read stream list:"));
            assertEquals(1, attempts.get());
            assertEquals(0, ranges.get());
            release.countDown();
            await("same dialog shows startup failure", () -> windowText().contains("Startup failed"));
            String failed = text();
            checkPrivate(failed);
            SystemClock.sleep(400);
            assertTrue("Failed observations freeze", failed.equals(text()));
            key(KeyEvent.KEYCODE_BACK);
            focus(LAUNCHER);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            focus("Open in YouTube");
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            focus("Retry playback");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(retryEntered.await(3, TimeUnit.SECONDS));
            focus("Close video");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focus(LAUNCHER);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("Stream discovery details");
            assertFalse(text().contains("Read stream list:"));
            assertFalse(text().contains("Startup failed"));
            assertTrue(text().contains("Starting playback"));
            releaseRetry.countDown();
            await("native playback advances", () -> {
                Player player = ((PlayerView) host.get().findViewById(R.id.tv_player)).getPlayer();
                return player != null && player.isPlaying() && player.getCurrentPosition() > 500;
            });
            focus("Stream discovery details");
            await("startup confirms native clock progress and all summary metrics", () -> {
                String summary = windowText();
                return summary.contains("Playback started") && measured("Compatible streams found", summary)
                        && measured("Player ready", summary) && measured("First rendered frame", summary)
                        && measured("Playback clock advanced", summary);
            });
            assertFalse(text().contains("Read stream list:"));
            assertFalse(text().contains("Startup failed"));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("second-attempt catalog counts", () -> windowText().contains("Compatible tracks: 1 video, 1 audio"));
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("Player ready details");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("ready details publish all native measurements", () -> {
                String detail = windowText();
                return measured("Video first body byte", detail) && measured("Audio first validated range", detail)
                        && measured("Initial buffering", detail);
            });
            String ready = text();
            checkPrivate(ready);
            key(KeyEvent.KEYCODE_BACK);
            focus(LAUNCHER);
            assertEquals(2, attempts.get());
            assertTrue(ranges.get() > 0);
            key(KeyEvent.KEYCODE_BACK);
            await("Back exits player after dialog is dismissed", () -> host.get().isFinishing());
        } finally {
            release.countDown();
            releaseRetry.countDown();
            TvPlaybackActivity.resolverForTest = null;
        }
    }

    private static boolean measured(String label, String text) {
        return Pattern.compile(Pattern.quote(label) + ": [0-9]+ ms").matcher(text).find();
    }

    private static void checkPrivate(String text) {
        assertFalse("Diagnostics omit identifiers and provider data", text.contains(ID) || text.contains(PRIVATE)
                || text.contains("://") || text.contains("googlevideo") || text.contains("IOException"));
    }

    private byte[] asset(String name) throws IOException {
        try (var stream = test.getContext().getAssets().open(name)) { return stream.readAllBytes(); }
    }

    private static JSONObject format(String track, int bytes, String mime, int start, int end) throws Exception {
        return new JSONObject().put("url", "https://fixture.googlevideo.com/videoplayback?expire=4102444800&track=" + track)
                .put("contentLength", bytes).put("bitrate", 210000).put("mimeType", mime)
                .put("initRange", new JSONObject().put("start", "0").put("end", start - 1))
                .put("indexRange", new JSONObject().put("start", start).put("end", end));
    }

    private void key(int code) { test.sendKeyDownUpSync(code); }

    private void focus(String label) {
        await("focused " + label, () -> {
            View window = focusedWindow();
            return window != null && window.findFocus() instanceof TextView text && label.contentEquals(text.getText());
        });
    }

    private static View focusedWindow() {
        for (View window : WindowInspector.getGlobalWindowViews()) if (window.hasWindowFocus()) return window;
        return null;
    }

    private String text() {
        var result = new AtomicReference<String>();
        test.runOnMainSync(() -> result.set(windowText()));
        return result.get();
    }

    private static String windowText() {
        var output = new StringBuilder();
        appendVisibleText(focusedWindow(), output);
        return output.toString();
    }

    private static void appendVisibleText(View view, StringBuilder output) {
        if (view == null || !view.isShown()) return;
        if (view instanceof TextView text) output.append(text.getText()).append('\n');
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) appendVisibleText(group.getChildAt(i), output);
        }
    }

    private void await(String stage, BooleanSupplier condition) {
        var result = new java.util.concurrent.atomic.AtomicBoolean();
        long end = SystemClock.uptimeMillis() + 6000;
        do {
            test.runOnMainSync(() -> result.set(condition.getAsBoolean()));
            if (result.get()) return;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < end);
        fail(stage);
    }
}
