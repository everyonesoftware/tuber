package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.Switch;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.net.URI;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true)
                .putString("mode:sponsor", "AUTO").commit();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, a -> player(a) != null && player(a).getCurrentPosition() >= 5000 && actionVisible(a),
                    "native skip with Undo");
            scenario.onActivity(a -> {
                Button action = tagged(a, "sponsorBlockAction");
                assertEquals("Undo", action.getText().toString());
                action.performClick();
            });
            await(scenario, a -> player(a).isPlaying() && player(a).getCurrentPosition() > 700
                    && player(a).getCurrentPosition() < 4000, "native playback in restored range");
            assertEquals(1, lookups.get());
        }
    }

    @Test public void defaultAskWaitsForClickAndSkipsOnTheSamePlayer() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true).commit();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, a -> player(a) != null && player(a).isPlaying() && player(a).getCurrentPosition() > 300
                    && actionVisible(a), "Ask visible during native playback");
            var owned = new AtomicReference<Player>();
            scenario.onActivity(a -> {
                owned.set(player(a));
                assertTrue(player(a).getCurrentPosition() < 5000);
                Button action = tagged(a, "sponsorBlockAction");
                assertEquals("Skip", action.getText().toString());
                action.performClick();
            });
            await(scenario, a -> player(a) == owned.get() && player(a).isPlaying() && player(a).getCurrentPosition() >= 5000,
                    "native skip after explicit click");
            assertEquals(1, lookups.get());
            assertEquals("[\"sponsor\"]", categories.get());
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
            scenario.onActivity(a -> assertEquals("Skip", ((Button) tagged(a, "sponsorBlockAction")).getText().toString()));
        }
    }

    @Test public void committedScrubClearsUndoButCanceledScrubDoesNot() throws Exception {
        seedHome();
        context.getSharedPreferences("sponsor_block", 0).edit().putBoolean("enabled", true)
                .putString("mode:sponsor", "AUTO").commit();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openVideo(scenario);
            await(scenario, a -> player(a) != null && player(a).getCurrentPosition() >= 5000 && actionVisible(a),
                    "native skip with Undo");
            scenario.onActivity(a -> {
                Player owned = player(a);
                owned.pause();
                Button action = tagged(a, "sponsorBlockAction");
                assertEquals("Undo", action.getText().toString());
                View seek = tagged(a, "playerSeek");
                assertTrue(seek.isShown());
                scrub(seek, MotionEvent.ACTION_CANCEL);
                assertTrue("Canceled scrub must retain Undo", actionVisible(a));
                long before = owned.getCurrentPosition();
                scrub(seek, MotionEvent.ACTION_UP);
                assertTrue("Scrub must actually move the same native player", owned.getCurrentPosition() > before + 500);
                assertFalse("A newer scrub must retire the old Undo", actionVisible(a));
            });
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
