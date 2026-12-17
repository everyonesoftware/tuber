package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.AssetDataSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import java.util.LinkedHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public class TvPlaybackControlsTest {
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @Test public void fullscreenStartsOnTransportAndTimelineEnterTogglesPlayback() throws InterruptedException {
        TvPlaybackActivity.resolverForTest = (id, attempt) -> new ProgressiveMediaSource.Factory(
                () -> new AssetDataSource(test.getContext())).createMediaSource(MediaItem.fromUri("asset:///video.mp4"));
        try (var scenario = launch()) {
            TvPlaybackActivity[] host = {null};
            scenario.onActivity(activity -> host[0] = activity);
            await("fullscreen playback is ready", () -> media(host[0]) != null && media(host[0]).isPlaying());
            scenario.onActivity(activity -> {
                var view = host[0].<PlayerView>findViewById(R.id.tv_player);
                assertEquals("video fills the activity", activity.findViewById(android.R.id.content).getHeight(), view.getHeight());
                assertTrue("play/pause gains focus on entry; focus=" + activity.getCurrentFocus(),
                        view.findViewById(androidx.media3.ui.R.id.exo_play_pause).hasFocus());
            });
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await("timeline gains focus", () -> host[0].findViewById(androidx.media3.ui.R.id.exo_progress).hasFocus());
            key(KeyEvent.KEYCODE_ENTER);
            await("Enter pauses without leaving the timeline", () -> !media(host[0]).getPlayWhenReady()
                    && host[0].findViewById(androidx.media3.ui.R.id.exo_progress).hasFocus());
            assertFullscreenIconsArePainted(host[0]);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("OK resumes without leaving the timeline", () -> media(host[0]).getPlayWhenReady()
                    && host[0].findViewById(androidx.media3.ui.R.id.exo_progress).hasFocus());
        } finally {
            TvPlaybackActivity.resolverForTest = null;
        }
    }

    @Test public void remoteSelectsSpeedWithoutRestartingPlayback() {
        TvPlaybackActivity.resolverForTest = (id, attempt) -> new ProgressiveMediaSource.Factory(
                () -> new AssetDataSource(test.getContext())).createMediaSource(MediaItem.fromUri("asset:///video.mp4"));
        try (var scenario = launch()) {
            Player[] attached = {null};
            long[] before = {0};
            TvPlaybackActivity[] host = {null};
            scenario.onActivity(activity -> host[0] = activity);
            await("fixture starts decoding and advancing", () -> {
                var p = attached[0] = media(host[0]);
                return p != null && p.getVideoSize().height > 0 && p.isPlaying() && p.getCurrentPosition() > 250;
            });
            focusSpeed(host[0]);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocus("1×");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitFocus("1.25×");
            test.runOnMainSync(() -> before[0] = attached[0].getCurrentPosition());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocus("Speed: 1.25×");
            await("same player advances at 1.25×", () -> attached[0].getPlaybackParameters().speed == 1.25f
                    && attached[0].isPlaying() && attached[0].getCurrentPosition() > before[0] + 150);
            scenario.onActivity(activity -> assertSame(attached[0], media(activity)));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocus("1.25×");
            key(KeyEvent.KEYCODE_DPAD_UP);
            awaitFocus("1×");
            key(KeyEvent.KEYCODE_BACK);
            awaitFocus("Speed: 1.25×");
        } finally {
            TvPlaybackActivity.resolverForTest = null;
        }
    }

    @Test public void remoteSwitchesVideoHeightAndReturnsToAdaptiveWithoutResettingPlayback() throws Exception {
        try (var fixture = new TvAdaptivePlaybackFixture(test)) {
            TvPlaybackActivity.resolverForTest = (id, attempt) -> fixture.source();
            try (var scenario = launch()) {
                TvPlaybackActivity[] host = {null};
                scenario.onActivity(activity -> host[0] = activity);
                await("adaptive fixture starts with audio and two selected video renditions", () -> {
                    var p = media(host[0]);
                    return p != null && p.isPlaying() && p.getVideoSize().height > 0 && p.getCurrentPosition() > 500
                            && selectedTracks(p, C.TRACK_TYPE_VIDEO) == 2 && selectedTracks(p, C.TRACK_TYPE_AUDIO) == 1;
                });
                Player[] attached = {null};
                long[] clock = {0};
                test.runOnMainSync(() -> attached[0] = media(host[0]));
                var p = attached[0];
                focusSpeed(host[0]);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("1×");
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                awaitFocus("1.25×");
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("Speed: 1.25×");
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                awaitFocus("Quality: Auto");
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("Auto");
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                awaitFocus("180p");
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                awaitFocus("90p");
                test.runOnMainSync(() -> clock[0] = p.getCurrentPosition());
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("Quality: 90p");
                await("same player renders 90p with audio and an advancing clock", () -> media(host[0]) == p
                        && atManualHeight(p, 90) && p.getCurrentPosition() > clock[0] + 100);

                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("90p");
                key(KeyEvent.KEYCODE_DPAD_UP);
                awaitFocus("180p");
                test.runOnMainSync(() -> clock[0] = p.getCurrentPosition());
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("Quality: 180p");
                await("same player renders 180p with audio and an advancing clock", () -> media(host[0]) == p
                        && atManualHeight(p, 180) && p.getCurrentPosition() > clock[0] + 100);

                key(KeyEvent.KEYCODE_MEDIA_PAUSE);
                await("media key pauses ready playback", () -> p.getPlaybackState() == Player.STATE_READY
                        && !p.getPlayWhenReady() && !p.isPlaying());
                awaitFocus("Quality: 180p");
                test.runOnMainSync(() -> clock[0] = p.getCurrentPosition());
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("180p");
                key(KeyEvent.KEYCODE_DPAD_UP);
                awaitFocus("Auto");
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus("Quality: Auto");
                try {
                    await("Auto restores both selected renditions while paused", () -> media(host[0]) == p
                            && selectedTracks(p, C.TRACK_TYPE_VIDEO) == 2 && selectedTracks(p, C.TRACK_TYPE_AUDIO) == 1
                            && p.getTrackSelectionParameters().overrides.isEmpty() && !p.getPlayWhenReady()
                            && Math.abs(p.getCurrentPosition() - clock[0]) < 100);
                } catch (AssertionError missing) {
                    test.runOnMainSync(() -> missing.addSuppressed(new AssertionError(
                            "samePlayer=" + (media(host[0]) == p) + ", state=" + p.getPlaybackState()
                                    + ", selectedVideo=" + selectedTracks(p, C.TRACK_TYPE_VIDEO)
                                    + ", selectedAudio=" + selectedTracks(p, C.TRACK_TYPE_AUDIO)
                                    + ", overrides=" + p.getTrackSelectionParameters().overrides.size()
                                    + ", playWhenReady=" + p.getPlayWhenReady()
                                    + ", positionDeltaMs=" + (p.getCurrentPosition() - clock[0]))));
                    throw missing;
                }
                key(KeyEvent.KEYCODE_MEDIA_PLAY);
                await("Auto continues from the retained clock and speed", () -> p.isPlaying()
                        && p.getPlaybackParameters().speed == 1.25f && p.getCurrentPosition() > clock[0] + 150);
            } finally {
                TvPlaybackActivity.resolverForTest = null;
            }
        }
    }

    private void assertFullscreenIconsArePainted(TvPlaybackActivity host) throws InterruptedException {
        var targets = new LinkedHashMap<String, Rect>();
        var ready = new CountDownLatch(1);
        var result = new int[]{PixelCopy.ERROR_UNKNOWN};
        var frame = new Bitmap[1];
        test.runOnMainSync(() -> {
            var dockPlay = host.<TextView>findViewById(R.id.tv_player_dock_play);
            targets.put("Dock Play", iconCenter(dockPlay));
            for (int id : new int[]{R.id.tv_player_actions, R.id.tv_player_corner}) {
                var row = host.<ViewGroup>findViewById(id);
                for (int i = 0; i < row.getChildCount(); i++) {
                    var button = (TextView) row.getChildAt(i);
                    if (button.isShown() && button.isEnabled()) targets.put(button.getText().toString(), iconCenter(button));
                }
            }
            var decor = host.getWindow().getDecorView();
            frame[0] = Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
            // Copy the actual hardware-rendered window, excluding the separate video surface.
            PixelCopy.request(host.getWindow(), frame[0], status -> {
                result[0] = status;
                ready.countDown();
            }, new Handler(Looper.getMainLooper()));
        });
        assertTrue("player window capture completes", ready.await(3, TimeUnit.SECONDS));
        try {
            assertEquals("player window capture succeeds", PixelCopy.SUCCESS, result[0]);
            assertEquals("all six signed-out dock and corner buttons are present", 6, targets.size());
            for (var target : targets.entrySet()) {
                var bounds = target.getValue();
                int painted = 0;
                for (int y = bounds.top; y < bounds.bottom; y++) {
                    for (int x = bounds.left; x < bounds.right; x++) {
                        int color = frame[0].getPixel(x, y);
                        if ((color >>> 16 & 255) >= 245 && (color >>> 8 & 255) >= 230
                                && (color & 255) >= 225) painted++;
                    }
                }
                assertTrue(target.getKey() + " must paint a visible icon", painted >= 10);
            }
        } finally { frame[0].recycle(); }
    }

    private static Rect iconCenter(View button) {
        int[] location = new int[2];
        button.getLocationInWindow(location);
        int dx = button.getWidth() / 6, dy = button.getHeight() / 6;
        return new Rect(location[0] + dx, location[1] + dy,
                location[0] + button.getWidth() - dx, location[1] + button.getHeight() - dy);
    }

    private void focusSpeed(TvPlaybackActivity host) {
        key(KeyEvent.KEYCODE_MEDIA_PAUSE);
        await("play/pause is focused", () -> host.findViewById(androidx.media3.ui.R.id.exo_play_pause).hasFocus());
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        await("seek bar is focused", () -> host.findViewById(androidx.media3.ui.R.id.exo_progress).hasFocus());
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        awaitFocus("Play");
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        awaitFocus("Speed: 1×");
        key(KeyEvent.KEYCODE_MEDIA_PLAY);
    }

    private static int selectedTracks(Player media, int type) {
        int count = 0;
        for (var group : media.getCurrentTracks().getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) if (group.isTrackSelected(i)) count++;
        }
        return count;
    }

    private static boolean atManualHeight(Player p, int height) {
        return p.isPlaying() && p.getPlaybackParameters().speed == 1.25f && p.getVideoSize().height == height
                && selectedTracks(p, C.TRACK_TYPE_VIDEO) == 1 && selectedTracks(p, C.TRACK_TYPE_AUDIO) == 1
                && p.getTrackSelectionParameters().overrides.values().stream().anyMatch(override ->
                        override.getType() == C.TRACK_TYPE_VIDEO && override.trackIndices.size() == 1
                                && override.mediaTrackGroup.getFormat(override.trackIndices.get(0)).height == height);
    }

    private ActivityScenario<TvPlaybackActivity> launch() {
        return ActivityScenario.launch(new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                .putExtra("video-id", "fixture0001").putExtra("video-title", "Playback controls fixture"));
    }

    private static Player media(TvPlaybackActivity activity) {
        return ((PlayerView) activity.findViewById(R.id.tv_player)).getPlayer();
    }

    private void key(int code) { test.sendKeyDownUpSync(code); }

    private void awaitFocus(String label) {
        try {
            await("focused " + label, () -> WindowInspector.getGlobalWindowViews().stream()
                    .anyMatch(root -> root.hasWindowFocus() && focusedLabel(root.findFocus(), label)));
        } catch (AssertionError missing) {
            test.runOnMainSync(() -> {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    View focus = root.findFocus();
                    String detail = focus instanceof TextView text ? text.getText().toString()
                            : focus instanceof android.widget.ListView list ? "list row " + list.getSelectedItemPosition()
                            : focus == null ? "none" : focus.getClass().getSimpleName();
                    missing.addSuppressed(new AssertionError("Window active=" + root.hasWindowFocus() + "; focus=" + detail));
                }
            });
            throw missing;
        }
    }

    private static boolean focusedLabel(View focused, String label) {
        if (focused instanceof TextView text && label.contentEquals(text.getText())) return true;
        // A native single-choice dialog focuses its ListView, which owns the selected row.
        if (focused instanceof android.widget.ListView list) return focusedLabel(list.getSelectedView(), label);
        if (focused instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) if (focusedLabel(group.getChildAt(i), label)) return true;
        }
        return false;
    }

    private void await(String description, BooleanSupplier condition) {
        var deadline = SystemClock.uptimeMillis() + 8000;
        boolean[] matched = {false};
        do {
            test.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
            if (matched[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + description);
    }
}
