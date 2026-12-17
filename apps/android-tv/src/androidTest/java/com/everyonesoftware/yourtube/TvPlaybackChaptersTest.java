package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public final class TvPlaybackChaptersTest {
    private static final String ID = "fixture0001";
    private static final String CHAPTERS = "Chapters";
    private static final String VALID = "0:00 Intro\n0:10 Middle\n0:20 End";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @After public void clearResolver() { TvPlaybackActivity.resolverForTest = null; }

    @Test public void remoteChapterSelectionPreservesPlayerAndPlayState() throws Exception {
        try (var scenario = launch(VALID)) {
            var picture = awaitPlayback(scenario);
            Player[] attached = {null};
            View[] surface = {null};
            scenario.onActivity(activity -> {
                attached[0] = picture.getPlayer();
                surface[0] = picture.getVideoSurfaceView();
                assertNotNull(surface[0]);
            });
            var player = attached[0];
            focusControl(androidx.media3.ui.R.id.exo_play_pause, "center Play/Pause");
            key(KeyEvent.KEYCODE_DPAD_UP);
            focus(CHAPTERS);
            key(KeyEvent.KEYCODE_MEDIA_PAUSE);
            focus(CHAPTERS);
            await("original playback pauses before the first chapter boundary", () ->
                    player.getPlaybackState() == Player.STATE_READY && !player.getPlayWhenReady()
                            && player.getCurrentPosition() < 9_000);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("0:00 · Intro");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("0:10 · Middle");
            key(KeyEvent.KEYCODE_BACK);
            focus(CHAPTERS);
            await("Back leaves the paused clock before the target", () -> player.getCurrentPosition() < 9_000);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("0:00 · Intro");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("0:10 · Middle");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus(CHAPTERS);
            await("same rendered player lands paused at 10 seconds", () -> picture.getPlayer() == player
                    && picture.getVideoSurfaceView() == surface[0] && surface[0].isShown()
                    && player.getVideoSize().height == 90 && player.getPlaybackState() == Player.STATE_READY
                    && !player.getPlayWhenReady() && !player.isPlaying()
                    && Math.abs(player.getCurrentPosition() - 10_000) < 100);
            SystemClock.sleep(300);
            scenario.onActivity(activity -> {
                assertSame(picture, activity.findViewById(R.id.tv_player));
                assertSame(player, picture.getPlayer());
                assertFalse(player.getPlayWhenReady());
                assertTrue(Math.abs(player.getCurrentPosition() - 10_000) < 100);
            });

            key(KeyEvent.KEYCODE_MEDIA_PLAY);
            await("same player resumes from the chosen chapter", () -> player.isPlaying()
                    && player.getCurrentPosition() > 10_150 && player.getCurrentPosition() < 19_000);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus("0:10 · Middle");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focus("0:20 · End");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focus(CHAPTERS);
            await("same player continues playing after the second chapter jump", () -> picture.getPlayer() == player
                    && player.isPlaying() && player.getCurrentPosition() > 20_150);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focus("Startup diagnostics");
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            focus(CHAPTERS);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            toCaptions();
        }
    }

    @Test public void noChapterControlForMissingOrInvalidCreatorChapters() throws Exception {
        for (var description : new String[]{null, "0:00 Intro\n0:09 Too short\n0:20 End"}) {
            try (var scenario = launch(description)) {
                awaitPlayback(scenario);
                focusControl(androidx.media3.ui.R.id.exo_play_pause, "center Play/Pause");
                key(KeyEvent.KEYCODE_DPAD_UP);
                focus("Startup diagnostics");
                scenario.onActivity(activity -> assertFalse("No visible chapter control",
                        hasVisibleLabel(activity.getWindow().getDecorView(), CHAPTERS)));
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                toCaptions();
                key(KeyEvent.KEYCODE_DPAD_LEFT);
                focus("Quality: Auto");
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                focus("Subtitles / CC");
            }
        }
    }

    private ActivityScenario<TvPlaybackActivity> launch(String description) throws Exception {
        // Generated 36-second blue H.264 (160x90, 24 fps, two-second GOP) and silent AAC.
        // Both are fragmented MP4 with global sidx and default-base-is-moof (test APK only).
        byte[] video = asset("chapter-video.mp4"), audio = asset("chapter-audio.mp4");
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            var url = request.url();
            assertTrue(url.isHttps() && url.host().equals("fixture.googlevideo.com")
                    && url.encodedPath().equals("/videoplayback"));
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
            byte[] track = switch (url.queryParameter("track")) {
                case "video" -> video;
                case "audio" -> audio;
                default -> throw new AssertionError("Unknown controlled media track");
            };
            var range = url.queryParameter("range").split("-");
            int first = Integer.parseInt(range[0]), last = Integer.parseInt(range[1]);
            assertTrue(first >= 0 && first <= last && last < track.length);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Fixture").body(ResponseBody.create(Arrays.copyOfRange(track, first, last + 1), null)).build();
        }).build();
        var formats = new JSONArray()
                .put(format("video", video.length, "video/mp4; codecs=\"avc1.4d400a\"", 772, 1027)
                        .put("width", 160).put("height", 90))
                .put(format("audio", audio.length, "audio/mp4; codecs=\"mp4a.40.2\"", 728, 983));
        var captions = new JSONArray().put(new JSONObject().put("languageCode", "en")
                .put("name", new JSONObject().put("simpleText", "English"))
                .put("baseUrl", "https://www.youtube.com/api/timedtext?v=" + ID + "&lang=en"));
        var reply = new JSONObject()
                .put("videoDetails", new JSONObject().put("videoId", ID).put("lengthSeconds", "36")
                        .put("shortDescription", description))
                .put("playabilityStatus", new JSONObject().put("status", "OK"))
                .put("streamingData", new JSONObject().put("adaptiveFormats", formats))
                .put("captions", new JSONObject().put("playerCaptionsTracklistRenderer",
                        new JSONObject().put("captionTracks", captions)));
        TvPlaybackActivity.resolverForTest = (id, attempt) -> PublicVideoSource.assemble(id, reply, attempt, http);
        return ActivityScenario.launch(new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                .putExtra("video-id", ID).putExtra("video-title", "Creator chapters fixture"));
    }

    private byte[] asset(String name) throws Exception {
        try (var stream = test.getContext().getAssets().open(name)) { return stream.readAllBytes(); }
    }

    private static JSONObject format(String track, int bytes, String mime, int start, int end) throws Exception {
        return new JSONObject().put("url", "https://fixture.googlevideo.com/videoplayback?expire=4102444800&track=" + track)
                .put("contentLength", bytes).put("bitrate", 32_000).put("mimeType", mime)
                .put("initRange", new JSONObject().put("start", 0).put("end", start - 1))
                .put("indexRange", new JSONObject().put("start", start).put("end", end));
    }

    private PlayerView awaitPlayback(ActivityScenario<TvPlaybackActivity> scenario) {
        PlayerView[] picture = {null};
        scenario.onActivity(activity -> picture[0] = activity.findViewById(R.id.tv_player));
        await("controlled DASH renders and advances", 20_000, () -> {
            var player = picture[0].getPlayer();
            return player != null && player.isPlaying() && player.getCurrentPosition() > 200
                    && player.getDuration() == 36_000 && player.getVideoSize().height == 90;
        });
        return picture[0];
    }

    private void toCaptions() {
        focusControl(androidx.media3.ui.R.id.exo_play_pause, "center Play/Pause");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        focusControl(androidx.media3.ui.R.id.exo_progress, "timeline");
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        focusControl(R.id.tv_player_dock_play, "dock Play/Pause");
        for (String label : new String[]{"Speed: 1×", "Quality: Auto", "Subtitles / CC"}) {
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

    private void key(int code) { test.sendKeyDownUpSync(code); }

    private void focus(String label) {
        await("focus on " + label, () -> WindowInspector.getGlobalWindowViews().stream().anyMatch(root -> {
            if (!root.hasWindowFocus()) return false;
            var focused = root.findFocus();
            return hasVisibleLabel(focused instanceof ListView list ? list.getSelectedView() : focused, label);
        }));
    }

    private static boolean hasVisibleLabel(View view, String label) {
        if (view == null || !view.isShown()) return false;
        if (view instanceof TextView text && label.contentEquals(text.getText())) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasVisibleLabel(group.getChildAt(i), label)) return true;
            }
        }
        return false;
    }

    private void await(String stage, BooleanSupplier condition) {
        await(stage, 8_000, condition);
    }

    private void await(String stage, long timeoutMs, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        boolean[] matched = {false};
        do {
            test.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
            if (matched[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + stage);
    }
}
