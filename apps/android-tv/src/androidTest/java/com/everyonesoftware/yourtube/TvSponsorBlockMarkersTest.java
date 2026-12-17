package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import androidx.annotation.OptIn;
import androidx.lifecycle.Lifecycle;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public class TvSponsorBlockMarkersTest {
    private static final int SPONSOR = 0xff6ee2a0, INTRO = 0xff49dce9, OUTRO = 0xff789eff, FILLER = 0xfff38cab;
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @Test public void enabledRangesPaintWithoutMovingNativeSeekFocusAndRetireOnStop() throws Exception {
        var prefs = test.getTargetContext().getSharedPreferences("sponsor_block", Context.MODE_PRIVATE);
        prefs.edit().clear().putBoolean("enabled", true).putString("mode:intro", "AUTO")
                .putString("mode:filler", "ASK").commit();
        var requested = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TvSponsorBlock.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            requested.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) throw new java.io.IOException("fixture wait");
            } catch (InterruptedException stopped) { throw new java.io.IOException(stopped); }
            return new Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create("""
                            [{"videoID":"fixture0001","segments":[
                              {"category":"sponsor","actionType":"skip","segment":[4,8],"videoDuration":18},
                              {"category":"intro","actionType":"skip","segment":[6,10],"videoDuration":18},
                              {"category":"outro","actionType":"skip","segment":[11,13]},
                              {"category":"filler","actionType":"skip","segment":[13,15],"videoDuration":30}
                            ]}]
                            """, MediaType.get("application/json"))).build();
        }).build();
        try (var fixture = new TvAdaptivePlaybackFixture(test)) {
            TvPlaybackActivity.resolverForTest = (id, attempt) -> fixture.source();
            var intent = new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                    .putExtra("video-id", "fixture0001").putExtra("video-title", "SponsorBlock markers fixture");
            try (var scenario = ActivityScenario.<TvPlaybackActivity>launch(intent)) {
                var video = new PlayerView[1];
                var bar = new DefaultTimeBar[1];
                scenario.onActivity(activity -> {
                    video[0] = activity.findViewById(R.id.tv_player);
                    bar[0] = video[0].findViewById(androidx.media3.ui.R.id.exo_progress);
                });
                assertTrue("synthetic SponsorBlock lookup", requested.await(8, TimeUnit.SECONDS));
                await("focused playback window with ready native media", () -> video[0].hasWindowFocus()
                        && video[0].getPlayer() != null && video[0].getPlayer().getPlaybackState() == Player.STATE_READY);
                var player = new Player[1];
                test.runOnMainSync(() -> {
                    player[0] = video[0].getPlayer();
                    player[0].pause();
                    player[0].seekTo(2000);
                    video[0].showController();
                });
                await("visible, laid-out native seek bar", () -> bar[0].isShown() && bar[0].getWidth() > 200
                        && bar[0].isEnabled() && player[0].getPlaybackState() == Player.STATE_READY
                        && player[0].getCurrentPosition() == 2000 && player[0].getBufferedPosition() > 5500);
                await("center Play/Pause has focus before moving to the timeline", () ->
                        video[0].hasWindowFocus()
                                && video[0].findViewById(androidx.media3.ui.R.id.exo_play_pause).hasFocus());
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                await("D-pad Down focuses the native seek bar", () -> bar[0].hasFocus());
                var baseline = new Bitmap[1];
                scenario.onActivity(activity -> baseline[0] = render(bar[0]));
                release.countDown();
                await("Sponsor and Intro category pixels on the native time bar", () -> {
                    var marked = render(bar[0]);
                    try { return coloredColumn(marked, 5f / 18, SPONSOR) && coloredColumn(marked, 9f / 18, INTRO); }
                    finally { marked.recycle(); }
                });
                scenario.onActivity(activity -> {
                    assertTrue("marker arrival keeps native seek focus", bar[0].hasFocus());
                    var marked = render(bar[0]);
                    try {
                        assertTrue("earliest segment wins overlap", coloredColumn(marked, 7f / 18, SPONSOR));
                        assertFalse("disabled Outro is not painted", coloredColumn(marked, 12f / 18, OUTRO));
                        assertFalse("duration-mismatched Filler is not painted", coloredColumn(marked, 14f / 18, FILLER));
                        int x = Math.round(marked.getWidth() * 5f / 18);
                        int y = marked.getHeight() / 2;
                        assertNotEquals("the sampled pixel is native track", 0, baseline[0].getPixel(x, y));
                        assertEquals("native track is not painted over", baseline[0].getPixel(x, y), marked.getPixel(x, y));
                        int inset = Math.round(8 * bar[0].getResources().getDisplayMetrics().density);
                        x = inset + Math.round((marked.getWidth() - 2 * inset) * 2f / 18);
                        assertEquals("thumb sample is the native peach scrubber", 0xffffc19c, baseline[0].getPixel(x, y));
                        assertEquals("native progress and thumb remain", baseline[0].getPixel(x, y), marked.getPixel(x, y));
                    } finally { baseline[0].recycle(); marked.recycle(); }
                });
                long[] seekTarget = {-1};
                scenario.onActivity(activity -> player[0].addListener(new Player.Listener() {
                    @Override public void onPositionDiscontinuity(Player.PositionInfo before, Player.PositionInfo after, int reason) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK && seekTarget[0] < 0) seekTarget[0] = after.positionMs;
                    }
                }));
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("the same seek bar keeps focus and commits a D-pad seek", () -> bar[0].hasFocus()
                        && video[0].getPlayer() == player[0] && seekTarget[0] > 2000);
                scenario.moveToState(Lifecycle.State.CREATED);
                scenario.onActivity(activity -> {
                    assertNull("stopped attempt releases its player", video[0].getPlayer());
                    var stopped = render(bar[0]);
                    try {
                        assertFalse("retired Sponsor marker disappears", coloredColumn(stopped, 5f / 18, SPONSOR));
                        assertFalse("retired Intro marker disappears", coloredColumn(stopped, 9f / 18, INTRO));
                    } finally { stopped.recycle(); }
                });
            } finally { release.countDown(); }
        } finally {
            TvPlaybackActivity.resolverForTest = null;
            TvSponsorBlock.httpForTest = null;
            prefs.edit().clear().commit();
        }
    }

    private static Bitmap render(View view) {
        var image = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(image));
        return image;
    }

    private static boolean coloredColumn(Bitmap image, float fraction, int color) {
        int x = Math.round(image.getWidth() * fraction);
        for (int y = 0; y < image.getHeight(); y++) if (image.getPixel(x, y) == color) return true;
        return false;
    }

    private void key(int code) {
        var now = SystemClock.uptimeMillis();
        var down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_DPAD);
        assertTrue(test.getUiAutomation().injectInputEvent(down, true));
        assertTrue(test.getUiAutomation().injectInputEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), true));
    }

    private void await(String label, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        boolean[] found = {false};
        do {
            test.runOnMainSync(() -> found[0] = condition.getAsBoolean());
            if (found[0]) return;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + label);
    }
}
