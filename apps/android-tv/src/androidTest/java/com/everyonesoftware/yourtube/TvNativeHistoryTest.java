package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;
import android.app.ActivityManager;
import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleCallback;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import com.everyonesoftware.tuber.tv.R;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public final class TvNativeHistoryTest {
    private static final String ID = "fixture0004", TITLE = "Reporting native fixture";
    private static final String SCRIPT = "/s/player/abc123/player_ias.vflset/en_US/base.js";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @Test public void confirmedNativePlaybackReportsTailAndBackDetaches() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var opened = open(scenario);
            await("native clock advanced", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue("confirmed start", fx.start.await(5, TimeUnit.SECONDS));
            assertEquals(0, fx.progress.get());
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            assertTrue("bounded tail sent on Back", fx.tail.await(4, TimeUnit.SECONDS));
            assertEquals(1, fx.starts.get());
            assertEquals(1, fx.progress.get());
            detached(opened);
        }
    }

    @Test public void nativeSeekSeparatesWatchedRanges() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var opened = open(scenario);
            await("first watched segment", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue(fx.start.await(5, TimeUnit.SECONDS));
            test.runOnMainSync(() -> opened.stage.getPlayer().seekTo(8000));
            await("second watched segment", () -> opened.stage.getPlayer().getCurrentPosition() >= 9400);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(1, fx.starts.get());
            assertEquals(2, fx.ranges.size());
            assertTrue(fx.ranges.get(0)[1] < 4);
            assertTrue(fx.ranges.get(1)[0] >= 8);
        }
    }

    @Test public void advancingClockAndUnrelatedDiscontinuitiesDoNotConfirmMissingSeek() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var opened = open(scenario);
            await("first watched segment", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue(fx.start.await(5, TimeUnit.SECONDS));
            var field = TvPlaybackActivity.class.getDeclaredField("historyReporting");
            field.setAccessible(true);
            var sampler = (TvNativeHistory) field.get(opened.stage.getContext());
            var foreignPlayer = (Player) java.lang.reflect.Proxy.newProxyInstance(Player.class.getClassLoader(),
                    new Class<?>[]{Player.class}, (ignored, method, args) -> { throw new AssertionError(method.getName()); });
            long[] blockedAt = {0};
            test.runOnMainSync(() -> {
                var current = opened.stage.getPlayer();
                blockedAt[0] = current.getCurrentPosition();
                // Deliver the reporting callbacks independently of the native clock to model a missing
                // current-source confirmation and a late completion from a replaced source.
                sampler.seekStarted(current);
                sampler.positionDiscontinuity(foreignPlayer, Player.DISCONTINUITY_REASON_SEEK);
                sampler.positionDiscontinuity(current, Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT);
            });
            await("unconfirmed source clock still advances", () -> opened.stage.getPlayer().getCurrentPosition() >= blockedAt[0] + 1600);
            test.runOnMainSync(() -> opened.stage.getPlayer().seekTo(8000));
            await("confirmed native landing advances", () -> opened.stage.getPlayer().getCurrentPosition() >= 9800);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(1, fx.starts.get());
            assertEquals(2, fx.ranges.size());
            assertTrue(fx.ranges.get(0)[1] <= blockedAt[0] / 1000.0 + 0.01);
            assertTrue(fx.ranges.get(1)[0] >= 8);
        }
    }

    @Test public void rapidSeeksWithNativePlaybackThreadHeldOnlyReportTheFinalLanding() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var opened = open(scenario);
            await("first watched segment", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue(fx.start.await(5, TimeUnit.SECONDS));
            var playbackHeld = new CountDownLatch(1);
            var allowSeek = new CountDownLatch(1);
            try {
                test.runOnMainSync(() -> {
                    var nativePlayer = (ExoPlayer) opened.stage.getPlayer();
                    nativePlayer.createMessage((type, payload) -> {
                        playbackHeld.countDown();
                        try { allowSeek.await(6, TimeUnit.SECONDS); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    }).setLooper(nativePlayer.getPlaybackLooper()).send();
                });
                assertTrue(playbackHeld.await(3, TimeUnit.SECONDS));
                test.runOnMainSync(() -> {
                    var nativePlayer = opened.stage.getPlayer();
                    nativePlayer.seekTo(4500);
                    nativePlayer.seekTo(8000);
                    assertEquals(Player.STATE_BUFFERING, nativePlayer.getPlaybackState());
                    assertFalse(nativePlayer.isPlaying());
                });
                assertFalse("unacknowledged rapid seeks cannot report a new range", fx.tail.await(700, TimeUnit.MILLISECONDS));
            } finally { allowSeek.countDown(); }
            await("clock advances after final landing", () -> opened.stage.getPlayer().isPlaying()
                    && opened.stage.getPlayer().getCurrentPosition() >= 9800);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(1, fx.starts.get());
            assertEquals(2, fx.ranges.size());
            assertTrue(fx.ranges.get(0)[1] < 4);
            assertTrue(fx.ranges.get(1)[0] >= 8);
        }
    }

    @Test public void backCancelsStartWhenHeldLookupReturnsInsideCloseBudget() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fx.hold = true;
            var opened = open(scenario);
            try {
                assertTrue("authenticated lookup held", fx.lookup.await(6, TimeUnit.SECONDS));
                backAndReleaseInsideCloseBudget(opened, fx.release, fx.lookupReturned);
            } finally { fx.release.countDown(); }
            assertFalse("a lookup returning after Back cannot admit a playback write",
                    fx.start.await(2, TimeUnit.SECONDS));
            detached(opened);
            assertEquals(1, fx.lookups.get());
            assertEquals(0, fx.progress.get());
        }
    }

    @Test public void backDoesNotDrainProgressFromAStartAcknowledgedAfterClose() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fx.holdStart = true;
            var opened = open(scenario);
            try {
                await("watched range before closing", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
                assertTrue("start dispatched but not acknowledged", fx.start.await(5, TimeUnit.SECONDS));
                backAndReleaseInsideCloseBudget(opened, fx.release, fx.startReturned);
            } finally { fx.release.countDown(); }
            assertFalse("unacknowledged start cannot grant a progress drain", fx.tail.await(2, TimeUnit.SECONDS));
            detached(opened);
            assertEquals(1, fx.starts.get());
            assertEquals(0, fx.progress.get());
        }
    }

    @Test public void backFinishesWhileTailReplyIsHeld() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fx.holdTail = true;
            var opened = open(scenario);
            await("watched range before closing", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue(fx.start.await(5, TimeUnit.SECONDS));
            long sentBack = SystemClock.uptimeMillis();
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            try {
                assertTrue(fx.tail.await(4, TimeUnit.SECONDS));
                detached(opened);
                assertTrue("Back returned within the close budget plus window latency", SystemClock.uptimeMillis() - sentBack < 4000);
                assertEquals(1, fx.progress.get());
                assertEquals(1, fx.release.getCount());
            } finally { fx.release.countDown(); }
        }
    }

    @Test public void optedOutPlaybackAdvancesAndTeardownSendsNothing() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            View[] row = {null};
            LivingRoomActivity[] host = {null};
            scenario.onActivity(a -> host[0] = a);
            var decor = host[0].getWindow().getDecorView();
            await("Settings launcher", () -> decor.hasWindowFocus() && (row[0] = find(decor, "Settings")) != null);
            test.runOnMainSync(() -> assertTrue(row[0].requestFocus()));
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            await("checked History reporting Settings switch", () -> (row[0] = find(decor, "Update YouTube History"))
                    instanceof android.widget.Switch toggle && toggle.isChecked());
            test.runOnMainSync(() -> assertTrue(row[0].requestFocus()));
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            await("opt-out committed", () -> !((android.widget.Switch) row[0]).isChecked()
                    && !TvHistoryPolicy.from(fx.context).requested());
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            var opened = open(scenario);
            await("native clock advanced while opted out", () -> opened.stage.getPlayer().getCurrentPosition() >= 1400);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(0, fx.lookups.get());
            assertEquals(0, fx.starts.get());
            assertEquals(0, fx.progress.get());
        }
    }

    @Test public void accountRetirementDuringHeldLookupPreventsStartAndBackDetaches() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fx.hold = true;
            var opened = open(scenario);
            try {
                assertTrue("authenticated lookup held", fx.lookup.await(6, TimeUnit.SECONDS));
                TvAccounts.WORKER.submit(() -> fx.seed.signOut(fx.saved.id())).get(6, TimeUnit.SECONDS);
            } finally { fx.release.countDown(); }
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(1, fx.lookups.get());
            assertEquals(0, fx.starts.get());
            assertEquals(0, fx.progress.get());
        }
    }

    @Test public void pauseCheckpointsWithoutClosingTheNativePlayer() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var opened = open(scenario);
            await("confirmed playback before Pause", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue(fx.start.await(5, TimeUnit.SECONDS));
            test.runOnMainSync(() -> opened.stage.getPlayer().pause());
            assertTrue("Pause sends the confirmed tail before Close", fx.tail.await(3, TimeUnit.SECONDS));
            assertEquals(1, fx.progress.get());
            test.runOnMainSync(() -> assertFalse(opened.stage.getPlayer().isPlaying()));
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals("Close must not replay the pause checkpoint", 1, fx.progress.get());
        }
    }

    @Test public void backgroundCheckpointsAndSameActivityContinuesTheAcknowledgedReport() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var opened = open(scenario);
            var playback = (TvPlaybackActivity) opened.stage.getContext();
            Player[] players = {null, null};
            long[] pausedAt = {0};
            await("confirmed playback before backgrounding", () -> opened.stage.getPlayer().getCurrentPosition() >= 1800);
            assertTrue(fx.start.await(5, TimeUnit.SECONDS));
            var lifecycle = ActivityLifecycleMonitorRegistry.getInstance();
            ActivityLifecycleCallback pauseClock = (activity, state) -> {
                if (activity == playback && state == Stage.PAUSED) pausedAt[0] = players[0].getCurrentPosition();
            };
            test.runOnMainSync(() -> {
                players[0] = opened.stage.getPlayer();
                lifecycle.addLifecycleCallback(pauseClock);
            });
            try {
                // HOME belongs to the system launcher, not the instrumented app's input channel.
                try (var command = new ParcelFileDescriptor.AutoCloseInputStream(
                        test.getUiAutomation().executeShellCommand("input keyevent KEYCODE_HOME"))) {
                    assertEquals(-1, command.read());
                }
                await("HOME stopped playback and detached its player", () -> opened.stage.getPlayer() == null
                        && !opened.stage.hasWindowFocus() && lifecycle.getLifecycleStageOf(playback) == Stage.STOPPED);
                assertTrue("background sends confirmed foreground tail", fx.tail.await(3, TimeUnit.SECONDS));
                assertEquals(1, fx.progress.get());
                assertTrue("captured the real Pause position", pausedAt[0] >= 1800);
                assertTrue(fx.ranges.get(0)[1] <= pausedAt[0] / 1000.0 + 0.01);
            } finally { test.runOnMainSync(() -> lifecycle.removeLifecycleCallback(pauseClock)); }
            var manager = playback.getSystemService(ActivityManager.class);
            var task = manager.getAppTasks().stream().filter(item -> item.getTaskInfo().taskId == playback.getTaskId())
                    .findFirst().orElseThrow(() -> new AssertionError("existing playback task"));
            task.moveToFront();
            await("replacement is paused in the same Activity", () -> {
                players[1] = opened.stage.getPlayer();
                return opened.stage.hasWindowFocus() && players[1] != null && players[1] != players[0] && !players[1].isPlaying()
                        && players[1].getPlaybackState() == Player.STATE_READY;
            });
            test.runOnMainSync(() -> {
                players[1].seekTo(8000);
                players[1].play();
            });
            await("second foreground interval", () -> players[1].getCurrentPosition() >= 9800);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(1, fx.starts.get());
            assertEquals(2, fx.ranges.size());
            assertTrue(fx.ranges.get(1)[0] >= 8);
        }
    }

    @Test public void offThenOnDuringHeldLookupCannotReviveOldConsent() throws Exception {
        try (var fx = new Fixture(true); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fx.hold = true;
            var opened = open(scenario);
            try {
                assertTrue("authenticated lookup held", fx.lookup.await(6, TimeUnit.SECONDS));
                test.runOnMainSync(() -> {
                    assertTrue(TvHistoryPolicy.from(fx.context).setRequested(false));
                    assertTrue(TvHistoryPolicy.from(fx.context).setRequested(true));
                });
            } finally { fx.release.countDown(); }
            assertFalse("old authenticated lookup cannot admit a start", fx.start.await(2, TimeUnit.SECONDS));
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            detached(opened);
            assertEquals(1, fx.lookups.get());
            assertEquals(0, fx.progress.get());
        }
    }

    private record Opened(LivingRoomActivity host, PlayerView stage) {}
    private Opened open(ActivityScenario<LivingRoomActivity> scenario) {
        LivingRoomActivity[] host = {null};
        scenario.onActivity(value -> host[0] = value);
        View[] item = {null};
        var decor = host[0].getWindow().getDecorView();
        await("History rail ready", () -> decor.hasWindowFocus() && (item[0] = find(decor, "History")) != null);
        test.runOnMainSync(() -> assertTrue(item[0].requestFocus()));
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        await("History card ready", () -> decor.hasWindowFocus() && (item[0] = find(decor, TITLE)) != null);
        test.runOnMainSync(() -> assertTrue(item[0].requestFocus()));
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        PlayerView[] stage = {null};
        await("focused native DASH player", () -> {
            for (var root : WindowInspector.getGlobalWindowViews()) {
                if (!root.hasWindowFocus()) continue;
                PlayerView candidate = root.findViewById(R.id.tv_player);
                if (candidate != null && candidate.getPlayer() != null && candidate.getPlayer().isPlaying()) {
                    stage[0] = candidate;
                    return true;
                }
            }
            return false;
        });
        return new Opened(host[0], stage[0]);
    }
    private void detached(Opened opened) {
        await("Back returned to browse and detached native player", () ->
                opened.stage.getPlayer() == null && opened.host.getWindow().getDecorView().hasWindowFocus());
    }
    private void backAndReleaseInsideCloseBudget(Opened opened, CountDownLatch release, CountDownLatch returning)
            throws InterruptedException {
        long sentBack = SystemClock.elapsedRealtime();
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await("Back detached native playback", () -> opened.stage.getPlayer() == null);
        release.countDown();
        long remaining = TvHistoryReporting.CLOSE_BUDGET_MS - (SystemClock.elapsedRealtime() - sentBack);
        assertTrue("held reply returned after detach but before even the earliest close deadline",
                remaining > 0 && returning.await(remaining, TimeUnit.MILLISECONDS));
    }
    private static View find(View view, String label) {
        if (!view.isShown()) return null;
        if (view instanceof TextView text && label.contentEquals(text.getText())) return view;
        if (view.getContentDescription() != null && view.getContentDescription().toString().startsWith(label)) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var match = find(group.getChildAt(i), label);
            if (match != null) return match;
        }
        return null;
    }
    private void await(String label, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 12000;
        boolean[] ready = {false};
        do {
            test.runOnMainSync(() -> ready[0] = condition.getAsBoolean());
            if (ready[0]) return;
            SystemClock.sleep(30);
        } while (SystemClock.uptimeMillis() < deadline);
        fail(label);
    }

    private final class Fixture implements AutoCloseable {
        final TvAccounts seed;
        final TvAccounts.Account saved;
        final TvAdaptivePlaybackFixture media;
        final Context context = test.getTargetContext();
        final AtomicInteger starts = new AtomicInteger(), progress = new AtomicInteger(), lookups = new AtomicInteger();
        final java.util.List<double[]> ranges = new java.util.concurrent.CopyOnWriteArrayList<>();
        final CountDownLatch start = new CountDownLatch(1), tail = new CountDownLatch(1), lookup = new CountDownLatch(1),
                release = new CountDownLatch(1), lookupReturned = new CountDownLatch(1), startReturned = new CountDownLatch(1);
        volatile boolean hold, holdStart, holdTail;
        Fixture(boolean enabled) throws Exception {
            assertTrue(context.getSharedPreferences("tv-history-reporting", Context.MODE_PRIVATE).edit()
                    .putBoolean("updateYoutubeHistory", enabled).commit());
            seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                    context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
            saved = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                    .get(8, TimeUnit.SECONDS).active();
            media = new TvAdaptivePlaybackFixture(test);
            TvPlaybackActivity.resolverForTest = (id, attempt) -> { assertEquals(ID, id); return media.source(); };
            VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                    .body(ResponseBody.create(new byte[0], null)).build()).build();
            TvAccounts.transportForTest = (TvAccounts.HistoryFixtureTransport) (uri, headers, body, limit) -> {
                assertEquals("www.youtube.com", uri.getHost());
                return switch (uri.getRawPath()) {
                    case "/tv" -> ok("id=\"base-js\" src=\"/fixture-tv.js\"");
                    case "/fixture-tv.js" -> ok("clientId:\"fixture.apps.googleusercontent.com\",abc:\"fixtureSecret\"");
                    case "/o/oauth2/token" -> ok("{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                    case "/youtubei/v1/browse" -> body.contains("FEhistory") ? ok("""
                         {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                           "gridRenderer":{"items":[{"videoRenderer":{"videoId":"%s","title":"%s",
                           "lengthText":{"simpleText":"0:18"},"publishedTimeText":{"simpleText":"1 day ago"}}}]}}
                         }}}}}
                         """.formatted(ID, TITLE)) : ok("{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                    case "/watch" -> ok("{\"jsUrl\":\"" + SCRIPT + "\"}");
                    case SCRIPT -> ok("{signatureTimestamp:24321,other:1}");
                    case "/youtubei/v1/player" -> {
                        lookups.incrementAndGet();
                        lookup.countDown();
                        if (hold) awaitLateReply();
                        lookupReturned.countDown();
                        yield ok("{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"" + ID
                                + "\"},\"playbackTracking\":{\"videostatsWatchtimeUrl\":{\"baseUrl\":\"https://s.youtube.com/api/stats/watchtime?ei=one&vm=two&of=three\"}}}");
                    }
                    case "/api/stats/playback" -> {
                        starts.incrementAndGet();
                        start.countDown();
                        if (holdStart) awaitLateReply();
                        startReturned.countDown();
                        yield new TvYouTubeAuth.Reply(204, "");
                    }
                    case "/api/stats/watchtime" -> {
                        var route = android.net.Uri.parse(uri.toASCIIString());
                        ranges.add(new double[]{Double.parseDouble(route.getQueryParameter("st")),
                                Double.parseDouble(route.getQueryParameter("et"))});
                        progress.incrementAndGet();
                        tail.countDown();
                        if (holdTail) release.await(9, TimeUnit.SECONDS);
                        yield new TvYouTubeAuth.Reply(204, "");
                    }
                    default -> throw new AssertionError("Unexpected synthetic provider route");
                };
            };
        }
        private void awaitLateReply() {
            // Deliver the synthetic reply even when shutdown interrupts the reporting worker.
            long deadline = SystemClock.elapsedRealtime() + 9000;
            while (release.getCount() != 0) {
                try { assertTrue(release.await(deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS)); }
                catch (InterruptedException ignored) { /* Cancellation must travel through the operation guard. */ }
            }
        }
        @Override public void close() throws Exception {
            release.countDown();
            try {
                TvAccounts.WORKER.submit(() -> {
                    if (seed.load().accounts().stream().anyMatch(a -> a.id().equals(saved.id()))) seed.signOut(saved.id());
                    return null;
                }).get(8, TimeUnit.SECONDS);
            } finally {
                TvPlaybackActivity.resolverForTest = null;
                TvAccounts.transportForTest = null;
                VideoThumbnails.httpForTest = null;
                context.getSharedPreferences("tv-history-reporting", Context.MODE_PRIVATE).edit().clear().commit();
                media.close();
            }
        }
    }
    private static TvYouTubeAuth.Reply ok(String body) { return new TvYouTubeAuth.Reply(200, body); }
}
