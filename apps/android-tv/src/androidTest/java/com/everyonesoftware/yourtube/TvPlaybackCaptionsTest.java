package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.lifecycle.Lifecycle;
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
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public final class TvPlaybackCaptionsTest {
    private static final String ID = "fixture0001";
    private static final String CC = "Subtitles / CC";
    private static final String CUE = "Controlled caption\nsecond line";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    private static final class HeldCaption {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch returned = new CountDownLatch(1);
        final AtomicReference<Call> pending = new AtomicReference<>();
    }

    @Test public void remoteLoadsAndRendersCaptionsThenOffCancelsPendingTrack() throws Exception {
        var requested = new AtomicInteger();
        var off = new HeldCaption();
        var retirement = new HeldCaption();
        var held = new AtomicReference<>(off);
        var assets = test.getContext().getAssets();
        byte[] video;
        byte[] audio;
        try (var stream = assets.open("video.mp4")) { video = stream.readAllBytes(); }
        try (var stream = assets.open("audio.mp4")) { audio = stream.readAllBytes(); }
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            var url = request.url();
            byte[] bytes;
            if (url.encodedPath().equals("/api/timedtext")) {
                assertTrue(url.isHttps() && url.host().equals("www.youtube.com") && url.port() == 443);
                assertTrue(ID.equals(url.queryParameter("v")) && "3".equals(url.queryParameter("fmt"))
                        && "3".equals(url.queryParameter("format")));
                assertNull(request.header("Authorization"));
                assertNull(request.header("Cookie"));
                requested.incrementAndGet();
                if ("fr".equals(url.queryParameter("lang"))) {
                    var current = held.get();
                    current.pending.set(chain.call());
                    current.entered.countDown();
                    try {
                        if (!current.release.await(5, TimeUnit.SECONDS)) throw new IOException("Held fixture expired");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Held fixture interrupted");
                    }
                    current.returned.countDown();
                } else {
                    assertTrue("en".equals(url.queryParameter("lang")));
                }
                bytes = ("<timedtext><body><p t='1000' d='2000'>Controlled caption<br/>second line</p>"
                        + "</body></timedtext>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            } else {
                assertTrue(url.host().equals("fixture.googlevideo.com") && url.encodedPath().equals("/videoplayback"));
                byte[] track = switch (url.queryParameter("track")) {
                    case "video" -> video;
                    case "audio" -> audio;
                    default -> throw new AssertionError("Unknown media fixture track");
                };
                var range = url.queryParameter("range").split("-");
                int first = Integer.parseInt(range[0]), last = Integer.parseInt(range[1]);
                assertTrue(first >= 0 && first <= last && last < track.length);
                bytes = Arrays.copyOfRange(track, first, last + 1);
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Fixture").body(ResponseBody.create(bytes, null)).build();
        }).build();
        var formats = new JSONArray()
                .put(format("video", video.length, "video/mp4; codecs=\"avc1.4d400c\"", 774, 921)
                        .put("width", 320).put("height", 180))
                .put(format("audio", audio.length, "audio/mp4; codecs=\"mp4a.40.2\"", 732, 879));
        var tracks = new JSONArray().put(track("English", "en", false)).put(track("French", "fr", true));
        var reply = new JSONObject().put("videoDetails", new JSONObject().put("videoId", ID).put("lengthSeconds", "18"))
                .put("playabilityStatus", new JSONObject().put("status", "OK"))
                .put("streamingData", new JSONObject().put("adaptiveFormats", formats))
                .put("captions", new JSONObject().put("playerCaptionsTracklistRenderer",
                        new JSONObject().put("captionTracks", tracks)));
        TvPlaybackActivity.resolverForTest = (id, attempt) -> PublicVideoSource.assemble(id, reply, attempt, http);
        try (var scenario = ActivityScenario.<TvPlaybackActivity>launch(
                new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                        .putExtra("video-id", ID).putExtra("video-title", "Caption fixture"))) {
            TvPlaybackActivity[] host = {null};
            scenario.onActivity(activity -> host[0] = activity);
            await("controlled DASH ready and advancing", () -> {
                var p = media(host[0]);
                return p != null && p.isPlaying() && p.getCurrentPosition() > 200 && p.getVideoSize().height > 0;
            });
            assertEquals(0, requested.get());
            toCaptions();
            key(KeyEvent.KEYCODE_MEDIA_PAUSE);
            focus(CC);
            seek(scenario, host[0], 1500);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("Off");
            assertEquals(0, requested.get());
            key(KeyEvent.KEYCODE_BACK);
            focus(CC);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("Off");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("English");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus(CC);
            await("laid-out native caption", () -> {
                var cue = findText(host[0].getWindow().getDecorView(), CUE);
                return cue != null && cue.isShown() && cue.getLayout() != null
                        && cue.getLayout().getLineCount() == 2 && cue.getGlobalVisibleRect(new Rect());
            });
            scenario.onActivity(activity -> assertGlyphsPainted(findText(activity.getWindow().getDecorView(), CUE)));
            seek(scenario, host[0], 3500);
            await("gap hides native caption", () -> findText(host[0].getWindow().getDecorView(), CUE) == null);
            seek(scenario, host[0], 1500);
            await("seek restores native caption without reloading", () -> findText(host[0].getWindow().getDecorView(), CUE) != null);
            assertEquals(1, requested.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("English");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("French (auto-generated)");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus(CC);
            assertTrue("Automatic track request entered", off.entered.await(3, TimeUnit.SECONDS));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("French (auto-generated)");
            key(KeyEvent.KEYCODE_DPAD_UP);
            focus("English");
            key(KeyEvent.KEYCODE_DPAD_UP);
            focus("Off");
            assertFalse("The call is still live immediately before Off", off.pending.get().isCanceled());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus(CC);
            assertTrue("Off cancels the held caption call", off.pending.get().isCanceled());
            off.release.countDown();
            assertTrue("Retired provider returned its late reply", off.returned.await(3, TimeUnit.SECONDS));
            await("Off leaves the cue hidden", () -> findText(host[0].getWindow().getDecorView(), CUE) == null);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("Off");
            assertEquals(2, requested.get());

            held.set(retirement);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("English");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("French (auto-generated)");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus(CC);
            assertTrue("Second automatic request entered", retirement.entered.await(3, TimeUnit.SECONDS));
            Player[] previous = {null};
            scenario.onActivity(activity -> previous[0] = media(activity));
            assertFalse("The call is still live before retirement", retirement.pending.get().isCanceled());
            scenario.moveToState(Lifecycle.State.CREATED);
            assertTrue("Stopping cancels the held caption call", retirement.pending.get().isCanceled());
            await("old player detached", () -> media(host[0]) == null);
            retirement.release.countDown();
            assertTrue("Stopped provider returned its late reply", retirement.returned.await(3, TimeUnit.SECONDS));
            scenario.moveToState(Lifecycle.State.RESUMED);
            await("distinct player resumed paused at saved clock", () -> {
                var p = media(host[0]);
                return p != null && p != previous[0] && p.getPlaybackState() == Player.STATE_READY
                        && !p.getPlayWhenReady() && Math.abs(p.getCurrentPosition() - 1500) < 100;
            });
            assertEquals(3, requested.get());
            await("replacement window has focus", () -> host[0].hasWindowFocus());
            boolean[] overlayVisible = {false};
            scenario.onActivity(activity -> {
                assertNull(findText(activity.getWindow().getDecorView(), CUE));
                PlayerView view = activity.findViewById(R.id.tv_player);
                overlayVisible[0] = view.isControllerFullyVisible();
            });
            if (!overlayVisible[0]) key(KeyEvent.KEYCODE_DPAD_DOWN); // Reveal without changing playback.
            toCaptions();
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("Off");
        } finally {
            off.release.countDown();
            retirement.release.countDown();
            TvPlaybackActivity.resolverForTest = null;
        }
    }

    private static JSONObject format(String track, int bytes, String mime, int start, int end) throws Exception {
        return new JSONObject().put("url", "https://fixture.googlevideo.com/videoplayback?expire=4102444800&track=" + track)
                .put("contentLength", bytes).put("bitrate", 210000).put("mimeType", mime)
                .put("initRange", new JSONObject().put("start", "0").put("end", start - 1))
                .put("indexRange", new JSONObject().put("start", start).put("end", end));
    }

    private static JSONObject track(String label, String language, boolean automatic) throws Exception {
        return new JSONObject().put("languageCode", language).put("kind", automatic ? "asr" : "")
                .put("name", new JSONObject().put("simpleText", label))
                .put("baseUrl", "https://www.youtube.com/api/timedtext?v=" + ID + "&lang=" + language);
    }

    private static void assertGlyphsPainted(TextView cue) {
        assertNotNull(cue);
        var bitmap = Bitmap.createBitmap(cue.getWidth(), cue.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            cue.draw(new Canvas(bitmap));
            int light = 0, dark = 0;
            for (int y = 0; y < bitmap.getHeight(); y++) {
                for (int x = 0; x < bitmap.getWidth(); x++) {
                    int pixel = bitmap.getPixel(x, y);
                    if ((pixel >>> 24) > 100) {
                        if ((pixel & 0xffffff) > 0xe0e0e0) light++;
                        if ((pixel & 0xffffff) < 0x202020) dark++;
                    }
                }
            }
            assertTrue("Caption paints light glyphs over a dark background", light > 40 && dark > 40);
        } finally { bitmap.recycle(); }
    }

    private void seek(ActivityScenario<TvPlaybackActivity> scenario, TvPlaybackActivity host, long ms) {
        scenario.onActivity(activity -> media(activity).seekTo(ms));
        await("paused at controlled seek", () -> media(host).getPlaybackState() == Player.STATE_READY
                && !media(host).getPlayWhenReady() && Math.abs(media(host).getCurrentPosition() - ms) < 100);
    }

    private static Player media(TvPlaybackActivity activity) {
        return ((PlayerView) activity.findViewById(R.id.tv_player)).getPlayer();
    }

    private void key(int code) { test.sendKeyDownUpSync(code); }

    private void toCaptions() {
        focusControl(androidx.media3.ui.R.id.exo_play_pause, "center Play/Pause");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        focusControl(androidx.media3.ui.R.id.exo_progress, "timeline");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        focusControl(R.id.tv_player_dock_play, "dock Play/Pause");
        for (String label : new String[]{"Speed: 1×", "Quality: Auto", CC}) {
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focus(label);
        }
    }

    private void focusControl(int id, String label) {
        await("focus on " + label, () -> WindowInspector.getGlobalWindowViews().stream().anyMatch(root -> {
            var focused = root.findFocus();
            return root.hasWindowFocus() && focused != null && focused.isShown() && focused.getId() == id;
        }));
    }

    private void focus(String label) {
        await("focus on " + label, () -> WindowInspector.getGlobalWindowViews().stream().anyMatch(root -> {
            if (!root.hasWindowFocus()) return false;
            var focused = root.findFocus();
            if (focused instanceof ListView list) focused = list.getSelectedView();
            return findText(focused, label) != null;
        }));
    }

    private static TextView findText(View view, String label) {
        if (view instanceof TextView text && label.contentEquals(text.getText())) return text;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = findText(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void await(String description, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        boolean[] matched = {false};
        do {
            test.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
            if (matched[0]) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + description);
    }
}
