package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.Switch;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class SponsorBlockPlaybackTest {
    private static final String ID = "dQw4w9WgXcQ";
    private static final String TITLE = "Sponsor fixture";
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final YouTubeLoginStore store = new YouTubeLoginStore(context);
    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicReference<String> categories = new AtomicReference<>();

    @Before public void setup() throws Exception {
        context.getSharedPreferences("sponsor_block", 0).edit().clear().commit();
        store.clear();
        MainActivity.resolverForTest = (id, attempt) -> PlaybackTest.fixture();
        useResponse("{\"actionType\":\"skip\",\"category\":\"sponsor\",\"segment\":[0, 5]}");
    }

    private void useResponse(String rows) {
        SponsorBlock.httpForTest = SponsorBlock.http().newBuilder().addInterceptor(chain -> {
            lookups.incrementAndGet();
            categories.set(chain.request().url().queryParameter("categories"));
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create("[{\"videoID\":\"" + ID + "\",\"segments\":[" + rows + "]}]", null)).build();
        }).build();
    }

    @After public void reset() throws Exception {
        SponsorBlock.httpForTest = null;
        MainActivity.resolverForTest = null;
        MainActivity.authForTest = null;
        MainActivity.browserForTest = null;
        context.getSharedPreferences("sponsor_block", 0).edit().clear().commit();
        store.clear();
    }

    @Test public void settingsDefaultsAreOptInAndAttributionOpensOnlyWhenClicked() {
        var browser = new AtomicReference<URI>();
        MainActivity.browserForTest = browser::set;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            scenario.onActivity(activity -> {
                Switch toggle = tagged(activity, "sponsorBlockEnabled");
                assertNotNull("SponsorBlock master setting", toggle);
                assertFalse(toggle.isChecked());
                assertNull(browser.get());
                assertTrue(tagged(activity, "sponsorBlockAttribution").performClick());
                assertEquals(SponsorBlock.HOME, browser.get());
                toggle.performClick();
                assertEquals("Ask to skip", ((Button) tagged(activity, "sponsorBlock:sponsor")).getText().toString());
                assertEquals("Off", ((Button) tagged(activity, "sponsorBlock:intro")).getText().toString());
            });
            scenario.recreate();
            scenario.onActivity(activity -> assertTrue(((Switch) tagged(activity, "sponsorBlockEnabled")).isChecked()));
        }
        assertEquals(0, lookups.get());
    }

    @Test public void nativeAutoSkipOffersUndoWithoutLooping() throws Exception {
        seedHome();
        useResponse("{\"actionType\":\"skip\",\"category\":\"sponsor\",\"segment\":[2, 5]}");
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true)
                .putString("mode:sponsor", "AUTO").commit();
        var main = new Handler(Looper.getMainLooper());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            var advanced = new CompletableFuture<Void>();
            var undone = new CompletableFuture<Void>();
            await(scenario, a -> player(a) != null && player(a).getPlaybackState() == Player.STATE_READY,
                    "native player ready");
            scenario.onActivity(a -> {
                Player owned = player(a);
                owned.pause();
                owned.seekTo(2750);
                onNativeSkip(main, a, owned, undone, origin -> {
                    assertTrue("Fixture must auto-skip from inside the segment", origin >= 2750 && origin < 5000);
                    assertUndoSeek(tagged(a, "sponsorBlockAction"), owned, origin);
                    observeRestoredAdvance(main, a, owned, origin, 5000, advanced);
                });
                owned.play();
            });
            undone.get(12, TimeUnit.SECONDS);
            advanced.get(12, TimeUnit.SECONDS);
            assertEquals(1, lookups.get());
        } finally {
            main.removeCallbacksAndMessages(null);
        }
    }

    private static void assertUndoSeek(Button action, Player owner, long origin) {
        var targets = new ArrayList<Long>();
        var listener = new Player.Listener() {
            @Override public void onPositionDiscontinuity(Player.PositionInfo before, Player.PositionInfo after, int reason) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) targets.add(after.positionMs);
            }
        };
        owner.addListener(listener);
        try {
            assertTrue(action.performClick());
        } finally {
            owner.removeListener(listener);
        }
        // The initiating event carries the requested target. The running clock is checked separately.
        assertEquals("Undo must issue one native seek to the skip's exact origin", List.of(origin), targets);
    }

    private static void observeRestoredAdvance(Handler main, MainActivity a, Player owner, long origin, long end,
                                               CompletableFuture<Void> advanced) {
        main.post(new Runnable() {
            @Override public void run() {
                if (player(a) != owner) {
                    advanced.completeExceptionally(new AssertionError("Native player changed after Undo"));
                    return;
                }
                long position = owner.getCurrentPosition();
                if (owner.isPlaying() && position > origin + 150 && position < end) advanced.complete(null);
                else if (position >= end) advanced.completeExceptionally(
                        new AssertionError("Native playback left the restored range before advancing inside it"));
                else main.postDelayed(this, 50);
            }
        });
    }

    @Test public void chainedAutoUndoReturnsToTheImmediatelyPrecedingPosition() throws Exception {
        assertChainedAutoUndo(false);
    }

    @Test public void aBouncedFirstSeekDoesNotChainBeforeItsIntendedLanding() throws Exception {
        assertChainedAutoUndo(true);
    }

    private void assertChainedAutoUndo(boolean bounce) throws Exception {
        seedHome();
        useResponse("{\"actionType\":\"skip\",\"category\":\"sponsor\",\"segment\":[2,5]},"
                + "{\"actionType\":\"skip\",\"category\":\"intro\",\"segment\":["
                + (bounce ? "3.9" : "4.9") + ",8]}");
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true)
                .putString("mode:sponsor", "AUTO").putString("mode:intro", "AUTO").commit();
        var main = new Handler(Looper.getMainLooper());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            var activity = new AtomicReference<MainActivity>();
            scenario.onActivity(activity::set);
            var ready = new CompletableFuture<ExoPlayer>();
            var startupStage = new AtomicReference<>("manifest not started");
            MainActivity.resolverForTest = (id, attempt) -> {
                var source = PlaybackTest.fixture();
                source.addEventListener(main, new MediaSourceEventListener() {
                    @Override public void onLoadStarted(int windowIndex, MediaSource.MediaPeriodId period,
                            LoadEventInfo info, MediaLoadData data, int retryCount) {
                        if (data.dataType != C.DATA_TYPE_MANIFEST) return;
                        source.removeEventListener(this);
                        ExoPlayer owner = (ExoPlayer) player(activity.get());
                        if (owner == null) {
                            ready.completeExceptionally(new AssertionError("Manifest load has no attached player"));
                            return;
                        }
                        startupStage.set("manifest started; waiting for native READY");
                        // The manifest-start event is queued before this fresh source can become ready.
                        // Pause before it starts running so a delayed test thread cannot miss READY or
                        // enter a SponsorBlock interval before the seek observers are installed.
                        if (owner.getPlaybackState() != Player.STATE_BUFFERING || owner.getCurrentPosition() != 0) {
                            ready.completeExceptionally(new AssertionError("Manifest start did not precede native playback"));
                            return;
                        }
                        owner.pause();
                        owner.addListener(new Player.Listener() {
                            @Override public void onPlaybackStateChanged(int state) {
                                startupStage.set("native state=" + state);
                                if (state == Player.STATE_READY || state == Player.STATE_ENDED) owner.removeListener(this);
                                if (state == Player.STATE_READY) ready.complete(owner);
                                if (state == Player.STATE_ENDED) ready.completeExceptionally(
                                        new AssertionError("Controlled media ended before native READY"));
                            }

                            @Override public void onPlayerError(PlaybackException error) {
                                ready.completeExceptionally(new AssertionError("Native startup error=" + error.errorCode));
                            }
                        });
                    }
                });
                return source;
            };
            openVideo(scenario);
            ExoPlayer owner;
            try {
                owner = ready.get(12, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new AssertionError("Native READY not observed: " + startupStage.get(), e);
            }
            var first = new AtomicLong(-1);
            var adjusted = new AtomicLong(-1);
            var second = new AtomicLong(-1);
            var undo = new AtomicReference<FutureTask<Void>>();
            var advanced = new CompletableFuture<Void>();
            scenario.onActivity(a -> {
                assertSame("READY belongs to the current player", owner, player(a));
                assertFalse("Controlled media stays paused while arming the chain", owner.getPlayWhenReady());
                owner.seekTo(2750);
                undo.set(new FutureTask<>(() -> {
                    assertSame("Undo belongs to the same native player", owner, player(a));
                    assertTrue("second Auto skip with Undo", owner.getCurrentPosition() >= 8000 && actionVisible(a));
                    Button action = tagged(a, "sponsorBlockAction");
                    assertEquals("Undo", action.getText().toString());
                    if (bounce) assertEquals("First native seek really bounced into the overlap", 4000, adjusted.get());
                    assertTrue("First skip starts inside the first segment: " + first.get(),
                            first.get() >= 2750 && first.get() < 5000);
                    // An app-looper delay can move the next sample well past 5400 without an early
                    // chain. The lower bound proves the bounce guard; the upper bound is the segment end.
                    assertTrue("Second skip starts at or after the first target, inside the second segment: " + second.get(),
                            second.get() >= 5000 && second.get() < 8000);
                    owner.setSeekParameters(SeekParameters.EXACT);
                    assertUndoSeek(action, owner, second.get());
                    observeRestoredAdvance(main, a, owner, second.get(), 8000, advanced);
                    return null;
                }));
                owner.addListener(new Player.Listener() {
                    @Override public void onPositionDiscontinuity(Player.PositionInfo before,
                            Player.PositionInfo after, int reason) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK && after.positionMs == 5000)
                            first.set(before.positionMs);
                        if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT && first.get() >= 0
                                && second.get() == -1 && after.positionMs < 5000) adjusted.set(after.positionMs);
                        if (reason == Player.DISCONTINUITY_REASON_SEEK && after.positionMs == 8000) {
                            second.set(before.positionMs);
                            owner.removeListener(this);
                            // The skip publishes Undo after seekTo returns. Observe it on the next UI turn,
                            // without crossing ActivityScenario's idle barrier during its five-second lifetime.
                            main.post(undo.get());
                        }
                    }
                });
            });
            await(scenario, a -> player(a) == owner && owner.getPlaybackState() == Player.STATE_READY
                            && !owner.getPlayWhenReady() && owner.getCurrentPosition() == 2750,
                    "paused interior seek settled");
            scenario.onActivity(a -> {
                assertSame(owner, player(a));
                if (bounce) owner.setSeekParameters(SeekParameters.PREVIOUS_SYNC);
                owner.play();
            });
            undo.get().get(12, TimeUnit.SECONDS);
            advanced.get(12, TimeUnit.SECONDS);
        } finally {
            main.removeCallbacksAndMessages(null);
        }
    }

    @Test public void portraitChromeHidesAndPictureTouchesTogglePlayback() throws Exception {
        seedHome();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            var picture = new AtomicReference<Rect>();
            await(scenario, a -> player(a) != null && player(a).isPlaying(), "portrait playback ready");
            scenario.onActivity(a -> {
                assertTrue(portraitChromeShown(a));
                Rect stage = screenBounds(a.findViewById(R.id.player));
                int x = stage.left + stage.width() / 8, y = stage.centerY();
                picture.set(new Rect(x, y, x + 1, y + 1));
            });
            await(scenario, a -> !tagged(a, "playbackProgress").isShown()
                    && !tagged(a, "closePlayer").isShown() && !tagged(a, "playerAction:fullscreen").isShown(),
                    "idle portrait chrome fades away");
            scenario.onActivity(a -> assertTrue("Timeline remains available", tagged(a, "playerSeek").isShown()));
            tap(picture.get());
            await(scenario, a -> !player(a).getPlayWhenReady() && portraitChromeShown(a), "touch pauses and reveals chrome");
            tap(picture.get());
            await(scenario, a -> player(a).isPlaying() && portraitChromeShown(a), "touch resumes and reveals chrome");
        }
    }

    private static boolean portraitChromeShown(MainActivity a) {
        for (String tag : new String[]{"playbackProgress", "closePlayer", "playerAction:fullscreen"}) {
            View control = tagged(a, tag);
            if (!control.isShown() || control.getAlpha() != 1f) return false;
        }
        return true;
    }

    @Test public void portraitSkipStaysIndependentOfChromeAndMovesBesideFullscreenWhenPaused() throws Exception {
        seedHome();
        useResponse("{\"actionType\":\"skip\",\"category\":\"sponsor\",\"segment\":[0, 8]}");
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        var main = new Handler(Looper.getMainLooper());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            var playingPill = new AtomicReference<Rect>();
            await(scenario, a -> {
                if (!actionVisible(a) || !player(a).isPlaying() || !portraitChromeShown(a)) return false;
                assertPill(a, "Skip Sponsors");
                playingPill.set(screenBounds(tagged(a, "sponsorBlockAction")));
                return true;
            }, "playing portrait Skip Sponsors before the chrome fades");
            await(scenario, a -> {
                if (tagged(a, "closePlayer").isShown() || !player(a).isPlaying()) return false;
                assertTrue("Skip Sponsors stays up after the chrome hides", actionVisible(a));
                assertPill(a, "Skip Sponsors");
                assertEquals("An idle fade must not move the Skip Sponsors hit target",
                        playingPill.get(), screenBounds(tagged(a, "sponsorBlockAction")));
                // Pause in the same observation, before playback can leave the Ask segment.
                assertTrue("Playback is still inside the sponsor segment", player(a).getCurrentPosition() < 8000);
                player(a).pause();
                return true;
            }, "portrait chrome completes its idle fade during the sponsor segment");
            var action = new AtomicReference<Rect>();
            var owned = new AtomicReference<Player>();
            var seekStarted = new CompletableFuture<List<FutureTask<UndoSample>>>();
            var published = new CompletableFuture<Void>();
            await(scenario, a -> {
                View pill = tagged(a, "sponsorBlockAction");
                Player owner = player(a);
                if (pill == null || !pill.hasWindowFocus() || pill.isLayoutRequested() || owner == null
                        || owner.getPlayWhenReady() || owner.getPlaybackState() != Player.STATE_READY) return false;
                assertPausedPortraitPill(a, "Skip Sponsors");
                action.set(screenBounds(pill));
                owned.set(owner);
                owner.addListener(new Player.Listener() {
                    @Override public void onPositionDiscontinuity(Player.PositionInfo before, Player.PositionInfo after, int reason) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK && after.positionMs == 8000) {
                            long skipAt = SystemClock.uptimeMillis();
                            owner.removeListener(this);
                            if (before.positionMs < 0 || before.positionMs >= 8000) {
                                seekStarted.completeExceptionally(new AssertionError("Skip did not seek forward from inside the fixture segment"));
                                return;
                            }
                            observeUndo(main, a, owner, skipAt, published, () -> {
                                assertFalse("Skip keeps the native player paused", owner.getPlayWhenReady());
                                assertEquals("Undo is shown at the native skip target", 8000, owner.getCurrentPosition());
                                assertPausedPortraitPill(a, "Undo");
                                assertEquals(action.get().right, screenBounds(tagged(a, "sponsorBlockAction")).right);
                            });
                            seekStarted.complete(List.of(
                                    sampleUndo(main, a, skipAt, 2500),
                                    sampleUndo(main, a, skipAt, 4500),
                                    sampleUndo(main, a, skipAt, 5500)));
                        }
                    }
                });
                return true;
            }, "paused Skip target is laid out in the focused window");
            tap(action.get());
            List<FutureTask<UndoSample>> observations;
            try {
                observations = seekStarted.get(12, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new AssertionError("Real Skip tap did not initiate a native seek to 8000", e);
            }
            published.get(12, TimeUnit.SECONDS);
            UndoSample middle = observations.get(0).get(12, TimeUnit.SECONDS);
            UndoSample nearEnd = observations.get(1).get(12, TimeUnit.SECONDS);
            UndoSample expired = observations.get(2).get(12, TimeUnit.SECONDS);
            for (UndoSample sample : List.of(middle, nearEnd, expired)) {
                assertSame("Skip keeps the same native player", owned.get(), sample.player());
                assertTrue("The native media clock stays paused at the skip target: " + sample, sample.pausedAtTarget());
            }
            assertTrue("Midpoint sample must precede expiry: " + middle, middle.ageMs() < 3250);
            assertTrue("Undo gradually fades while still available: " + middle,
                    middle.shown() && middle.alpha() > .35f && middle.alpha() < .65f);
            assertTrue("Pre-expiry sample missed the five-second window: " + nearEnd, nearEnd.ageMs() < 5000);
            assertTrue("Undo is available near the end of its five seconds: " + nearEnd, nearEnd.shown());
            assertFalse("Undo is gone after the five-second window: " + expired, expired.shown());
        } finally {
            main.removeCallbacksAndMessages(null);
        }
    }

    private static void onNativeSkip(Handler main, MainActivity a, Player owner, CompletableFuture<Void> observed,
                                     LongConsumer checkUndo) {
        owner.addListener(new Player.Listener() {
            @Override public void onPositionDiscontinuity(Player.PositionInfo before, Player.PositionInfo after, int reason) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK || after.positionMs != 5000) return;
                owner.removeListener(this);
                observeUndo(main, a, owner, SystemClock.uptimeMillis(), observed, () -> {
                    assertTrue("Native skip must start inside the fixture segment", before.positionMs >= 0 && before.positionMs < 5000);
                    checkUndo.accept(before.positionMs);
                });
            }
        });
    }

    private static void observeUndo(Handler main, MainActivity a, Player owner, long skipAt,
                                    CompletableFuture<Void> published, Runnable checkUndo) {
        var observer = a.findViewById(R.id.root).getViewTreeObserver();
        ViewTreeObserver.OnPreDrawListener firstUndoLayout = new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                Button pill = tagged(a, "sponsorBlockAction");
                if (pill == null || !pill.isShown() || pill.isLayoutRequested() || !"Undo".contentEquals(pill.getText()))
                    return true;
                observer.removeOnPreDrawListener(this);
                try {
                    assertTrue("Undo must be drawn within its native seek's five-second window",
                            SystemClock.uptimeMillis() - skipAt < SponsorBlockPlayback.UNDO_MS);
                    assertSame("Undo replaces Skip on the same native player", owner, player(a));
                    checkUndo.run();
                    published.complete(null);
                } catch (AssertionError failure) {
                    published.completeExceptionally(failure);
                }
                return true;
            }
        };
        // The real seek fires before the pill is updated. Capture its first laid-out Undo frame on
        // the UI thread; touch injection and ActivityScenario can return after that window closes.
        observer.addOnPreDrawListener(firstUndoLayout);
        main.postAtTime(() -> {
            if (published.completeExceptionally(new AssertionError("Undo never drew after the native skip seek"))
                    && observer.isAlive()) observer.removeOnPreDrawListener(firstUndoLayout);
        }, skipAt + SponsorBlockPlayback.UNDO_MS);
    }

    private record UndoSample(long ageMs, boolean shown, float alpha, Player player, boolean pausedAtTarget) {
        @Override public String toString() { return ageMs + "ms, shown=" + shown + ", alpha=" + alpha; }
    }

    private static FutureTask<UndoSample> sampleUndo(Handler main, MainActivity activity, long skipAt, long delay) {
        var task = new FutureTask<>(() -> {
            long age = SystemClock.uptimeMillis() - skipAt;
            View action = tagged(activity, "sponsorBlockAction");
            Player owner = player(activity);
            var sample = new UndoSample(age, action.isShown(), action.getAlpha(), owner,
                    owner != null && !owner.getPlayWhenReady() && owner.getCurrentPosition() == 8000);
            android.util.Log.i("SponsorPortrait", "scheduled=" + delay + "ms, actual=" + sample);
            return sample;
        });
        main.postAtTime(task, skipAt + delay);
        return task;
    }

    @Test public void defaultAskWaitsForClickAndSkipsOnTheSamePlayer() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        var main = new Handler(Looper.getMainLooper());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            var undone = new CompletableFuture<Void>();
            await(scenario, a -> {
                Player owner = player(a);
                if (owner == null || !owner.isPlaying() || owner.getCurrentPosition() <= 300 || !actionVisible(a)) return false;
                owner.pause();
                long pausedOrigin = owner.getCurrentPosition();
                assertTrue(pausedOrigin < 5000);
                Button action = tagged(a, "sponsorBlockAction");
                assertEquals("Skip Sponsors", action.getText().toString());
                onNativeSkip(main, a, owner, undone, origin -> {
                    assertFalse(owner.getPlayWhenReady());
                    assertEquals(5000, owner.getCurrentPosition());
                    assertEquals("Ask starts at the paused native position", pausedOrigin, origin);
                    assertUndoSeek(action, owner, origin);
                    assertFalse(owner.getPlayWhenReady());
                });
                assertTrue(action.performClick());
                return true;
            }, "Ask visible during native playback before the explicit click");
            undone.get(12, TimeUnit.SECONDS);
            assertEquals(1, lookups.get());
            assertEquals("[\"sponsor\"]", categories.get());
        } finally {
            main.removeCallbacksAndMessages(null);
        }
    }

    @Test public void disabledRowsCannotExhaustEnabledCategoryBudget() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        String intro = "{\"actionType\":\"skip\",\"category\":\"intro\",\"segment\":[1, 2]},";
        useResponse(String.join("", Collections.nCopies(128, intro)) + "{\"actionType\":\"skip\",\"category\":\"sponsor\",\"segment\":[0, 5]}");
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, a -> actionVisible(a), "Ask survives 128 disabled rows");
            scenario.onActivity(a -> assertEquals("Skip Sponsors", ((Button) tagged(a, "sponsorBlockAction")).getText().toString()));
        }
    }

    @Test public void committedScrubClearsUndoButCanceledScrubDoesNot() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true)
                .putString("mode:sponsor", "AUTO").commit();
        var main = new Handler(Looper.getMainLooper());
        var scrubbed = new CompletableFuture<Void>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> MainActivity.resolverForTest = (id, attempt) -> {
                var fixture = PlaybackTest.fixture();
                fixture.addEventListener(main, new MediaSourceEventListener() {
                    @Override public void onLoadStarted(int windowIndex, MediaSource.MediaPeriodId period,
                            LoadEventInfo info, MediaLoadData data, int retryCount) {
                        if (data.dataType != C.DATA_TYPE_MANIFEST) return;
                        fixture.removeEventListener(this);
                        Player owner = player(a);
                        if (owner == null) {
                            scrubbed.completeExceptionally(new AssertionError("Manifest load has no attached player"));
                            return;
                        }
                        // The segment starts at zero. Observe it before playback can skip.
                        onNativeSkip(main, a, owner, scrubbed, origin -> {
                            owner.pause();
                            View seek = tagged(a, "playerSeek");
                            assertTrue(seek.isShown());
                            scrub(seek, MotionEvent.ACTION_CANCEL);
                            assertTrue("Canceled scrub must retain Undo", actionVisible(a));
                            long before = owner.getCurrentPosition();
                            scrub(seek, MotionEvent.ACTION_UP);
                            assertSame("Scrub uses the same native player", owner, player(a));
                            assertTrue("Scrub must actually move the native player", owner.getCurrentPosition() > before + 500);
                            assertFalse("A newer scrub must retire the old Undo", actionVisible(a));
                        });
                    }
                });
                return fixture;
            });
            openVideo(scenario);
            scrubbed.get(12, TimeUnit.SECONDS);
        } finally {
            main.removeCallbacksAndMessages(null);
        }
    }

    @Test public void actionPillStaysAtThePicturesLowerRightInBothPresentations() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        var main = new Handler(Looper.getMainLooper());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, SponsorBlockPlaybackTest::actionVisible, "Ask pill in portrait");
            var owned = new AtomicReference<Player>();
            scenario.onActivity(a -> {
                owned.set(player(a));
                owned.get().pause();
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> {
                assertPausedPortraitPill(a, "Skip Sponsors");
                assertTrue(tagged(a, "playerAction:fullscreen").performClick());
            });
            await(scenario, a -> {
                View volume = tagged(a, "playerVolume");
                View stage = a.findViewById(R.id.player);
                return actionVisible(a) && volume != null && volume.isShown() && stage.getWidth() > stage.getHeight()
                        && a.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            }, "Ask pill in fullscreen");
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            var actionBounds = new AtomicReference<Rect>();
            var closed = new CompletableFuture<Void>();
            await(scenario, a -> {
                assertSame(owned.get(), player(a));
                View action = tagged(a, "sponsorBlockAction");
                if (!action.hasWindowFocus() || action.isLayoutRequested()) return false;
                assertPill(a, "Skip Sponsors");
                actionBounds.set(screenBounds(action));
                onNativeSkip(main, a, owned.get(), closed, origin -> {
                    assertFalse(owned.get().getPlayWhenReady());
                    assertEquals(5000, owned.get().getCurrentPosition());
                    assertPill(a, "Undo");
                    assertTrue(tagged(a, "closePlayer").performClick());
                    assertFalse(actionVisible(a));
                    assertNull(player(a));
                });
                return true;
            }, "fullscreen Skip target is laid out in the focused window");
            scenario.onActivity(a -> tapThroughWindow(a, actionBounds.get()));
            closed.get(12, TimeUnit.SECONDS);
        } finally {
            main.removeCallbacksAndMessages(null);
        }
    }

    @Test public void shortLandscapeSeparatesSponsorActionSeekAndClose() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, SponsorBlockPlaybackTest::actionVisible, "Ask pill in portrait");
            scenario.onActivity(activity -> {
                player(activity).pause();
                activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            });
            PlaybackTest.awaitOrientation(scenario, android.content.res.Configuration.ORIENTATION_LANDSCAPE);
            for (int height : new int[]{180, 150}) {
                scenario.onActivity(activity -> {
                    View host = activity.findViewById(R.id.screen_host);
                    var size = (android.widget.LinearLayout.LayoutParams) host.getLayoutParams();
                    size.width = PhoneTheme.dp(host, 320);
                    size.height = PhoneTheme.dp(host, height);
                    size.weight = 0;
                    host.setLayoutParams(size);
                });
                await(scenario, activity -> activity.findViewById(R.id.player).getHeight()
                        == PhoneTheme.dp(activity.findViewById(R.id.player), height), "short stage measured");
                scenario.onActivity(activity -> {
                    Rect seek = bounds(tagged(activity, "playerSeek"));
                    Rect close = bounds(tagged(activity, "closePlayer"));
                    Rect pill = bounds(tagged(activity, "sponsorBlockAction"));
                    assertFalse("The close button must not cover the seek bar", Rect.intersects(close, seek));
                    assertFalse("Skip and Close must have independent touch targets", Rect.intersects(close, pill));
                    assertFalse("Skip must not cover the seek bar", Rect.intersects(seek, pill));
                    assertTrue("The whole Skip target must be visible", pill.height() >= PhoneTheme.dp(tagged(activity, "closePlayer"), 48));
                });
            }
        }
    }

    @Test public void compactPillDoesNotBlockCornerOrPausedTransportTargets() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> {
                View host = a.findViewById(R.id.screen_host);
                var params = host.getLayoutParams();
                params.width = PhoneTheme.dp(host, 240);
                host.setLayoutParams(params);
            });
            openVideo(scenario);
            await(scenario, SponsorBlockPlaybackTest::actionVisible, "compact Ask pill");
            scenario.onActivity(a -> player(a).pause());
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            var forward = new AtomicReference<Rect>();
            var close = new AtomicReference<Rect>();
            scenario.onActivity(a -> {
                View stage = a.findViewById(R.id.player);
                assertEquals(PhoneTheme.dp(stage, 240), stage.getWidth());
                assertPausedPortraitPill(a, "Skip Sponsors");
                String[] controls = {"playerRewind", "playerPlay", "playerForward", "playbackProgress", "closePlayer",
                        "playerAction:fullscreen", "sponsorBlockAction"};
                Rect[] hits = new Rect[controls.length];
                for (int i = 0; i < controls.length; i++) {
                    hits[i] = bounds(tagged(a, controls[i]));
                    assertTrue(controls[i] + " is a full-size hit target", hits[i].width() >= PhoneTheme.dp(stage, 48)
                            && hits[i].height() >= PhoneTheme.dp(stage, 48));
                    for (int j = 0; j < i; j++) assertFalse(controls[i] + " overlaps " + controls[j],
                            Rect.intersects(hits[i], hits[j]));
                }
                forward.set(screenBounds(tagged(a, "playerForward")));
                close.set(screenBounds(tagged(a, "closePlayer")));
            });
            tap(forward.get());
            await(scenario, a -> player(a) != null && player(a).getCurrentPosition() >= 5000, "Forward touch seeks the native player");
            tap(close.get());
            await(scenario, a -> player(a) == null && !actionVisible(a), "Close touch retires the player and pill");
        }
    }

    private static Rect screenBounds(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return new Rect(location[0], location[1], location[0] + view.getWidth(), location[1] + view.getHeight());
    }

    private static void assertPill(MainActivity activity, String label) {
        Button action = tagged(activity, "sponsorBlockAction");
        assertEquals(label, action.getText().toString());
        assertNotNull("Pill has a leading action icon", action.getCompoundDrawablesRelative()[0]);
        assertSame("Pill has no adjoining explanatory panel", activity.findViewById(R.id.player_overlay), action.getParent());
        var stage = (PlayerView) activity.findViewById(R.id.player);
        Rect picture = bounds(stage), pill = bounds(action), seek = bounds(tagged(activity, "playerSeek"));
        int margin = PhoneTheme.dp(action, 8);
        assertTrue("The full pill hit target is visible", pill.height() >= PhoneTheme.dp(action, 48));
        assertTrue("Pill sits inside the picture at the right edge", picture.contains(pill)
                && picture.right - pill.right <= 2 * margin && pill.centerX() > picture.centerX());
        assertTrue("Pill sits above the seek and transport", pill.bottom + margin <= seek.top);
        View forward = tagged(activity, "playerForward");
        assertTrue("Paused transport remains clear of the pill", forward == null || !forward.isShown()
                || !Rect.intersects(pill, bounds(forward)));
        var subtitles = stage.getSubtitleView();
        assertNotNull(subtitles);
        assertTrue("Caption drawing area stays clear of the pill", bounds(subtitles.getChildAt(0)).bottom <= pill.top);
    }

    private static void assertPausedPortraitPill(MainActivity a, String label) {
        Button action = tagged(a, "sponsorBlockAction");
        assertEquals(label, action.getText().toString());
        Rect pill = bounds(action), fullscreen = bounds(tagged(a, "playerAction:fullscreen"));
        assertTrue("Skip/Undo sits directly left of the fullscreen target", pill.right <= fullscreen.left
                && fullscreen.left - pill.right <= PhoneTheme.dp(action, 8));
        assertEquals("Sponsor action and fullscreen share a row", fullscreen.centerY(), pill.centerY(), 1);
        assertTrue(bounds(a.findViewById(R.id.player)).contains(pill));
        assertTrue(pill.bottom <= bounds(tagged(a, "playerSeek")).top);
        var stage = (PlayerView) a.findViewById(R.id.player);
        assertTrue("Caption drawing area stays clear of the inline pill",
                bounds(stage.getSubtitleView().getChildAt(0)).bottom <= pill.top);
    }

    private static Rect bounds(View view) {
        var result = new Rect();
        assertTrue(view.getGlobalVisibleRect(result));
        return result;
    }

    /**
     * Touches a screen position through the activity window, so the app's own hit testing picks
     * the view. System input injection can lag behind the layout just after a switch to
     * fullscreen: it drops the touch or delivers it to another control.
     */
    private static void tapThroughWindow(MainActivity activity, Rect rect) {
        View root = activity.getWindow().getDecorView();
        int[] origin = new int[2];
        root.getLocationOnScreen(origin);
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(now, now, action,
                    rect.centerX() - origin[0], rect.centerY() - origin[1], 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try { assertTrue(root.dispatchTouchEvent(event)); }
            finally { event.recycle(); }
        }
    }

    private static void tap(Rect rect) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(now, now, action, rect.centerX(), rect.centerY(), 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try { InstrumentationRegistry.getInstrumentation().sendPointerSync(event); }
            finally { event.recycle(); }
        }
    }

    private static void scrub(View seek, int stopAction) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, stopAction}) {
            MotionEvent event = MotionEvent.obtain(now, now, action, seek.getWidth() * .8f, seek.getHeight() / 2f, 0);
            try { assertTrue(seek.dispatchTouchEvent(event)); }
            finally { event.recycle(); }
        }
    }

    @Test public void disabledOrLocalPlaybackNeverContactsSponsorBlock() throws Exception {
        seedHome();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, a -> player(a) != null && player(a).isPlaying() && player(a).getCurrentPosition() > 600,
                    "native playback without opt-in");
            assertEquals(0, lookups.get());
        }
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(a -> a.openSource(PlaybackTest.fixture(), true));
            await(scenario, a -> player(a) != null && player(a).isPlaying() && player(a).getCurrentPosition() > 600,
                    "local playback with opt-in");
            assertEquals(0, lookups.get());
        }
    }

    private void seedHome() throws Exception {
        store.save(new YouTubeLoginStore.Saved("fixture-refresh", true, null));
        MainActivity.authForTest = new YouTubeAuth() {
            @Override public Authorization begin(String id) { throw new AssertionError(); }
            @Override public Session complete(Authorization authorization) { throw new AssertionError(); }
            @Override public Session refresh(String token) { return new Session("fixture", "fixture-refresh", System.currentTimeMillis() + 3600000); }
            @Override public java.util.List<Identity> identities(Session session) {
                return Collections.singletonList(new Identity("Fixture", null, null));
            }
            @Override public HomePage homePage(Session session, Identity identity, String cursor) {
                var video = new Video(ID, TITLE, "Fixture channel", null, "1 day ago", null);
                return new HomePage(Collections.singletonList(new HomeShelf("Recommended", Collections.singletonList(video))), null);
            }
            @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) {
                return new HistoryPage(Collections.emptyList(), null);
            }
        };
    }

    private static void openSettings(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(a -> assertTrue(a.findViewById(R.id.settings_button).performClick()));
    }

    private static void openVideo(ActivityScenario<MainActivity> scenario) {
        await(scenario, a -> {
            var views = new java.util.ArrayList<View>();
            a.findViewById(R.id.root).findViewsWithText(views, TITLE, View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            for (View found : views) if (found.isShown()) {
                for (View v = found; v != null; v = v.getParent() instanceof View parent ? parent : null) {
                    if (v.isClickable() && v.performClick()) return true;
                }
            }
            return false;
        }, "Home fixture card");
    }

    private static Player player(MainActivity activity) {
        return ((PlayerView) activity.findViewById(R.id.player)).getPlayer();
    }
    private static <T extends View> T tagged(MainActivity activity, String tag) {
        return activity.findViewById(R.id.root).findViewWithTag(tag);
    }
    private static boolean actionVisible(MainActivity activity) {
        View action = tagged(activity, "sponsorBlockAction");
        return action != null && action.isShown();
    }
    private static void await(ActivityScenario<MainActivity> scenario, Predicate<MainActivity> condition, String description) {
        long deadline = SystemClock.elapsedRealtime() + 12_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean[] matched = {false};
            scenario.onActivity(a -> matched[0] = condition.test(a));
            if (matched[0]) return;
            SystemClock.sleep(50);
        }
        fail("Not observed: " + description);
    }
}
