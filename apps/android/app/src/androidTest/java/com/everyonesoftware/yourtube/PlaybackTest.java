package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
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
    @Test public void touchOverlayFullscreenKeepsPlayerAndCloseReleasesIt() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            MainActivity[] original = {null};
            Player[] attached = {null};
            scenario.onActivity(activity -> activity.openSource(fixture(), false));
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY, "touch overlay ready");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                original[0] = activity;
                attached[0] = stage(activity).getPlayer();
                assertTrue(control(root, "playbackProgress").isShown());
                assertTrue(control(root, "playerPlay").isShown());
                verifyActionRow(activity);
                attached[0].seekTo(8000);
            });
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY
                    && Math.abs(player.getCurrentPosition() - 8000) < 250, "seek before fullscreen");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertTrue(control(root, "playerAction:fullscreen").performClick());
                assertFalse(root.findViewWithTag("nowPlayingTitle").isShown());
            });
            awaitOrientation(scenario, Configuration.ORIENTATION_LANDSCAPE);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                verifyActionRow(activity);
                assertSame(original[0], activity);
                assertSame(attached[0], stage(activity).getPlayer());
                assertTrue(control(root, "playerAction:fullscreen").performClick());
                assertTrue(root.findViewWithTag("nowPlayingTitle").isShown());
            });
            awaitOrientation(scenario, Configuration.ORIENTATION_PORTRAIT);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertSame(original[0], activity);
                assertSame(attached[0], stage(activity).getPlayer());
                assertEquals(8000, attached[0].getCurrentPosition(), 250);
                assertFalse(attached[0].getPlayWhenReady());
                control(root, "playerAction:fullscreen").performClick();
            });
            awaitOrientation(scenario, Configuration.ORIENTATION_LANDSCAPE);
            scenario.onActivity(activity -> control(activity.findViewById(R.id.root), "playerPlay").performClick());
            await(scenario, player -> player == attached[0] && player.isPlaying() && player.getCurrentPosition() > 8300,
                    "center play resumes same fullscreen player");
            tapView(scenario, activity -> stage(activity), .10f, .40f);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertFalse(control(root, "playerPlay").isShown());
                assertTrue(control(root, "closePlayer").isShown());
                assertTrue(control(root, "closePlayer").performClick());
                assertNull(stage(activity).getPlayer());
                assertTrue(root.findViewWithTag("tab:Home").isShown());
            });
        }
    }

    @Test public void hamburgerShowsMeasuredStartupAndSpeedSelectionChangesTheNativePlayer() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 500, "reported startup");
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playbackProgress"), .5f, .5f);
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            instrumentation.waitForIdleSync();
            var ui = instrumentation.getUiAutomation();
            var sheet = awaitWindow(ui, "Startup measured from attempt start");
            assertFalse(sheet.findAccessibilityNodeInfosByText("Playback progress").isEmpty());
            assertFalse(sheet.findAccessibilityNodeInfosByText("Player ready").isEmpty());
            assertFalse(sheet.findAccessibilityNodeInfosByText("Startup measured from attempt start").isEmpty());
            assertTrue("A local file never contacts YouTube", sheet.findAccessibilityNodeInfosByText("Find video streams").isEmpty());
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            instrumentation.waitForIdleSync();
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:speed"), .5f, .5f);
            instrumentation.waitForIdleSync();
            var menu = awaitWindow(ui, "1.5×");
            var choices = menu.findAccessibilityNodeInfosByText("1.5×");
            assertEquals(1, choices.size());
            assertTrue(choices.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK));
            await(scenario, player -> player.getPlaybackParameters().speed == 1.5f, "speed choice reaches player");
        }
    }

    private static AccessibilityNodeInfo awaitWindow(android.app.UiAutomation ui, String text) {
        for (int tries = 0; tries < 50; tries++) {
            var window = ui.getRootInActiveWindow();
            if (window != null && !window.findAccessibilityNodeInfosByText(text).isEmpty()) return window;
            SystemClock.sleep(100);
        }
        throw new AssertionError("Expected visible Android window: " + text);
    }

    @Test public void foregroundRestorationReportsReadyWithoutCountingTimeSpentPaused() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 500, "before foreground timing check");
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY && !player.getPlayWhenReady(), "restored paused");
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playbackProgress"), .5f, .5f);
            var ready = awaitWindow(ui, "Ready to play").findAccessibilityNodeInfosByText("Ready to play");
            String timing = ready.get(0).getText().toString();
            SystemClock.sleep(350);
            var later = awaitWindow(ui, "Ready to play").findAccessibilityNodeInfosByText("Ready to play");
            assertEquals("Waiting to press Play is not startup time", timing, later.get(0).getText().toString());
        }
    }

    private static void tapView(ActivityScenario<MainActivity> scenario, java.util.function.Function<MainActivity, View> find,
                                float horizontal, float vertical) {
        Rect bounds = new Rect();
        scenario.onActivity(activity -> assertTrue(find.apply(activity).getGlobalVisibleRect(bounds)));
        float x = bounds.left + horizontal * bounds.width();
        float y = bounds.top + vertical * bounds.height();
        long now = SystemClock.uptimeMillis();
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0);
            try { instrumentation.sendPointerSync(event); }
            finally { event.recycle(); }
        }
        instrumentation.waitForIdleSync();
    }

    private static View control(View root, String tag) {
        View control = root.findViewWithTag(tag);
        assertNotNull("Missing touch overlay control: " + tag, control);
        return control;
    }

    private static void awaitOrientation(ActivityScenario<MainActivity> scenario, int orientation) {
        AtomicBoolean ready = new AtomicBoolean();
        for (int i = 0; i < 100; i++) {
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                ready.set(activity.getResources().getConfiguration().orientation == orientation
                        && (orientation == Configuration.ORIENTATION_LANDSCAPE ? root.getWidth() > root.getHeight()
                        : root.getHeight() > root.getWidth()));
            });
            if (ready.get()) return;
            SystemClock.sleep(100);
        }
        fail("Player window did not reach requested orientation: " + orientation);
    }

    private static void verifyActionRow(MainActivity activity) {
        View root = activity.findViewById(R.id.root);
        View overlay = activity.findViewById(R.id.player_overlay);
        Rect bounds = new Rect();
        assertTrue(overlay.getGlobalVisibleRect(bounds));
        int lastX = -1, lastY = -1;
        for (String action : new String[]{"like", "save", "download", "speed", "quality", "captions", "share", "fullscreen"}) {
            View button = control(root, "playerAction:" + action);
            Rect target = new Rect();
            assertTrue(action, button.getGlobalVisibleRect(target));
            assertTrue(action + " stays in the stage", bounds.contains(target));
            assertEquals(action + " hit width", PhoneTheme.dp(button, 48), target.width());
            assertEquals(action + " hit height", PhoneTheme.dp(button, 48), target.height());
            assertTrue(action + " order", target.top > lastY || target.top == lastY && target.left > lastX);
            lastY = target.top;
            lastX = target.left;
        }
        assertEquals("Fullscreen is right-aligned", bounds.right, lastX + PhoneTheme.dp(root, 48));
    }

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
