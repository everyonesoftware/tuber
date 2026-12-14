package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.lifecycle.Lifecycle;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import com.everyonesoftware.tuber.tv.R;
import java.io.File;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public final class TvCrossVisitResumeTest {
    private static final String ID = "fixture0004";
    private static final String BRAND = "Brand resume fixture, 2:00, 42% watched";
    private static final String OWNER = "Owner resume fixture, 2:00, 42% watched";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private PlayerView activeStage;

    @Test public void backReopensFromSettledNativeSeek() throws Exception {
        try (var fixture = new Fixture(); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var host = history(scenario);
            var card = card(host, BRAND);
            var first = open(card);
            pauseAt(first, 11000);
            back(host, card, first);
            var reopened = open(card);
            assertNotSame(first, reopened);
            advancesFrom(reopened, 11000, "same History card resumes after Back");
            back(host, card, reopened);
            assertEquals("No History refresh on same-profile return", 1, fixture.historyReads.get());
            assertEquals(2, fixture.resolutions.get());
        }
    }

    @Test public void cardFallbackCompletionAndSwitchBackRespectSelectionEpoch() throws Exception {
        try (var fixture = new Fixture(); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var host = history(scenario);
            var brand = card(host, BRAND);
            var first = open(brand);
            advancesFrom(first, 7560, "42% fallback from 18-second native duration, not card duration");
            pauseAt(first, 11000);
            back(host, brand, first);

            fixture.select(scenario, 1);
            var owner = card(host, OWNER);
            var other = open(owner);
            advancesFrom(other, 7560, "owner must not inherit brand's 11-second checkpoint");
            pauseAt(other, 13000);
            back(host, owner, other);

            fixture.select(scenario, 0);
            brand = card(host, BRAND);
            var returned = open(brand);
            advancesFrom(returned, 7560, "switch-back must not revive the retired brand checkpoint or inherit owner's");
            test.runOnMainSync(() -> returned.seekTo(17750));
            await("native playback reaches end", () -> returned.getPlaybackState() == Player.STATE_ENDED);
            back(host, brand, returned);
            var replay = open(brand);
            advancesFrom(replay, 0, "completion overrides the stale 42% on the same card");
            back(host, brand, replay);
            assertEquals(3, fixture.historyReads.get());
            assertEquals(4, fixture.resolutions.get());
        }
    }

    private LivingRoomActivity history(ActivityScenario<LivingRoomActivity> scenario) {
        LivingRoomActivity[] result = {null};
        scenario.onActivity(host -> result[0] = host);
        var host = result[0];
        var history = card(host, "History");
        test.runOnMainSync(() -> assertTrue(history.requestFocus()));
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        return host;
    }

    private View card(LivingRoomActivity host, String label) {
        View[] found = {null};
        await(label, () -> {
            var decor = host.getWindow().getDecorView();
            return decor.hasWindowFocus() && (found[0] = find(decor, label)) != null;
        });
        return found[0];
    }

    private Player open(View card) {
        test.runOnMainSync(() -> assertTrue(card.requestFocus()));
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        Player[] result = {null};
        await("focused player with ready native DASH", () -> {
            for (var root : WindowInspector.getGlobalWindowViews()) {
                if (!root.hasWindowFocus()) continue;
                var view = (PlayerView) root.findViewById(R.id.tv_player);
                if (view == null) continue;
                var player = view.getPlayer();
                if (player != null && player.isPlaying() && player.getDuration() == 18000) {
                    result[0] = player;
                    activeStage = view;
                    return true;
                }
            }
            return false;
        });
        return result[0];
    }

    private void advancesFrom(Player player, long offset, String context) {
        long[] first = {0};
        test.runOnMainSync(() -> first[0] = player.getCurrentPosition());
        assertTrue(context + ": first playing clock " + first[0] + " ms, expected near " + offset + " ms",
                first[0] >= offset - 100 && first[0] < offset + 1200);
        await("native playback advances at least 200 ms: " + context,
                () -> player.isPlaying() && player.getCurrentPosition() >= first[0] + 200);
        test.runOnMainSync(() -> Log.i("TvCrossVisitResume", context + ": first=" + first[0]
                + " ms, advanced=" + player.getCurrentPosition() + " ms"));
    }

    private void pauseAt(Player player, long offset) {
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_MEDIA_PAUSE);
        await("real remote pause", () -> readyPaused(player));
        test.runOnMainSync(() -> player.seekTo(offset));
        await("settled native interior seek at " + offset + " ms", () -> readyPaused(player)
                && Math.abs(player.getCurrentPosition() - offset) <= 100);
        test.runOnMainSync(() -> Log.i("TvCrossVisitResume", "settled paused clock=" + player.getCurrentPosition() + " ms"));
    }

    private static boolean readyPaused(Player player) {
        return player.getPlaybackState() == Player.STATE_READY && !player.getPlayWhenReady();
    }

    private void back(LivingRoomActivity host, View card, Player retired) {
        var retiredStage = activeStage;
        test.runOnMainSync(() -> assertSame(retired, retiredStage.getPlayer()));
        test.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await("remote Back returns focus to the exact launching card and detaches the old player", () -> {
            var decor = host.getWindow().getDecorView();
            return decor.hasWindowFocus() && card.isFocused() && retiredStage.getPlayer() == null;
        });
    }

    private void await(String stage, BooleanSupplier condition) {
        var deadline = SystemClock.uptimeMillis() + 10000;
        boolean[] matched = {false};
        do {
            test.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
            if (matched[0]) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + stage);
    }

    private static View find(View view, String label) {
        if (!view.isShown()) return null;
        if (label.equals(view.getContentDescription()) || view instanceof TextView text && label.contentEquals(text.getText())) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), label);
            if (found != null) return found;
        }
        return null;
    }

    private final class Fixture implements AutoCloseable {
        final TvAccounts seed;
        final TvAccounts.Account saved;
        final TvAdaptivePlaybackFixture media;
        final AtomicInteger historyReads = new AtomicInteger(), resolutions = new AtomicInteger(), unexpected = new AtomicInteger();

        Fixture() throws Exception {
            var context = test.getTargetContext();
            seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                    context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
            saved = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                    .get(10, TimeUnit.SECONDS).active();
            media = new TvAdaptivePlaybackFixture(test);
            TvPlaybackActivity.resolverForTest = (id, attempt) -> {
                assertEquals(ID, id);
                resolutions.incrementAndGet();
                return media.source();
            };
            TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
                case "/tv" -> reply("<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
                case "/s/tv/fixture/base.js" -> reply("clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
                case "/o/oauth2/token" -> reply("{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                case "/youtubei/v1/browse" -> {
                    if (body.contains("\"FEhistory\"")) {
                        var route = headers.get("X-Goog-PageId");
                        assertTrue(route == null || route.equals("fixture-brand-route"));
                        historyReads.incrementAndGet();
                        yield reply("""
                                {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                                  "gridRenderer":{"items":[{"videoRenderer":{"videoId":"%s","title":"%s",
                                     "lengthText":{"simpleText":"2:00"},
                                     "thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":42}}]}}]}
                                }}}}}}
                                """.formatted(ID, route == null ? "Owner resume fixture" : "Brand resume fixture"));
                    }
                    assertTrue("Only a read-only Home or History browse may dispatch", body.contains("\"default\""));
                    yield reply("{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                }
                default -> {
                    unexpected.incrementAndGet();
                    throw new AssertionError("Unexpected provider request in resume fixture");
                }
            };
            VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                    .body(ResponseBody.create(new byte[0], null)).build()).build();
        }

        void select(ActivityScenario<LivingRoomActivity> scenario, int profile) throws Exception {
            scenario.moveToState(Lifecycle.State.CREATED);
            TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(saved.id()), profile)).get(10, TimeUnit.SECONDS);
            scenario.moveToState(Lifecycle.State.RESUMED);
        }

        @Override public void close() throws Exception {
            try {
                TvAccounts.WORKER.submit(() -> seed.signOut(saved.id())).get(10, TimeUnit.SECONDS);
                assertEquals("No unrecognized provider reads or writes", 0, unexpected.get());
            } finally {
                TvPlaybackActivity.resolverForTest = null;
                TvAccounts.transportForTest = null;
                VideoThumbnails.httpForTest = null;
                media.close();
            }
        }
    }

    private static TvYouTubeAuth.Reply reply(String body) { return new TvYouTubeAuth.Reply(200, body); }
}
