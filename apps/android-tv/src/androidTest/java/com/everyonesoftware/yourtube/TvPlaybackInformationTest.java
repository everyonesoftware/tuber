package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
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
public final class TvPlaybackInformationTest {
    private static final String ID = "fixture0001", INFO = "Video information";
    private static final String TITLE = "A controlled video", CHANNEL = "Fixture publisher";
    private static final String FIRST = "First paragraph", LAST = "Last paragraph";
    private static final String CHAPTERS = "0:00 Intro\n0:10 Middle\n0:20 End\n\n";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private final AtomicInteger resolves = new AtomicInteger(), requests = new AtomicInteger();

    @After public void clearResolver() { TvPlaybackActivity.resolverForTest = null; }

    @Test public void remoteScrollsDescriptionAndBackPreservesPlayback() throws Exception {
        String description = CHAPTERS + FIRST + "\nhttps://fixture.googlevideo.com/videoplayback?signature=hidden\n"
                + "www.example.test/hidden //example.test/hidden mailto:someone@example.test\n"
                + "example.com/hidden?signature=hidden\n"
                + "More creator notes and context.\n".repeat(65) + LAST;
        try (var scenario = launch(description, true)) {
            var picture = awaitPlayback(scenario);
            toInformation(true, true);
            key(KeyEvent.KEYCODE_MEDIA_PAUSE);
            focus(INFO);
            Player[] attached = {null};
            long paused = 12_000;
            scenario.onActivity(activity -> {
                attached[0] = picture.getPlayer();
                assertFalse(attached[0].getPlayWhenReady());
                // Use a settled seek, not the last position snapshot during the pause transition.
                attached[0].seekTo(paused);
            });
            await("same source paused and buffered", () -> !attached[0].isPlaying()
                    && attached[0].getPlaybackState() == Player.STATE_READY
                    && attached[0].getCurrentPosition() == paused
                    && attached[0].getBufferedPosition() == attached[0].getDuration());
            int before = requests.get();
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("focused native description scroller", () -> focused() instanceof ScrollView);
            await("visible video title, publisher, publication age and first paragraph", () -> {
                var window = focusedWindow();
                var body = text(window, FIRST);
                if (body == null || text(window, TITLE) == null || text(window, CHANNEL) == null
                        || text(window, "2 days ago") == null || text(window, "Published March 8, 2024") == null) return false;
                var value = body.getText().toString();
                return value.contains(LAST) && !value.contains("hidden") && !value.contains("example.")
                        && body.getUrls().length == 0 && !body.isClickable();
            });
            for (int i = 0; i < 18; i++) key(KeyEvent.KEYCODE_DPAD_DOWN);
            await("last description line inside the scroller viewport", () -> {
                var body = text(focusedWindow(), LAST);
                if (body == null) return false;
                var visible = new Rect();
                int line = body.getLayout().getLineForOffset(body.getText().length() - 1);
                return body.getLocalVisibleRect(visible) && body.getLayout().getLineBottom(line) <= visible.bottom
                        && body.getLayout().getLineTop(line) >= visible.top;
            });
            key(KeyEvent.KEYCODE_BACK);
            focus(INFO);
            scenario.onActivity(activity -> {
                var player = picture.getPlayer();
                assertSame(attached[0], player);
                assertFalse(player.getPlayWhenReady());
                assertEquals(Player.STATE_READY, player.getPlaybackState());
                assertEquals(paused, player.getCurrentPosition());
            });
            assertEquals(1, resolves.get());
            assertEquals(before, requests.get());
            key(KeyEvent.KEYCODE_MEDIA_PLAY);
            await("same player resumes", () -> picture.getPlayer() == attached[0] && attached[0].isPlaying()
                    && attached[0].getCurrentPosition() > paused + 150);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("description reopens at the top", () -> focused() instanceof ScrollView scroll && scroll.getScrollY() == 0);
            long[] openedAt = {0};
            test.runOnMainSync(() -> openedAt[0] = attached[0].getCurrentPosition());
            await("the same player advances while the description has focus", () -> focused() instanceof ScrollView
                    && picture.getPlayer() == attached[0] && attached[0].isPlaying()
                    && attached[0].getCurrentPosition() > openedAt[0] + 150);
            key(KeyEvent.KEYCODE_BACK);
            focus(INFO);
            await("opening and closing information while running does not pause playback",
                    () -> picture.getPlayer() == attached[0] && attached[0].isPlaying());
        }
    }

    @Test public void remoteCanReachInformationWithEitherOrNeitherOptionalControl() throws Exception {
        for (var combination : new boolean[][]{{false, true}, {true, false}, {false, false}}) {
            try (var scenario = launch(combination[0] ? CHAPTERS : null, combination[1])) {
                // Test the focus route after the real controller has hidden, not inside its autoplay timeout.
                var picture = awaitPlayback(scenario);
                await("playback controller automatically hides", () -> !picture.isControllerFullyVisible());
                key(KeyEvent.KEYCODE_DPAD_UP); // A real remote key reveals the controller and focuses Play/Pause.
                scenario.onActivity(activity -> picture.setControllerShowTimeoutMs(0));
                toInformation(combination[0], combination[1]);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("native information dialog is focused even without a description",
                        () -> focused() instanceof ScrollView && text(focusedWindow(), TITLE) != null);
                if (!combination[0]) await("missing description has a native empty state",
                        () -> text(focusedWindow(), "No description available.") != null);
                key(KeyEvent.KEYCODE_BACK);
                focus(INFO);
                key(KeyEvent.KEYCODE_DPAD_LEFT);
                focus("Startup diagnostics");
                if (combination[0]) {
                    key(KeyEvent.KEYCODE_DPAD_LEFT);
                    focus("Chapters");
                }
            }
        }
    }

    @Test public void informationDoesNotReplaceFailureRecovery() {
        TvPlaybackActivity.resolverForTest = (id, owner) -> { throw new java.io.IOException(); };
        try (var scenario = launchActivity(false)) {
            focus("Retry");
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            focus(INFO);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("fallback retains only supplied metadata", () -> text(focusedWindow(), TITLE) != null
                    && text(focusedWindow(), CHANNEL) != null && text(focusedWindow(), "Published") == null
                    && text(focusedWindow(), "No description available.") != null);
            key(KeyEvent.KEYCODE_BACK);
            focus(INFO);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focus("Retry");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focus("Open in YouTube");
        }
    }

    private ActivityScenario<TvPlaybackActivity> launch(String description, boolean hasCaptions) throws Exception {
        // Reuse the synthetic 36-second H.264/AAC SegmentBase tracks from the TV chapters test.
        byte[] video = asset("chapter-video.mp4"), audio = asset("chapter-audio.mp4");
        var http = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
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
        var reply = new JSONObject()
                .put("videoDetails", new JSONObject().put("videoId", ID).put("lengthSeconds", "36")
                        .put("shortDescription", description))
                .put("playabilityStatus", new JSONObject().put("status", "OK"))
                .put("streamingData", new JSONObject().put("adaptiveFormats", new JSONArray()
                        .put(format("video", video.length, "video/mp4; codecs=\"avc1.4d400a\"", 772, 1027)
                                .put("width", 160).put("height", 90))
                        .put(format("audio", audio.length, "audio/mp4; codecs=\"mp4a.40.2\"", 728, 983))));
        if (hasCaptions) {
            var captions = new JSONArray().put(new JSONObject().put("languageCode", "en")
                    .put("name", new JSONObject().put("simpleText", "English"))
                    .put("baseUrl", "https://www.youtube.com/api/timedtext?v=" + ID + "&lang=en"));
            reply.put("captions", new JSONObject().put("playerCaptionsTracklistRenderer",
                    new JSONObject().put("captionTracks", captions)));
        }
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            resolves.incrementAndGet();
            return PublicVideoSource.assemble(id, reply, attempt, http);
        };
        return launchActivity(true);
    }

    private ActivityScenario<TvPlaybackActivity> launchActivity(boolean publication) {
        var intent = new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                .putExtra("video-id", ID).putExtra("video-title", TITLE).putExtra("video-channel", CHANNEL);
        if (publication) intent.putExtra("video-published-age", "2 days ago").putExtra("video-published-date", "2024-03-08");
        return ActivityScenario.launch(intent);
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

    private void toInformation(boolean chapters, boolean captions) {
        await("center Play/Pause has focus with the expected captions and chapters controls", () -> {
            var focused = focused();
            return focused != null && focused.isShown() && focused.getId() == androidx.media3.ui.R.id.exo_play_pause
                    && (text(focusedWindow(), "Subtitles / CC") != null) == captions
                    && (text(focusedWindow(), "Chapters") != null) == chapters;
        });
        key(KeyEvent.KEYCODE_DPAD_UP);
        if (chapters) {
            focus("Chapters");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
        }
        focus("Startup diagnostics");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        focus(INFO);
    }

    private void key(int code) { test.sendKeyDownUpSync(code); }
    private void focus(String label) { await("focus on " + label, () -> text(focused(), label) != null); }
    private static View focused() {
        var window = focusedWindow();
        return window == null ? null : window.findFocus();
    }
    private static View focusedWindow() {
        return WindowInspector.getGlobalWindowViews().stream().filter(View::hasWindowFocus).findFirst().orElse(null);
    }
    private static TextView text(View view, String text) {
        if (view == null || !view.isShown()) return null;
        if (view instanceof TextView label && label.getText().toString().contains(text)) return label;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = text(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }
    private void await(String stage, BooleanSupplier check) {
        await(stage, 8_000, check);
    }
    private void await(String stage, long timeoutMs, BooleanSupplier check) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        boolean[] matched = {false};
        do {
            test.runOnMainSync(() -> matched[0] = check.getAsBoolean());
            if (matched[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + stage);
    }
}
