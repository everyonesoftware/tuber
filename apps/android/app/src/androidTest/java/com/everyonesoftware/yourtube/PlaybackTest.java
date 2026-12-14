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
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityNodeInfo;

import android.widget.RadioButton;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.AssetDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.source.BaseMediaSource;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class PlaybackTest {
    @Test public void portraitTransportWorksOnThePictureWithOptionsBelowIt() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), false));
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY, "portrait controls ready");
            scenario.onActivity(activity -> {
                Rect picture = new Rect();
                assertTrue(stage(activity).getGlobalVisibleRect(picture));
                View root = activity.findViewById(R.id.root);
                for (String tag : new String[]{"playerPlay", "playerRewind", "playerForward", "playbackProgress", "playerAction:fullscreen"}) {
                    Rect button = new Rect();
                    assertTrue(tag, control(root, tag).getGlobalVisibleRect(button));
                    assertTrue(tag + " must sit on the portrait video", button.top >= picture.top && button.bottom <= picture.bottom);
                }
                Rect previous = new Rect(), progress = new Rect(), close = new Rect();
                assertNull("Direct controls replace the gear", root.findViewWithTag("playerSettings"));
                for (String action : new String[]{"speed", "quality", "captions", "share"}) {
                    View button = control(root, "playerAction:" + action);
                    Rect target = new Rect();
                    assertTrue(action, button.getGlobalVisibleRect(target));
                    assertTrue(action + " is below the picture", target.top >= picture.bottom);
                    assertEquals(action + " hit width", PhoneTheme.dp(button, 48), target.width());
                    assertEquals(action + " hit height", PhoneTheme.dp(button, 48), target.height());
                    assertTrue(action + " order", previous.isEmpty() || target.top == previous.top && previous.right <= target.left);
                    previous.set(target);
                }
                assertTrue(control(root, "playbackProgress").getGlobalVisibleRect(progress));
                assertTrue(control(root, "closePlayer").getGlobalVisibleRect(close));

                assertTrue(progress.right <= close.left && progress.top == close.top);
                assertFalse(root.findViewById(R.id.app_header).isShown());
                assertTrue(stage(activity).isClickable());
                assertFalse(control(root, "currentChapter").isShown());
            });
            tapView(scenario, PlaybackTest::stage, .12f, .45f);
            await(scenario, Player::isPlaying, "tap the picture to play");
            tapView(scenario, PlaybackTest::stage, .12f, .45f);
            await(scenario, p -> !p.getPlayWhenReady(), "tap the picture to pause");
        }
    }

    @Test public void portraitChapterPanelKeepsPlayingAndSeeksTheSamePlayer() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Player[] owned = {null};
            Rect video = new Rect();
            scenario.onActivity(activity -> activity.openSource(fixture(), true, java.util.Arrays.asList(
                    new VideoChapters.Chapter(0, "Trailhead"), new VideoChapters.Chapter(6, "Ridgeline"),
                    new VideoChapters.Chapter(12, "Summit"))));
            await(scenario, p -> p.isPlaying() && p.getCurrentPosition() > 300, "chapter fixture playing");
            scenario.onActivity(activity -> {
                owned[0] = stage(activity).getPlayer();
                assertTrue(stage(activity).getGlobalVisibleRect(video));
                assertEquals("Chapters: Trailhead", control(activity.findViewById(R.id.root), "currentChapter").getContentDescription());
            });
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "currentChapter"), .5f, .5f);
            AtomicLong before = new AtomicLong();
            scenario.onActivity(activity -> {
                Rect picture = new Rect(), list = new Rect();
                assertTrue(stage(activity).getGlobalVisibleRect(picture));
                assertEquals(video, picture);
                assertTrue(control(activity.findViewById(R.id.root), "chapterPanel").getGlobalVisibleRect(list));
                assertTrue(list.top >= picture.bottom);
                before.set(owned[0].getCurrentPosition());
            });
            await(scenario, p -> p == owned[0] && p.isPlaying() && p.getCurrentPosition() > before.get() + 350, "chapter list doesn't pause playback");
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "chapterRow:1"), .5f, .5f);
            await(scenario, p -> p == owned[0] && p.isPlaying() && p.getCurrentPosition() >= 6150, "chapter seek continues playback");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertFalse(control(root, "chapterPanel").isShown());
                assertTrue(control(root, "chapterRow:1").isSelected());
                assertEquals("Chapters: Ridgeline", control(root, "currentChapter").getContentDescription());
            });
            scenario.onActivity(activity -> assertSame(owned[0], stage(activity).getPlayer()));
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "currentChapter"), .5f, .5f);
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:speed"), .5f, .5f);
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            awaitWindow(instrumentation.getUiAutomation(), "1.5×");
            scenario.onActivity(activity -> assertFalse(control(activity.findViewById(R.id.root), "chapterPanel").isShown()));
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        }
    }

    @Test public void compactPortraitKeepsChapterAndActionsReachable() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View host = activity.findViewById(R.id.screen_host);
                var size = host.getLayoutParams();
                size.width = PhoneTheme.dp(host, 240);
                host.setLayoutParams(size);
                activity.openSource(fixture(), false, List.of(new VideoChapters.Chapter(0, "Trailhead"),
                        new VideoChapters.Chapter(5, "Middle"), new VideoChapters.Chapter(10, "End")));
            });
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "compact portrait fixture ready");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                Rect chapter = new Rect();
                assertTrue(control(root, "currentChapter").getGlobalVisibleRect(chapter));
                assertTrue("Chapter title has room to be read", chapter.width() >= PhoneTheme.dp(root, 72));
                for (String key : List.of("speed", "quality", "captions", "share")) {
                    Rect action = new Rect();
                    assertTrue(control(root, "playerAction:" + key).getGlobalVisibleRect(action));
                    assertEquals(key, PhoneTheme.dp(root, 48), action.width());
                    assertTrue(key, action.top >= chapter.bottom);
                }
            });
        }
    }

    @Test public void chapterRowsRemainReachableInAShortWindow() {
        // Some checkpoints run inside the same UI-thread callback as the assertions.
        var phase = new java.util.concurrent.atomic.AtomicReference<>("chapters-fixture-ready");
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            // This fixture checks touch-mode scroll restoration. Returning keyboard focus to the
            // chapter pill intentionally scrolls it into view in this short viewport.
            InstrumentationRegistry.getInstrumentation().setInTouchMode(true);
            scenario.onActivity(activity -> {
                View host = activity.findViewById(R.id.screen_host);
                var size = (android.widget.LinearLayout.LayoutParams) host.getLayoutParams();
                size.height = PhoneTheme.dp(host, 225);
                size.weight = 0;
                host.setLayoutParams(size);
                activity.openSource(fixture(), false, java.util.Arrays.asList(new VideoChapters.Chapter(0, "Start"),
                        new VideoChapters.Chapter(5, "Middle"), new VideoChapters.Chapter(10, "End")));
            });
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "short window chapter fixture");
            awaitDraw(scenario, activity -> {
                View host = activity.findViewById(R.id.screen_host);
                return laidOut(host) && host.getHeight() == PhoneTheme.dp(host, 225);
            }, "short chapter host");
            phase.set("chapters-open");
            scenario.onActivity(activity -> assertTrue(control(activity.findViewById(R.id.root), "currentChapter").performClick()));
            awaitDraw(scenario, activity -> laidOut(activity.findViewById(R.id.local_player))
                    && laidOut(activity.findViewById(R.id.player_chapters)), "chapter panel layout");
            phase.set("chapters-row-viewport");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                View scroll = control(root, "chapterScroll");
                assertTrue("chapter viewport must hold a row", scroll.getHeight() >= PhoneTheme.dp(scroll, 52));
                phase.set("chapters-player-scroll");
                View player = activity.findViewById(R.id.local_player);
                assertTrue("short player can scroll to the chapter list", player.canScrollVertically(1));
                player.scrollTo(0, 5000);
                scroll.scrollTo(0, 5000);
                phase.set("chapters-last-row-visible");
                View end = control(root, "chapterRow:2");
                assertTrue(end.getGlobalVisibleRect(new Rect()));
                phase.set("chapters-last-row-click");
                assertTrue("This chapter selection must use touch-mode scroll behavior", end.isInTouchMode());
                assertTrue(end.performClick());
            });
            phase.set("chapters-seek-paused");
            await(scenario, p -> Math.abs(p.getCurrentPosition() - 10_000) < 250 && !p.getPlayWhenReady(), "short-window seek stays paused");
            awaitDraw(scenario, activity -> laidOut(activity.findViewById(R.id.local_player))
                    && laidOut(activity.findViewById(R.id.player_details)), "restored details layout");
            phase.set("chapters-picture-restored");
            scenario.onActivity(activity -> {
                assertEquals("Dismissing Chapters returns to the picture", 0, activity.findViewById(R.id.local_player).getScrollY());
                assertTrue(stage(activity).getGlobalVisibleRect(new Rect()));
                phase.set("chapters-scroll-before-replace");
                activity.findViewById(R.id.local_player).scrollTo(0, 5000);
                assertTrue(activity.findViewById(R.id.local_player).getScrollY() > 0);
                activity.openSource(fixture(), false);
            });
            phase.set("chapters-replacement-ready");
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "replacement in short window");
            phase.set("chapters-replacement-at-picture");
            scenario.onActivity(activity -> assertEquals("New media starts at the picture", 0,
                    activity.findViewById(R.id.local_player).getScrollY()));
        } catch (AssertionError | RuntimeException failure) {
            throw new PhoneUiStageFailure(phase.get(), failure);
        }
    }

    @Test public void windowedLandscapeFitsViewportWithFullscreenControlsAndScrollableDetails() throws Exception {
        String fixtureDetails = "Controlled playback details";
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Player[] player = {null};
            scenario.onActivity(activity -> activity.openSource(fixture(), false));
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "windowed rotation ready");
            scenario.onActivity(activity -> {
                player[0] = stage(activity).getPlayer();
                activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            });
            awaitWindowedLandscape(scenario);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                View overlay = activity.findViewById(R.id.player_overlay);
                View viewport = activity.findViewById(R.id.local_player);
                Rect bounds = new Rect(), picture = new Rect(), seek = new Rect();
                assertTrue(viewport.getGlobalVisibleRect(bounds));
                Rect stageBounds = new Rect();
                assertTrue(stage(activity).getGlobalVisibleRect(stageBounds));
                assertEquals("The black stage fills the app viewport", bounds, stageBounds);
                assertEquals(bounds.height(), stage(activity).getHeight());
                assertEquals(android.graphics.Color.BLACK,
                        ((android.graphics.drawable.ColorDrawable) stage(activity).getBackground()).getColor());
                assertTrue(stage(activity).findViewById(androidx.media3.ui.R.id.exo_content_frame).getGlobalVisibleRect(picture));
                // Media3's disabled built-in controller also uses exo_progress.
                View slider = overlay.findViewWithTag("playerSeek");
                assertTrue("Windowed seek bounds: overlay=" + bounds + ", picture=" + picture
                        + ", dock=" + ((View) slider.getParent()).getTop() + ", seek=" + slider.getTop()
                        + ", height=" + slider.getHeight() + ", visibility=" + slider.getVisibility(), slider.getGlobalVisibleRect(seek));
                assertTrue(picture.width() < bounds.width());
                assertEquals(bounds.centerX(), picture.centerX(), 1);
                assertEquals(bounds.height(), picture.height(), 1);
                var size = player[0].getVideoSize();
                assertEquals(size.width * size.pixelWidthHeightRatio / size.height,
                        (float) picture.width() / picture.height(), .02f);
                verifyActionRow(activity);
                Rect play = new Rect(), volume = new Rect();
                assertTrue(control(root, "playerDockPlay").getGlobalVisibleRect(play));
                assertTrue(control(root, "playerVolume").getGlobalVisibleRect(volume));
                assertTrue(play.left < volume.left && play.top == volume.top && seek.bottom <= play.top);
                assertSame(player[0], stage(activity).getPlayer());
                assertTrue(androidx.core.view.ViewCompat.getRootWindowInsets(root)
                        .isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()));
                TextView details = activity.findViewById(R.id.status);
                details.setText(fixtureDetails);
                assertTrue("Details start below the viewport", viewport.canScrollVertically(1));
                assertFalse(details.getGlobalVisibleRect(new Rect()));
            });
            swipeUpInPlayer(scenario);
            awaitWindow(InstrumentationRegistry.getInstrumentation().getUiAutomation(), fixtureDetails);
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.local_player).getScrollY() > 0);
                assertSame(player[0], stage(activity).getPlayer());
                activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            });
            awaitOrientation(scenario, Configuration.ORIENTATION_PORTRAIT);
        }
    }

    @Test public void windowedLandscapeShortViewportKeepsTheFullscreenButtonReachable() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.openSource(fixture(), false);
                activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            });
            awaitWindowedLandscape(scenario);
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "short landscape fixture");
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertTrue(control(root, "playerAction:fullscreen").requestFocus());
                View host = activity.findViewById(R.id.screen_host);
                var size = (android.widget.LinearLayout.LayoutParams) host.getLayoutParams();
                size.width = PhoneTheme.dp(host, 176);
                size.height = PhoneTheme.dp(host, 150);
                size.weight = 0;
                host.setLayoutParams(size);
            });
            awaitDraw(scenario, activity -> laidOut(activity.findViewById(R.id.screen_host))
                    && laidOut(activity.findViewById(R.id.player_overlay)), "compact landscape layout");
            scenario.onActivity(activity -> {
                View button = control(activity.findViewById(R.id.root), "playerAction:fullscreen");
                assertTrue("Reflow keeps keyboard focus on Fullscreen", button.hasFocus());
                Rect bounds = new Rect();
                assertTrue("Focused Fullscreen scrolls into view", button.getGlobalVisibleRect(bounds));
                assertEquals(PhoneTheme.dp(button, 48), bounds.width());
                assertEquals(PhoneTheme.dp(button, 48), bounds.height());
            });
        }
    }

    @Test public void fullscreenExitsKeepPlaybackAndWindowedCloseReleasesIt() {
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
                attached[0].seekTo(8000);
            });
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY
                    && Math.abs(player.getCurrentPosition() - 8000) < 250, "seek before fullscreen");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertTrue(control(root, "playerAction:fullscreen").performClick());
                assertFalse(root.findViewWithTag("nowPlayingTitle").isShown());
            });
            awaitFullscreenLandscape(scenario);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                verifyActionRow(activity);
                Rect playback = new Rect(), menu = new Rect(), volume = new Rect();
                assertTrue(control(root, "playerDockPlay").getGlobalVisibleRect(playback));
                assertTrue(control(root, "playerVolume").getGlobalVisibleRect(volume));
                assertTrue(control(root, "playbackProgress").getGlobalVisibleRect(menu));
                assertFalse("Fullscreen must not offer Close video", control(root, "closePlayer").isShown());
                assertTrue(playback.left < volume.left && playback.top == volume.top);
                assertTrue(menu.top < playback.top);
                assertSame(original[0], activity);
                assertSame(attached[0], stage(activity).getPlayer());
            });
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            instrumentation.waitForIdleSync();
            Rect speed = new Rect();
            scenario.onActivity(activity -> {
                View button = control(activity.findViewById(R.id.root), "playerAction:speed");
                assertFalse("D-pad leaves touch mode", button.isInTouchMode());
                assertTrue("Fullscreen speed accepts focus", button.requestFocus());
                assertTrue(button.getGlobalVisibleRect(speed));
            });
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            var menu = awaitWindow(instrumentation.getUiAutomation(), "1×");
            Rect option = new Rect();
            menu.findAccessibilityNodeInfosByText("1×").get(0).getBoundsInScreen(option);
            assertTrue("Fullscreen speed choices open above their button", option.bottom <= speed.top);
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE);
            awaitPlayerWindowFocus(scenario);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertTrue("Closing the flyout restores keyboard focus", control(root, "playerAction:speed").hasFocus());
                assertSame(attached[0], stage(activity).getPlayer());
                assertTrue(control(root, "playerAction:fullscreen").performClick());
                assertFalse(root.findViewWithTag("nowPlayingTitle").isShown());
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
            awaitFullscreenLandscape(scenario);
            scenario.onActivity(activity -> control(activity.findViewById(R.id.root), "playerDockPlay").performClick());
            await(scenario, player -> player == attached[0] && player.isPlaying() && player.getCurrentPosition() > 8300,
                    "dock play resumes same fullscreen player");
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            awaitOrientation(scenario, Configuration.ORIENTATION_PORTRAIT);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                assertSame("Android Back exits fullscreen without closing playback", attached[0], stage(activity).getPlayer());
                assertTrue(control(root, "closePlayer").isShown());
                assertTrue(control(root, "closePlayer").performClick());
                assertNull(stage(activity).getPlayer());
                assertTrue(root.findViewWithTag("tab:Home").isShown());
            });
        }
    }

    @Test public void fullscreenPictureTapsPauseAndResume() {
        verifyDockedPictureTaps(true);
    }

    @Test public void windowedLandscapePictureTapsPauseAndResume() {
        verifyDockedPictureTaps(false);
    }

    private void verifyDockedPictureTaps(boolean fullscreen) {
        String phase = "fullscreen-fixture-ready";
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), false));
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "docked touch fixture ready");
            phase = "fullscreen-enter";
            Player[] attached = {null};
            scenario.onActivity(activity -> {
                attached[0] = stage(activity).getPlayer();
                if (fullscreen) control(activity.findViewById(R.id.root), "playerAction:fullscreen").performClick();
                else activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            });
            phase = "fullscreen-picture-resume";
            tapDockedPicture(scenario, fullscreen);
            await(scenario, p -> p == attached[0] && p.isPlaying() && p.getCurrentPosition() > 300,
                    "tap on paused docked picture resumes playback");
            phase = "fullscreen-picture-pause";
            tapDockedPicture(scenario, fullscreen);
            await(scenario, p -> p == attached[0] && !p.getPlayWhenReady(), "tap on playing docked picture pauses playback");
            phase = "fullscreen-paused-controls";
            awaitDraw(scenario, activity -> laidOut(activity.findViewById(R.id.player_overlay)), "paused dock layout");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                Rect picture = new Rect(), back = new Rect(), play = new Rect(), forward = new Rect();
                assertTrue(stage(activity).getGlobalVisibleRect(picture));
                View centerPlay = control(root, "playerPlay");
                assertTrue("Pausing reveals Back 5 seconds", control(root, "playerRewind").getGlobalVisibleRect(back));
                assertTrue("Pausing reveals Forward 15 seconds", control(root, "playerForward").getGlobalVisibleRect(forward));
                assertTrue(centerPlay.getGlobalVisibleRect(play));
                assertEquals(activity.getText(R.string.nav_play), centerPlay.getContentDescription());
                assertEquals(picture.centerX(), play.centerX(), 1);
                assertTrue(back.right <= play.left && play.right <= forward.left);
                assertEquals(play.centerY(), back.centerY(), 1);
                assertEquals(play.centerY(), forward.centerY(), 1);
                assertTrue("Pausing reveals the dock", control(root, "playerDockPlay").isShown());
                assertEquals(!fullscreen, control(root, "closePlayer").isShown());
                attached[0].seekTo(7000);
            });
            phase = "fullscreen-seek-before-skips";
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY
                    && Math.abs(p.getCurrentPosition() - 7000) < 250, "paused before skip controls");
            phase = "fullscreen-rewind";
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerRewind"), .5f, .5f);
            await(scenario, p -> p == attached[0] && !p.getPlayWhenReady()
                    && Math.abs(p.getCurrentPosition() - 2000) < 250, "Back 5 seconds keeps playback paused");
            phase = "fullscreen-forward";
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerForward"), .5f, .5f);
            await(scenario, p -> p == attached[0] && !p.getPlayWhenReady()
                    && Math.abs(p.getCurrentPosition() - 17000) < 250, "Forward 15 seconds keeps playback paused");
            phase = "fullscreen-short-picture";
            scenario.onActivity(activity -> {
                View host = activity.findViewById(R.id.screen_host);
                var size = (android.widget.LinearLayout.LayoutParams) host.getLayoutParams();
                size.width = PhoneTheme.dp(host, 176);
                size.height = PhoneTheme.dp(host, 140);
                size.weight = 0;
                host.setLayoutParams(size);
            });
            awaitDraw(scenario, activity -> {
                View picture = stage(activity);
                return laidOut(picture) && picture.getWidth() == PhoneTheme.dp(picture, 176)
                        && picture.getHeight() == PhoneTheme.dp(picture, 140);
            }, "compact picture layout");
            scenario.onActivity(activity -> {
                View picture = stage(activity);
                assertEquals(PhoneTheme.dp(picture, 176), picture.getWidth());
                assertEquals(PhoneTheme.dp(picture, 140), picture.getHeight());
            });
            phase = "fullscreen-short-rewind";
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerRewind"), .5f, .5f);
            await(scenario, p -> !p.getPlayWhenReady() && Math.abs(p.getCurrentPosition() - 12000) < 250,
                    "short landscape keeps Back reachable");
            phase = "fullscreen-short-seek";
            scenario.onActivity(activity -> attached[0].seekTo(2000));
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY
                    && Math.abs(p.getCurrentPosition() - 2000) < 250, "short landscape ready for Forward");
            phase = "fullscreen-short-forward";
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerForward"), .5f, .5f);
            await(scenario, p -> !p.getPlayWhenReady() && Math.abs(p.getCurrentPosition() - 17000) < 250,
                    "short landscape keeps Forward reachable");
            phase = "fullscreen-center-play";
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerPlay"), .5f, .5f);
            await(scenario, p -> p == attached[0] && p.isPlaying() && p.getCurrentPosition() > 17200,
                    "center Play resumes the same video");
        } catch (AssertionError | RuntimeException failure) {
            if (!fullscreen) throw failure;
            throw new PhoneUiStageFailure(phase, failure);
        }
    }

    @Test public void hamburgerShowsMeasuredStartupAndSpeedSelectionChangesTheNativePlayer() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 500, "reported startup");
            Rect launcher = new Rect(), picture = new Rect();
            scenario.onActivity(activity -> {
                assertTrue(control(activity.findViewById(R.id.root), "playbackProgress").getGlobalVisibleRect(launcher));
                assertTrue(stage(activity).getGlobalVisibleRect(picture));
            });
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playbackProgress"), .5f, .5f);
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            instrumentation.waitForIdleSync();
            var ui = instrumentation.getUiAutomation();
            var progress = awaitWindow(ui, "Milestones from attempt start");
            Rect heading = new Rect(), total = new Rect();
            progress.findAccessibilityNodeInfosByText("Playback progress").get(0).getBoundsInScreen(heading);
            progress.findAccessibilityNodeInfosByText("to start").get(0).getBoundsInScreen(total);
            heading.union(total);
            assertTrue("Progress opens next to the hamburger, not at the bottom of the screen", heading.top >= launcher.bottom
                    && heading.top < picture.bottom && heading.left < launcher.right && heading.right > launcher.left);
            assertFalse(progress.findAccessibilityNodeInfosByText("Player ready").isEmpty());
            assertTrue("A local file never contacts YouTube", progress.findAccessibilityNodeInfosByText("Find video streams").isEmpty());
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            instrumentation.waitForIdleSync();
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:speed"), .5f, .5f);
            var menu = awaitWindow(ui, "1.5×");
            var choices = menu.findAccessibilityNodeInfosByText("1.5×");
            assertEquals(1, choices.size());
            assertTrue(choices.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK));
            await(scenario, player -> player.getPlaybackParameters().speed == 1.5f, "speed choice reaches player");
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:speed"), .5f, .5f);
            assertTrue(awaitWindow(ui, "1.5×").findAccessibilityNodeInfosByText("1.5×").get(0).isChecked());
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:quality"), .5f, .5f);
            var quality = awaitWindow(ui, "Auto");
            assertTrue(quality.findAccessibilityNodeInfosByText("Auto").get(0).isChecked());
            var resolution = quality.findAccessibilityNodeInfosByText("p").stream()
                    .filter(node -> node.isCheckable() && !node.isChecked()).findFirst().orElseThrow();
            assertTrue(resolution.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            await(scenario, player -> player.getTrackSelectionParameters().overrides.values().stream()
                    .anyMatch(override -> override.getType() == C.TRACK_TYPE_VIDEO), "quality choice reaches player");
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:captions"), .5f, .5f);
            awaitWindow(ui, activityString(R.string.player_no_captions));
            tapView(scenario, PlaybackTest::stage, .05f, .15f);
            var playerWindow = awaitWindow(ui, activityString(R.string.player_share));
            assertTrue(playerWindow.findAccessibilityNodeInfosByText(activityString(R.string.player_no_captions)).isEmpty());
            scenario.onActivity(activity -> assertNotNull(stage(activity).getPlayer()));
        }
    }

    @Test public void publicDashQualityMenuCanLockEachResolutionAndReturnToAdaptive() throws Exception {
        var rewrittenIndexes = new java.util.concurrent.atomic.AtomicInteger();
        var source = OnlineMediaTest.adaptiveFixture(rewrittenIndexes);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(source, true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 500, "public DASH started");
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:quality"), .5f, .5f);
            var menu = awaitWindow(ui, "Auto");
            assertTrue(menu.findAccessibilityNodeInfosByText("Auto").get(0).isChecked());
            assertEquals(1, menu.findAccessibilityNodeInfosByText("180p").size());
            clickFlyoutChoice(menu, "90p");
            await(scenario, player -> player.isPlaying() && player.getVideoSize().height == 90
                    && selectedVideoHeights(player).equals(List.of(90))
                    && player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO), "rendering locked 90p with audio");
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:quality"), .5f, .5f);
            menu = awaitWindow(ui, "180p");
            assertTrue(menu.findAccessibilityNodeInfosByText("90p").get(0).isChecked());
            clickFlyoutChoice(menu, "180p");
            await(scenario, player -> player.isPlaying() && player.getVideoSize().height == 180
                    && selectedVideoHeights(player).equals(List.of(180))
                    && player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_AUDIO), "rendering locked 180p with audio");
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:quality"), .5f, .5f);
            clickFlyoutChoice(awaitWindow(ui, "Auto"), "Auto");
            await(scenario, player -> player.isPlaying() && player.getTrackSelectionParameters().overrides.values().stream()
                    .noneMatch(override -> override.getType() == C.TRACK_TYPE_VIDEO)
                    && selectedVideoHeights(player).equals(List.of(90, 180)),
                    "adaptive video group restored");
            assertEquals("Playback must use the admitted indexes, not re-read them from the CDN", 0, rewrittenIndexes.get());
        }
    }

    private static List<Integer> selectedVideoHeights(Player player) {
        var heights = new java.util.ArrayList<Integer>();
        for (var group : player.getCurrentTracks().getGroups()) {
            if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < group.length; i++) {
                if (group.isTrackSelected(i)) heights.add(group.getTrackFormat(i).height);
            }
        }
        heights.sort(Integer::compareTo);
        return heights;
    }

    @Test public void playerReadyDetailsCopyWhileCollapsedAndShowRealDecoderAndBufferingTimes() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), false));
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY, "paused startup ready");
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            var ui = instrumentation.getUiAutomation();
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playbackProgress"), .5f, .5f);
            var progress = awaitWindow(ui, "Player ready");
            var ready = progress.findAccessibilityNodeInfosByText("Player ready").get(0);
            assertTrue("Player ready must be a disclosure", ready.isCheckable());
            assertFalse(ready.isChecked());
            assertTrue(progress.findAccessibilityNodeInfosByText("Initial buffering").isEmpty());
            assertTrue(progress.findAccessibilityNodeInfosByText("Includes the YouTube video ID").isEmpty());
            assertTrue(progress.findAccessibilityNodeInfosByText("Copy startup summary").get(0)
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK));
            scenario.onActivity(activity -> {
                var clipboard = activity.getSystemService(android.content.ClipboardManager.class);
                var clip = clipboard.getPrimaryClip();
                assertNotNull(clip);
                assertTrue(clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
                String summary = clip.getItemAt(0).getText().toString();
                for (String metric : new String[]{"Initial buffering", "Video decoder init", "Audio decoder init"}) {
                    assertTrue(metric, summary.matches("(?s).*" + metric + ": [0-9]+\\.[0-9]{2} s.*"));
                }
                assertFalse(summary.contains("range"));
                assertFalse(summary.contains("asset:"));
                assertFalse(summary.contains("YouTube video ID:"));
                assertFalse(summary.contains("Playback attempt:"));
                assertFalse(summary.contains("Previous attempt startup:"));
                assertFalse(summary.contains("CPU load"));
            });
            assertTrue(ready.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            assertFalse(awaitWindow(ui, "Initial buffering").findAccessibilityNodeInfosByText("Video decoder init").isEmpty());
        }
    }

    @Test public void playerEndingBeforeReadyFreezesStartupAsUnconfirmed() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            var publishEmpty = new AtomicReference<Runnable>();
            // The source has no initial timeline, then resolves to zero periods during preparation.
            scenario.onActivity(activity -> activity.openSource(new BaseMediaSource() {
                @Override public MediaItem getMediaItem() { return MediaItem.EMPTY; }
                @Override protected void prepareSourceInternal(TransferListener listener) {
                    var playback = new android.os.Handler(android.os.Looper.myLooper());
                    publishEmpty.set(() -> playback.post(() -> refreshSourceInfo(Timeline.EMPTY)));
                }
                @Override public void maybeThrowSourceInfoRefreshError() {}
                @Override public MediaPeriod createPeriod(MediaPeriodId id, Allocator allocator, long position) {
                    throw new AssertionError("An empty timeline has no media periods");
                }
                @Override public void releasePeriod(MediaPeriod period) {}
                @Override protected void releaseSourceInternal() {}
            }, false));
            await(scenario, player -> publishEmpty.get() != null && player.getPlaybackState() == Player.STATE_BUFFERING,
                    "empty source entered buffering before its timeline was published");
            publishEmpty.get().run();
            await(scenario, player -> player.getPlaybackState() == Player.STATE_ENDED, "empty source ended without error");
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            // This checks startup timing, not touch routing. Open the real popup through its
            // launcher without depending on a screen-coordinate tap during a window transition.
            scenario.onActivity(activity -> {
                View launcher = control(activity.findViewById(R.id.root), "playbackProgress");
                assertTrue("Progress launcher stays visible after Ended", launcher.getGlobalVisibleRect(new Rect()));
                assertTrue("Progress launcher has an action", launcher.performClick());
            });
            awaitWindow(ui, "Startup unconfirmed");
            var first = copyStartupSummary(scenario, ui);
            assertTrue("Must observe initial buffering:\n" + first, first.matches("(?s).*Initial buffering: [0-9]+\\.[0-9]{2} s.*"));
            SystemClock.sleep(250);
            assertEquals("Startup and buffering clocks must stop at Ended", first, copyStartupSummary(scenario, ui));
            assertTrue(first.contains("Startup: Startup unconfirmed"));
            assertTrue(first.contains("Player ready: Not measured"));
            assertTrue(first.matches("(?s).*Initial buffering: [0-9]+\\.[0-9]{2} s \\(Interrupted\\).*"));
            await(scenario, player -> player.getPlaybackState() == Player.STATE_ENDED, "progress does not change playback");
        }
    }

    private static String copyStartupSummary(ActivityScenario<MainActivity> scenario, android.app.UiAutomation ui) {
        String action = activityString(R.string.playback_progress_copy);
        var window = awaitWindow(ui, action);
        scenario.onActivity(activity -> activity.getSystemService(android.content.ClipboardManager.class)
                .setPrimaryClip(android.content.ClipData.newPlainText("Pending fixture copy", "")));
        clickFlyoutChoice(window, action);
        var text = new AtomicReference<String>();
        scenario.onActivity(activity -> {
            var clip = activity.getSystemService(android.content.ClipboardManager.class).getPrimaryClip();
            assertNotNull(clip);
            assertEquals("Each click must replace the clipboard contents", activityString(R.string.playback_progress_summary_title),
                    clip.getDescription().getLabel().toString());
            text.set(clip.getItemAt(0).getText().toString());
        });
        return text.get();
    }

    private static String activityString(int resource) {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getString(resource);
    }

    @Test public void progressFooterCanBeReachedInAWindowShorterThanItsHeaderAndFooter() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View anchor = new View(activity) {
                    @Override public void getWindowVisibleDisplayFrame(Rect frame) {
                        super.getWindowVisibleDisplayFrame(frame);
                        int[] location = new int[2];
                        getLocationOnScreen(location);
                        frame.top = location[1];
                        frame.bottom = frame.top + PhoneTheme.dp(this, 132);
                    }
                };
                var frame = new android.widget.FrameLayout.LayoutParams(48, PhoneTheme.dp(anchor, 24));
                activity.addContentView(anchor, frame);
                anchor.post(() -> {
                    var flyout = new PlayerFlyout(anchor, new PhoneTheme(activity).current(),
                            R.string.playback_progress_title, 328, true);
                    flyout.header.addView(new View(activity), new android.widget.LinearLayout.LayoutParams(-1, PhoneTheme.dp(anchor, 75)));
                    flyout.body.addView(new View(activity), new android.widget.LinearLayout.LayoutParams(-1, PhoneTheme.dp(anchor, 90)));
                    var copy = new android.widget.Button(activity);
                    copy.setText(R.string.playback_progress_copy);
                    flyout.footer.addView(copy);
                    assertTrue(flyout.open(false, () -> {}));
                });
            });
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            var window = awaitWindow(instrumentation.getUiAutomation(), "Playback progress");
            var scroller = window.findAccessibilityNodeInfosByText("Playback progress").get(0).getParent();
            while (scroller != null && !scroller.isScrollable()) scroller = scroller.getParent();
            assertNotNull("Short popup must scroll the header, checklist and footer together", scroller);
            boolean reached = false;
            for (int i = 0; i < 4; i++) {
                var actions = instrumentation.getUiAutomation().getRootInActiveWindow()
                        .findAccessibilityNodeInfosByText("Copy startup summary");
                if (!actions.isEmpty() && actions.get(0).isVisibleToUser()) {
                    reached = true;
                    break;
                }
                if (!scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break;
                SystemClock.sleep(300);
            }
            assertTrue("Copy must be reachable by scrolling the short popup", reached);
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE);
        }
    }

    @Test public void playbackErrorDismissesChoiceFlyoutButKeepsProgressAvailable() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), false));
            await(scenario, player -> player.getPlaybackState() == Player.STATE_READY, "before fixture failure");
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playerAction:speed"), .5f, .5f);
            awaitWindow(ui, "1.5×");
            scenario.onActivity(activity -> {
                var player = (androidx.media3.exoplayer.ExoPlayer) stage(activity).getPlayer();
                var context = InstrumentationRegistry.getInstrumentation().getContext();
                player.setMediaSource(new DashMediaSource.Factory(() -> new AssetDataSource(context))
                        .setLoadErrorHandlingPolicy(new androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(0))
                        .createMediaSource(MediaItem.fromUri("asset:///missing-playback-fixture.mpd")));
                player.prepare();
            });
            var window = awaitWindow(ui, activityString(R.string.playback_error));
            assertTrue(window.findAccessibilityNodeInfosByText("1.5×").isEmpty());
            tapView(scenario, activity -> control(activity.findViewById(R.id.root), "playbackProgress"), .5f, .5f);
            awaitWindow(ui, "Playback progress");
        }
    }

    @Test public void captionsCanBeRestoredFromTheReopenedFlyout() {
        String captionLabel = "Fixture subtitles";
        var format = new Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLabel(captionLabel).build();
        var group = new TrackGroup("captions", format);
        var parameters = new AtomicReference<>(TrackSelectionParameters.DEFAULT);
        Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPlaybackParameters" -> PlaybackParameters.DEFAULT;
                    case "getTrackSelectionParameters" -> parameters.get();
                    case "getCurrentTracks" -> new Tracks(List.of(new Tracks.Group(new TrackGroup("captions", format),
                            false, new int[]{C.FORMAT_HANDLED},
                            new boolean[]{!parameters.get().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)})));
                    default -> throw new AssertionError("Unexpected player call: " + method.getName());
                });
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var offLabel = instrumentation.getTargetContext().getString(R.string.player_captions_off);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            PlayerFlyout[] popup = {null};

            scenario.onActivity(activity -> {
                activity.openSource(fixture(), false);
                assertTrue(player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_TEXT));
            });
            await(scenario, p -> p.getPlaybackState() == Player.STATE_READY, "captions launcher ready");
            ActivityScenario.ActivityAction<MainActivity> openCaptions = activity -> {
                View anchor = control(activity.findViewById(R.id.root), "playerAction:captions");
                popup[0] = PlayerOptions.menu(PlayerOverlay.Action.CAPTIONS, anchor,
                        new PhoneTheme(activity).current(), player, rate -> fail("Unexpected speed change"), parameters::set);
                assertTrue(popup[0].open(false, () -> {}));
            };
            scenario.onActivity(openCaptions);
            try {
                var ui = instrumentation.getUiAutomation();
                clickFlyoutChoice(awaitWindow(ui, offLabel), offLabel);
                instrumentation.waitForIdleSync();
                assertFalse("Off must deselect the current caption snapshot",
                        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_TEXT));

                scenario.onActivity(openCaptions);
                assertTrue(awaitWindow(ui, offLabel).findAccessibilityNodeInfosByText(offLabel).get(0).isChecked());
                clickFlyoutChoice(awaitWindow(ui, captionLabel), captionLabel);
                instrumentation.waitForIdleSync();
                assertTrue("The reopened flyout must re-enable captions",
                        player.getCurrentTracks().isTypeSelected(C.TRACK_TYPE_TEXT));
                var override = parameters.get().overrides.get(group);
                assertNotNull(override);
                assertEquals(List.of(0), override.trackIndices);
            } finally {
                scenario.onActivity(activity -> popup[0].dismiss());
            }
        }
    }

    static void clickFlyoutChoice(AccessibilityNodeInfo window, String label) {
        for (var node : window.findAccessibilityNodeInfosByText(label)) {
            if ((node.getText() != null && label.contentEquals(node.getText()))
                    || (node.getContentDescription() != null && label.contentEquals(node.getContentDescription()))) {
                if (!node.isClickable()) continue;
                assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                return;
            }
        }
        fail("Missing clickable flyout choice: " + label);
    }

    static AccessibilityNodeInfo awaitWindow(android.app.UiAutomation ui, String text) {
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

    static void tapView(ActivityScenario<MainActivity> scenario, java.util.function.Function<MainActivity, View> find,
                                float horizontal, float vertical) {
        injectTap(scenario, find, horizontal, vertical);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    static void injectTap(ActivityScenario<MainActivity> scenario, java.util.function.Function<MainActivity, View> find,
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
    }

    private static void tapDockedPicture(ActivityScenario<MainActivity> scenario, boolean fullscreen) {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        int[] point = new int[2];
        var actions = new java.util.ArrayList<Integer>();
        awaitLandscapePresenter(scenario, fullscreen);
        scenario.onActivity(activity -> {
            View picture = stage(activity);
            int x = Math.round(picture.getWidth() * .5f);
            int y = Math.round(picture.getHeight() * .22f);
            Rect visible = new Rect();
            assertTrue("The docked picture contains the intended screen touch",
                    picture.getLocalVisibleRect(visible) && visible.contains(x, y));
            picture.getLocationOnScreen(point);
            point[0] += x;
            point[1] += y;
            picture.setOnTouchListener((view, event) -> {
                actions.add(event.getActionMasked());
                return false;
            });
        });
        try {
            var ui = instrumentation.getUiAutomation();
            if (android.os.Build.VERSION.SDK_INT == 29) awaitAndroid10TouchTarget(ui, point[0], point[1]);
            long down = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point[0], point[1], 0);
                event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                try {
                    assertTrue("Android accepts docked picture " + MotionEvent.actionToString(action)
                                    + " at " + point[0] + "," + point[1],
                            ui.injectInputEvent(event, true));
                }
                finally { event.recycle(); }
            }
            scenario.onActivity(activity -> assertEquals("The laid-out PlayerView receives one complete, uncanceled touch",
                    List.of(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), actions));
        } finally {
            scenario.onActivity(activity -> stage(activity).setOnTouchListener(null));
        }
    }

    private static final java.util.regex.Pattern INPUT_REGION =
            java.util.regex.Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

    private static void awaitAndroid10TouchTarget(android.app.UiAutomation ui, int x, int y) {
        // On API 29 the post-rotation animation can outlive a focused, rendered landscape frame
        // and its first input snapshot. Injection synchronizes another window transaction, so
        // require both the rotation animation to retire and the native touch region to be ready.
        long deadline = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(10);
        do {
            try {
                if (!android10RotationFinished(ui)) continue;
                if (android10InputContains(ui, x, y)) return;
            } catch (java.io.IOException failure) {
                throw new AssertionError("Could not read the Android 10 rotation/input state", failure);
            }
        } while (SystemClock.uptimeMillis() < deadline);
        fail("The focused landscape player did not become touchable at " + x + "," + y);
    }

    private static boolean android10RotationFinished(android.app.UiAutomation ui) throws java.io.IOException {
        try (var reader = readCommand(ui, "dumpsys -t 2 window -a")) {
            boolean animationFinished = false;
            for (String line; (line = reader.readLine()) != null; ) {
                String trimmed = line.trim();
                if (trimmed.equals("no ScreenRotationAnimation")) animationFinished = true;
                if (trimmed.startsWith("mDisplayFrozen=")) return animationFinished && trimmed.startsWith("mDisplayFrozen=false ");
            }
            return false;
        }
    }

    private static boolean android10InputContains(android.app.UiAutomation ui, int x, int y) throws java.io.IOException {
        try (var reader = readCommand(ui, "dumpsys -t 2 input")) {
            boolean enabled = false, unfrozen = false;
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.equals("  DispatchEnabled: true")) enabled = true;
                if (line.equals("  DispatchFrozen: false")) unfrozen = true;
                if (!enabled || !unfrozen || !line.contains("com.everyonesoftware.yourtube/" + MainActivity.class.getName())
                        || !line.contains("displayId=0,") || !line.contains("paused=false,")
                        || !line.contains("hasFocus=true,") || !line.contains("visible=true,")) continue;
                int flagsStart = line.indexOf("flags=0x");
                int frameStart = line.indexOf("frame=");
                int regionStart = line.indexOf("touchableRegion=");
                if (flagsStart < 0 || frameStart < 0 || regionStart < 0) continue;
                long flags = Long.parseLong(line.substring(flagsStart + "flags=0x".length(), line.indexOf(',', flagsStart)), 16);
                if ((flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                var frame = INPUT_REGION.matcher(line.substring(frameStart + "frame=".length()));
                if (!frame.lookingAt()) continue;
                Rect frameBounds = inputRect(frame);
                if (frameBounds.width() <= frameBounds.height()) continue;
                var rectangles = INPUT_REGION.matcher(line.substring(regionStart).split(", inputFeatures=", 2)[0]);
                while (rectangles.find()) {
                    if (inputRect(rectangles).contains(x, y)) return true;
                }
            }
            return false;
        }
    }

    private static java.io.BufferedReader readCommand(android.app.UiAutomation ui, String command) {
        // Android 10 executes this directly, not through a shell that interprets pipelines.
        return new java.io.BufferedReader(new java.io.InputStreamReader(
                new android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)),
                java.nio.charset.StandardCharsets.UTF_8));
    }

    private static Rect inputRect(java.util.regex.Matcher match) {
        return new Rect(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)),
                Integer.parseInt(match.group(3)), Integer.parseInt(match.group(4)));
    }

    private static View control(View root, String tag) {
        View control = root.findViewWithTag(tag);
        assertNotNull("Missing touch overlay control: " + tag, control);
        return control;
    }

    static void swipeUpInPlayer(ActivityScenario<MainActivity> scenario) {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        int[] position = new int[2], size = new int[2];
        int[] initialOffset = new int[1];
        scenario.onActivity(activity -> {
            View viewport = activity.findViewById(R.id.local_player);
            View picture = stage(activity);
            picture.getLocationOnScreen(position);
            size[0] = picture.getWidth();
            size[1] = picture.getHeight();
            initialOffset[0] = viewport.getScrollY();
            assertTrue("The page has details to scroll to", viewport.canScrollVertically(1));
        });
        // Supply a slow gesture to the velocity tracker without sleeping between injections.
        long down = SystemClock.uptimeMillis() - 550;
        float x = position[0] + size[0] / 2f;
        for (int step = 0; step <= 10; step++) {
            int action = step == 0 ? MotionEvent.ACTION_DOWN : step == 10 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            float y = position[1] + size[1] * (.65f - .03f * step);
            MotionEvent event = MotionEvent.obtain(down, down + 55L * step, action, x, y, 0);
            try { instrumentation.sendPointerSync(event); }
            finally { event.recycle(); }
        }
        awaitDraw(scenario, activity -> activity.findViewById(R.id.local_player).getScrollY() > initialOffset[0],
                "outer player scroll after swiping the video");
    }

    static void awaitOrientation(ActivityScenario<MainActivity> scenario, int orientation) {
        awaitDraw(scenario, activity -> matchesOrientation(activity, orientation), "orientation " + orientation);
    }

    static void awaitPlayerWindowFocus(ActivityScenario<MainActivity> scenario) {
        awaitDraw(scenario, activity -> true, "player window focus");
    }

    static void awaitWindowedLandscape(ActivityScenario<MainActivity> scenario) {
        awaitLandscapePresenter(scenario, false);
    }

    private static void awaitFullscreenLandscape(ActivityScenario<MainActivity> scenario) {
        awaitLandscapePresenter(scenario, true);
    }

    private static void awaitLandscapePresenter(ActivityScenario<MainActivity> scenario, boolean fullscreen) {
        awaitDraw(scenario, activity -> isLandscapePresenterReady(activity, fullscreen),
                fullscreen ? "fullscreen landscape layout and insets" : "windowed landscape layout and insets");
    }

    private static boolean isLandscapePresenterReady(MainActivity activity, boolean fullscreen) {
        if (!matchesOrientation(activity, Configuration.ORIENTATION_LANDSCAPE)) return false;
        View root = activity.findViewById(R.id.root);
        View viewport = activity.findViewById(R.id.local_player);
        View overlay = activity.findViewById(R.id.player_overlay);
        var insets = androidx.core.view.ViewCompat.getRootWindowInsets(root);
        // The viewport's layout callback can request a second overlay layout after rotation.
        return insets != null && insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.statusBars()) != fullscreen
                && laidOut(viewport) && laidOut(overlay) && laidOut(stage(activity))
                && stage(activity).getHeight() == viewport.getHeight();
    }

    private static boolean matchesOrientation(MainActivity activity, int orientation) {
        View root = activity.findViewById(R.id.root);
        Rect visible = new Rect();
        return activity.getResources().getConfiguration().orientation == orientation
                && root.getGlobalVisibleRect(visible)
                && visible.width() == root.getWidth() && visible.height() == root.getHeight()
                && (orientation == Configuration.ORIENTATION_LANDSCAPE ? visible.width() > visible.height()
                : visible.height() > visible.width());
    }

    private static boolean laidOut(View view) {
        return view.isShown() && view.isLaidOut() && !view.isLayoutRequested()
                && view.getWidth() > 0 && view.getHeight() > 0;
    }

    // Main-queue idleness is not a layout/window barrier: the next traversal can still be awaiting vsync.
    private static void awaitDraw(ActivityScenario<MainActivity> scenario, Predicate<MainActivity> ready, String stage) {
        CountDownLatch drawn = new CountDownLatch(1);
        var unregister = new AtomicReference<Runnable>();
        scenario.onActivity(activity -> {
            View root = activity.findViewById(R.id.root);
            ViewTreeObserver observer = root.getViewTreeObserver();
            ViewTreeObserver.OnWindowFocusChangeListener focus = focused -> {
                if (focused) root.invalidate();
            };
            ViewTreeObserver.OnPreDrawListener draw = () -> {
                if (activity.hasWindowFocus() && laidOut(root) && ready.test(activity)) drawn.countDown();
                return true;
            };
            unregister.set(() -> {
                if (observer.isAlive()) {
                    observer.removeOnPreDrawListener(draw);
                    observer.removeOnWindowFocusChangeListener(focus);
                }
            });
            observer.addOnPreDrawListener(draw);
            observer.addOnWindowFocusChangeListener(focus);
            root.invalidate();
        });
        try {
            assertTrue("No focused player frame for " + stage, drawn.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted awaiting " + stage, interrupted);
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(unregister.get());
        }
    }

    private static void verifyActionRow(MainActivity activity) {
        View root = activity.findViewById(R.id.root);
        View overlay = activity.findViewById(R.id.player_overlay);
        Rect bounds = new Rect();
        assertTrue(overlay.getGlobalVisibleRect(bounds));
        int lastX = -1, lastY = -1;
        for (String action : new String[]{"like", "save", "subscribe"})
            assertFalse(action + " is not available for local playback",
                    control(root, "playerAction:" + action).getGlobalVisibleRect(new Rect()));
        for (String action : new String[]{"download", "speed", "quality", "captions", "share", "fullscreen"}) {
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

    @Test public void nowPlayingClosesAndReleasesPlaybackBeforeReturningToHome() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 500, "start playback");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(R.id.root);
                View title = root.findViewWithTag("nowPlayingTitle");
                assertNotNull("Now playing title", title);
                assertFalse(title.isShown());
                assertFalse(containsLabel(root, "More to watch"));
                assertTrue(control(root, "closePlayer").performClick());
                assertFalse(stage(activity).isShown());
                assertNull(stage(activity).getPlayer());

                for (String tab : new String[]{"Home", "Subscriptions", "History"}) {
                    assertTrue("Missing bottom tab: " + tab, root.findViewWithTag("tab:" + tab).isShown());
                }
                assertNull(root.findViewWithTag("tab:You"));
                View history = root.findViewWithTag("tab:History");
                assertTrue(history.isShown());
                assertTrue(root.findViewWithTag("tab:Home").isSelected());
            });
        }
    }

    @Test public void themedPlayerUsesTheSelectedPaletteWithoutAnAppSettingsShortcut() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                chooseTheme(activity, "ember-yam");
                activity.getOnBackPressedDispatcher().onBackPressed();
                activity.openSource(fixture(), true);
            });
            await(scenario, player -> player.isPlaying() && player.getCurrentPosition() > 700, "themed playback");
            scenario.onActivity(activity -> {
                assertEquals(0xff251e25, background(activity));
                assertFalse(activity.findViewById(R.id.settings_button).isShown());
                assertTrue(control(activity.findViewById(R.id.root), "closePlayer").performClick());
                chooseTheme(activity, "root-cellar");
                assertEquals(0xff22291f, background(activity));
            });
        }
    }

    @Test public void endedVideoOffersReplayInThePlayer() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openSource(fixture(), true));
            await(scenario, player -> player.isPlaying() && player.getDuration() > 1000, "before seeking to end");
            scenario.onActivity(activity -> {
                Player player = stage(activity).getPlayer();
                player.seekTo(player.getDuration() - 50);
            });
            await(scenario, player -> player.getPlaybackState() == Player.STATE_ENDED, "playback ends");
            scenario.onActivity(activity -> {
                assertTrue(stage(activity).isShown());
                assertTrue(stage(activity).performClick());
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
