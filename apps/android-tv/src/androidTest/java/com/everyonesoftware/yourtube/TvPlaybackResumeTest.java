package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.lifecycle.Lifecycle;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.StreamKey;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public class TvPlaybackResumeTest {
    private static final int RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT;
    private static final int CENTER = KeyEvent.KEYCODE_DPAD_CENTER;
    private static final int DOWN = KeyEvent.KEYCODE_DPAD_DOWN;
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @Test public void restoresManualQualityOnSameActivityWithNewPlayer() throws Exception {
        exerciseResume(false);
    }

    @Test public void restoresSpeedAndFallsBackToAutoWhenManualHeightDisappears() throws Exception {
        exerciseResume(true);
    }

    private void exerciseResume(boolean dropManualHeight) throws Exception {
        var resolutions = new AtomicInteger();
        try (var fixture = new TvAdaptivePlaybackFixture(test)) {
            TvPlaybackActivity.resolverForTest = (id, attempt) -> {
                var source = fixture.source();
                if (resolutions.incrementAndGet() != 2 || !dropManualHeight) return source;
                // The replacement still has video and audio, but its catalog no longer has 90p.
                var item = source.getMediaItem().buildUpon()
                        .setStreamKeys(List.of(new StreamKey(0, 0, 0), new StreamKey(0, 1, 0))).build();
                return new DashMediaSource.Factory(FileDataSource::new).createMediaSource(item);
            };
            var intent = new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                    .putExtra("video-id", "fixture0001").putExtra("video-title", "Playback resume fixture");
            try (var scenario = ActivityScenario.<TvPlaybackActivity>launch(intent)) {
                TvPlaybackActivity[] host = {null};
                scenario.onActivity(activity -> host[0] = activity);
                Player[] original = {null};
                await("advancing DASH with two video renditions and audio", () -> {
                    var p = original[0] = media(host[0]);
                    return p != null && p.isPlaying() && p.getCurrentPosition() > 500
                            && selectedTracks(p, C.TRACK_TYPE_VIDEO) == 2 && selectedTracks(p, C.TRACK_TYPE_AUDIO) == 1;
                });
                await("fresh autoplay enables controller auto-show", () -> playerView(host[0]).getControllerAutoShow());
                toSpeed(host[0], "Speed: 1×");
                press(CENTER, "1×");
                press(DOWN, "1.25×");
                press(CENTER, "Speed: 1.25×");
                press(RIGHT, "Quality: Auto");
                press(CENTER, "Auto");
                press(DOWN, "180p");
                press(DOWN, "90p");
                press(CENTER, "Quality: 90p");
                await("90p playback before backgrounding", () -> original[0].isPlaying()
                        && original[0].getVideoSize().height == 90
                        && original[0].getPlaybackParameters().speed == 1.25f);
                long position = 4000;
                pauseAndSeek(original[0], position);

                var resumed = stopAndReturn(scenario, host[0], original[0], position);
                if (dropManualHeight) expectAuto(resumed, 1);
                else await("replacement owns a supported 90p override", () -> hasCurrentManualTrack(resumed, 90));
                await("replacement retains 1.25×", () -> resumed.getPlaybackParameters().speed == 1.25f);
                toSpeed(host[0], "Speed: 1.25×");
                press(CENTER, "1.25×");
                press(KeyEvent.KEYCODE_BACK, "Speed: 1.25×");
                var quality = dropManualHeight ? "Auto" : "90p";
                press(RIGHT, "Quality: " + quality);
                press(CENTER, quality);
                press(KeyEvent.KEYCODE_BACK, "Quality: " + quality);
                await("clock is still paused at the retained position", () -> paused(resumed) && near(resumed, position));
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PLAY);
                await("replacement advances on explicit Play with the expected video height and audio", () ->
                        resumed.isPlaying() && resumed.getCurrentPosition() > position + 150
                                && resumed.getPlaybackParameters().speed == 1.25f
                                && resumed.getVideoSize().height == (dropManualHeight ? 180 : 90)
                                && selectedTracks(resumed, C.TRACK_TYPE_AUDIO) == 1);
                await("explicit Play restores controller auto-show", () -> playerView(host[0]).getControllerAutoShow());
                pauseAndExpectController(host[0], resumed);
                if (dropManualHeight) {
                    long nextPosition = 6000;
                    seekPaused(resumed, nextPosition);
                    // When the original ladder comes back, the invalidated choice must stay Auto.
                    var pausedReplacement = stopAndReturn(scenario, host[0], resumed, nextPosition);
                    expectAuto(pausedReplacement, 2);
                    retryFromFailedPausedReplacement(host[0], pausedReplacement, fixture);
                }
                assertEquals(dropManualHeight ? 4 : 2, resolutions.get());
            } finally {
                TvPlaybackActivity.resolverForTest = null;
            }
        }
    }

    private void pauseAndSeek(Player p, long position) {
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);
        await("remote pauses before seeking", () -> paused(p));
        seekPaused(p, position);
    }

    private void seekPaused(Player p, long position) {
        test.runOnMainSync(() -> p.seekTo(position));
        await("paused interior seek landing before stop", () -> paused(p) && near(p, position));
    }

    private void pauseAndExpectController(TvPlaybackActivity host, Player p) {
        test.runOnMainSync(() -> playerView(host).hideController());
        await("controller fully hides before pausing", () -> controllerHidden(host));
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);
        await("remote Pause auto-shows the controller", () -> paused(p) && playerView(host).isControllerFullyVisible());
    }

    private void retryFromFailedPausedReplacement(TvPlaybackActivity host, Player retired,
                                                   TvAdaptivePlaybackFixture fixture) {
        var manifest = fixture.source().getMediaItem().localConfiguration.uri;
        var missing = new DashMediaSource.Factory(FileDataSource::new).createMediaSource(
                MediaItem.fromUri(Uri.parse(manifest + ".missing")));
        test.runOnMainSync(() -> {
            ((ExoPlayer) retired).setMediaSource(missing);
            retired.prepare();
        });
        await("media failure detaches the paused replacement", () -> media(host) == null);
        focus(host.getString(R.string.playback_retry));
        test.sendKeyDownUpSync(CENTER);
        Player[] retry = {null};
        await("Retry autoplays a fresh player with controller auto-show enabled", () -> {
            var p = retry[0] = media(host);
            return p != null && p != retired && p.isPlaying() && p.getCurrentPosition() > 150
                    && playerView(host).getControllerAutoShow();
        });
        pauseAndExpectController(host, retry[0]);
    }

    private Player stopAndReturn(ActivityScenario<TvPlaybackActivity> scenario, TvPlaybackActivity host,
                                 Player retired, long position) {
        scenario.moveToState(Lifecycle.State.CREATED);
        await("onStop detaches the player", () -> media(host) == null);
        scenario.moveToState(Lifecycle.State.RESUMED);
        scenario.onActivity(activity -> assertSame("Expected same Activity", host, activity));
        Player[] replacement = {null};
        String[] observed = {"no player"};
        try {
            await("new ready player paused at the saved position", () -> {
                var p = replacement[0] = media(host);
                if (p == null) return false;
                observed[0] = "state=" + p.getPlaybackState() + ", playWhenReady=" + p.getPlayWhenReady()
                        + ", position=" + p.getCurrentPosition() + ", expected=" + position;
                return p != retired && paused(p) && near(p, position);
            });
        } catch (AssertionError missing) {
            throw new AssertionError(missing.getMessage() + " (" + observed[0] + ")", missing);
        }
        await("paused replacement has controller auto-show disabled before remote input",
                () -> playerView(host).getUseController() && !playerView(host).getControllerAutoShow());
        await("paused replacement keeps controller hidden before remote input", () -> controllerHidden(host));
        return replacement[0];
    }

    private void expectAuto(Player p, int videoTracks) {
        await("Auto with current video renditions and audio", () -> selectedTracks(p, C.TRACK_TYPE_VIDEO) == videoTracks
                && selectedTracks(p, C.TRACK_TYPE_AUDIO) == 1 && p.getTrackSelectionParameters().overrides.isEmpty());
    }

    private static boolean paused(Player p) {
        return p.getPlaybackState() == Player.STATE_READY && !p.getPlayWhenReady() && !p.isPlaying();
    }

    private static boolean near(Player p, long position) {
        return Math.abs(p.getCurrentPosition() - position) <= 100;
    }

    private static boolean hasCurrentManualTrack(Player p, int height) {
        var overrides = p.getTrackSelectionParameters().overrides;
        if (overrides.size() != 1 || selectedTracks(p, C.TRACK_TYPE_VIDEO) != 1
                || selectedTracks(p, C.TRACK_TYPE_AUDIO) != 1) return false;
        var override = overrides.values().iterator().next();
        if (override.trackIndices.size() != 1) return false;
        int index = override.trackIndices.get(0);
        return p.getCurrentTracks().getGroups().stream().anyMatch(group -> group.getType() == C.TRACK_TYPE_VIDEO
                && group.getMediaTrackGroup() == override.mediaTrackGroup && group.isTrackSupported(index)
                && group.isTrackSelected(index) && group.getTrackFormat(index).height == height);
    }

    private static int selectedTracks(Player p, int type) {
        int count = 0;
        for (var group : p.getCurrentTracks().getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) if (group.isTrackSelected(i)) count++;
        }
        return count;
    }

    private static Player media(TvPlaybackActivity activity) {
        return playerView(activity).getPlayer();
    }

    private static PlayerView playerView(TvPlaybackActivity activity) {
        return activity.findViewById(R.id.tv_player);
    }

    private static boolean controllerHidden(TvPlaybackActivity activity) {
        return playerView(activity).findViewById(androidx.media3.ui.R.id.exo_controller).getVisibility() != View.VISIBLE;
    }

    private void press(int code, String label) {
        test.sendKeyDownUpSync(code);
        focus(label);
    }

    private void toSpeed(TvPlaybackActivity host, String label) {
        await("player window has input focus", host::hasWindowFocus);
        if (controllerHiddenOnMain(host)) test.sendKeyDownUpSync(DOWN); // First press only wakes the overlay.
        focusControl(host, androidx.media3.ui.R.id.exo_play_pause, "center Play/Pause");
        test.sendKeyDownUpSync(DOWN);
        focusControl(host, androidx.media3.ui.R.id.exo_progress, "timeline");
        test.sendKeyDownUpSync(DOWN);
        focusControl(host, R.id.tv_player_dock_play, "dock Play/Pause");
        press(RIGHT, label);
    }

    private boolean controllerHiddenOnMain(TvPlaybackActivity host) {
        boolean[] hidden = {false};
        test.runOnMainSync(() -> hidden[0] = !playerView(host).isControllerFullyVisible());
        return hidden[0];
    }

    private void focusControl(TvPlaybackActivity host, int id, String label) {
        await("focused " + label, () -> host.hasWindowFocus() && host.getCurrentFocus() != null
                && host.getCurrentFocus().isShown() && host.getCurrentFocus().getId() == id);
    }

    private void focus(String label) {
        await("focused " + label, () -> WindowInspector.getGlobalWindowViews().stream().anyMatch(root -> {
            if (!root.hasWindowFocus()) return false;
            var focused = root.findFocus();
            if (focused instanceof ListView list) focused = list.getSelectedView();
            return focused instanceof TextView text && label.contentEquals(text.getText());
        }));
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
