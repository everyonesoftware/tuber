package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RadioButton;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.AssetDataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class PlaybackTest {
    @Test public void nowPlayingMinimizesWithoutReplacingPlayerAndHasNoRecommendationShelf() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Player[] current = {null};
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 500, "start playback");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                View title = root.findViewWithTag("nowPlayingTitle");
                assertNotNull("Now playing title", title);
                assertTrue(title.isShown());
                assertFalse(containsLabel(root, "More to watch"));
                current[0] = stage(activity).getPlayer();
                View minimize = root.findViewWithTag("minimizePlayer");
                assertNotNull(minimize);
                assertTrue(minimize.performClick());
                assertFalse(stage(activity).isShown());
                for (String tab : new String[]{"Home", "Subscriptions", "History", "You"}) {
                    assertTrue("Missing bottom tab: " + tab, root.findViewWithTag("tab:" + tab).isShown());
                }
                View history = root.findViewWithTag("tab:History");
                assertTrue(history.isShown());
                assertTrue(history.performClick());
                assertSame(current[0], stage(activity).getPlayer());
            });
            await(scenario, player -> player == current[0] && player.isPlaying()
                    && player.getCurrentPosition() > 1000, "mini-player advances across tabs");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertTrue(root.findViewWithTag("restorePlayer").performClick());
                assertTrue(stage(activity).isShown());
                assertSame(current[0], stage(activity).getPlayer());
                assertTrue(root.findViewWithTag("closePlayer").performClick());
                assertNull(stage(activity).getPlayer());
                assertTrue(root.findViewWithTag("tab:History").isSelected());
            });
        }
    }

    @Test public void liveThemeSwitchWhilePlayingKeepsActivityAndAdvancingPlayer() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Player[] owner = {null};
            MainActivity[] initial = {null};
            long[] position = {0};
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 700, "before theme switch");
            scenario.onActivity(activity -> {
                initial[0] = activity;
                owner[0] = stage(activity).getPlayer();
                position[0] = owner[0].getCurrentPosition();
                chooseTheme(activity, "ember-yam");
                assertEquals(0xff251e25, background(activity));
                activity.getOnBackPressedDispatcher().onBackPressed();
                assertTrue("Back returns to local playback", stage(activity).isShown());
            });
            await(scenario, player -> player == owner[0] && player.isPlaying()
                    && player.getCurrentPosition() > position[0] + 400, "after theme switch");
            scenario.onActivity(activity -> {
                assertSame(initial[0], activity);
                chooseTheme(activity, "root-cellar");
                assertEquals(0xff22291f, background(activity));
            });
        }
    }

    @Test public void endedMiniPlayerOffersReplayInOneTap() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getDuration() > 1000, "before seeking to end");
            scenario.onActivity(activity -> {
                Player player = stage(activity).getPlayer();
                activity.findViewById(R.id.minimize_player).performClick();
                player.seekTo(player.getDuration() - 50);
            });
            await(scenario, player -> player.getPlaybackState() == Player.STATE_ENDED, "minimized playback ends");
            scenario.onActivity(activity -> {
                View toggle = activity.findViewById(R.id.toggle_mini_player);
                assertTrue(toggle.isShown());
                assertEquals(activity.getString(R.string.nav_play), toggle.getContentDescription());
                assertTrue(toggle.performClick());
            });
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() < 5000, "replay near start");
        }
    }

    static void chooseTheme(MainActivity activity, String key) {
        View settings = activity.findViewById(android.R.id.content).findViewWithTag("settings");
        assertNotNull("Settings must be available on this screen", settings);
        assertTrue(settings.isShown());
        settings.performClick();
        RadioButton option = activity.findViewById(android.R.id.content).findViewWithTag(key);
        assertNotNull("Theme option " + key, option);
        assertTrue(option.isShown());
        option.performClick();
        assertTrue(option.isChecked());
    }

    static int background(MainActivity activity) {
        return ((ColorDrawable) activity.findViewById(R.id.root).getBackground()).getColor();
    }

    @Test public void nativeStageRendersDashAndSeeksWhilePaused() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicBoolean firstFrame = new AtomicBoolean();
            scenario.onActivity(activity -> {
                activity.openSource(fixture(), true);
                Player player = stage(activity).getPlayer();
                assertNotNull("The native stage must attach the opened source", player);
                player.addListener(new Player.Listener() {
                    @Override public void onRenderedFirstFrame() { firstFrame.set(true); }
                });
            });
            await(scenario, player -> firstFrame.get() && player.isPlaying()
                    && player.getCurrentPosition() >= 700
                    && player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO)
                    && player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_VIDEO), "first frame and advancing audio/video");
            scenario.onActivity(activity -> {
                Player player = stage(activity).getPlayer();
                player.pause();
                player.seekTo(8000);
            });
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY
                    && !player.getPlayWhenReady() && Math.abs(player.getCurrentPosition() - 8000) < 250,
                    "paused seek landing");
            scenario.onActivity(activity -> stage(activity).getPlayer().play());
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 8400, "resume after seek");
        }
    }

    @Test public void leavingForegroundDetachesAndReturnsPaused() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 1000, "before background");
            AtomicLong position = new AtomicLong();
            scenario.onActivity(activity -> position.set(stage(activity).getPlayer().getCurrentPosition()));
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.onActivity(activity -> assertNull("Stopped stage must release its attachment", stage(activity).getPlayer()));
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY && !player.getPlayWhenReady()
                    && Math.abs(player.getCurrentPosition() - position.get()) < 1000, "paused foreground restoration");
        }
    }

    private static PlayerView stage(MainActivity activity) { return activity.findViewById(R.id.player); }

    private static boolean containsLabel(View view, String label) {
        if (!view.isShown()) return false;
        if (view instanceof TextView text && label.contentEquals(text.getText())) return true;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsLabel(group.getChildAt(i), label)) return true;
            }
        }
        return false;
    }

    static DashMediaSource fixture() {
        Context test = InstrumentationRegistry.getInstrumentation().getContext();
        return new DashMediaSource.Factory(() -> new AssetDataSource(test))
                .createMediaSource(MediaItem.fromUri(Uri.parse("asset:///manifest.mpd")));
    }

    private static void await(ActivityScenario<MainActivity> scenario, Predicate<Player> condition, String phase) {
        AtomicBoolean passed = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 30_000;
        do {
            scenario.onActivity(activity -> {
                Player player = stage(activity).getPlayer();
                assertNotNull("Player missing: " + phase, player);
                PlaybackException error = player.getPlayerError();
                assertNull(error == null ? "" : error.getErrorCodeName(), error);
                passed.set(condition.test(player));
            });
            if (passed.get()) return;
            SystemClock.sleep(80);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Timed out: " + phase);
    }
}
