package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

public final class TvSubscriptionFiltersTest {
    private static final String FILTER = "Filter subscriptions: ";
    private static final String ALL = "All Subscriptions";
    private static final String CHANNEL = "Same channel name";
    private static final String LOAD = "Load more subscriptions";
    private static final String REFRESH = "Refresh Subscriptions";
    private static final String ALL_NEXT = "all-next";
    private static final String FIRST = "first-reload", SECOND = "second-reload";
    private static final String CHANNEL_NEXT = "channel-next";

    @Test public void remoteFiltersKeepIndependentPagesAndPlayerReturn() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var requests = new CopyOnWriteArrayList<String>();
        var played = new CopyOnWriteArrayList<String>();
        var player = new CountDownLatch(1);
        var pending = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            played.add(id);
            player.countDown();
            throw new IOException("Synthetic unavailable media");
        };
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                try {
                    var request = new JSONObject(body);
                    assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                    assertEquals("fixture-brand-route", request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    assertFalse(request.has("params"));
                    assertNotEquals(request.has("browseId"), request.has("continuation"));
                    String route = request.has("browseId") ? request.getString("browseId") : request.getString("continuation");
                    if ("default".equals(route)) yield reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                    requests.add(route);
                    yield switch (route) {
                        case "FEsubscriptions" -> catalog(requests.indexOf(route) != requests.lastIndexOf(route));
                        case FIRST -> requests.indexOf(FIRST) == requests.lastIndexOf(FIRST)
                                ? page("first-body", video("fixture0102", "First channel upload") + "," + cursor(CHANNEL_NEXT))
                                : reply(503, "{}");
                        case SECOND -> page("second-body", video("fixture0103", "Second channel upload"));
                        case ALL_NEXT -> page("all-body", video("fixture0104", "Another aggregate upload"));
                        case CHANNEL_NEXT -> {
                            if (requests.indexOf(CHANNEL_NEXT) == requests.lastIndexOf(CHANNEL_NEXT)) {
                                pending.countDown();
                                try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                                catch (InterruptedException ignored) {
                                    cancelled.countDown();
                                    assertTrue(release.await(10, TimeUnit.SECONDS));
                                }
                                yield page("first-body", video("fixture0199", "Retired channel upload"));
                            }
                            yield reply(200, """
                                    {"onResponseReceivedActions":[
                                      {"appendContinuationItemsAction":{"targetId":"second-body","continuationItems":[%s]}},
                                      {"appendContinuationItemsAction":{"targetId":"first-body","continuationItems":[%s,%s]}}
                                    ]}
                                    """.formatted(video("fixture0198", "Foreign channel upload"),
                                            video("fixture0105", "Another first channel upload"), cursor(FIRST)));
                        }
                        default -> throw new AssertionError("Unexpected route");
                    };
                } catch (org.json.JSONException error) { throw new AssertionError("Unexpected request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await("No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(REFRESH, true);
            await("Aggregate upload", false);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, FILTER + ALL);
            choose(FILTER + ALL, 1, FILTER + CHANNEL);
            await("First channel upload", false);
            absent("Aggregate upload", "Second channel upload");
            move(KeyEvent.KEYCODE_DPAD_LEFT, REFRESH);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Couldn’t refresh subscriptions.", false);
            await("First channel upload", false);
            move(KeyEvent.KEYCODE_DPAD_DOWN, "First channel upload");
            move(KeyEvent.KEYCODE_DPAD_DOWN, LOAD);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(pending.await(5, TimeUnit.SECONDS));
            move(KeyEvent.KEYCODE_DPAD_UP, "First channel upload");
            move(KeyEvent.KEYCODE_DPAD_UP, REFRESH);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, FILTER + CHANNEL);
            choose(FILTER + CHANNEL, 1, FILTER + CHANNEL);
            await("Second channel upload", false);
            assertTrue("Changing filters must cancel the old read", cancelled.await(5, TimeUnit.SECONDS));
            release.countDown();
            absent("Retired channel upload", "First channel upload", LOAD);
            choose(FILTER + CHANNEL, -2, FILTER + ALL);
            await("Aggregate upload", false);
            move(KeyEvent.KEYCODE_DPAD_DOWN, "Aggregate upload");
            move(KeyEvent.KEYCODE_DPAD_DOWN, LOAD);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            View appended = await("Another aggregate upload", true);
            activateCard(scenario, appended);
            assertTrue("Aggregate card did not reach the playback resolver", player.await(5, TimeUnit.SECONDS));
            await("Retry playback", true);
            key(KeyEvent.KEYCODE_BACK);
            assertSame(appended, await("Another aggregate upload", true));
            move(KeyEvent.KEYCODE_DPAD_UP, "Aggregate upload");
            move(KeyEvent.KEYCODE_DPAD_UP, REFRESH);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, FILTER + ALL);
            choose(FILTER + ALL, 1, FILTER + CHANNEL);
            await("First channel upload", false);
            move(KeyEvent.KEYCODE_DPAD_DOWN, "First channel upload");
            move(KeyEvent.KEYCODE_DPAD_DOWN, LOAD);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            View channelAppended = await("Another first channel upload", true);
            absent("Retired channel upload", "Another aggregate upload", "Second channel upload", "Foreign channel upload", LOAD);
            activateCard(scenario, channelAppended);
            await("Retry playback", true);
            key(KeyEvent.KEYCODE_BACK);
            assertSame(channelAppended, await("Another first channel upload", true));
            assertEquals(List.of("fixture0104", "fixture0105"), played);

            move(KeyEvent.KEYCODE_DPAD_UP, "First channel upload");
            move(KeyEvent.KEYCODE_DPAD_UP, REFRESH);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, FILTER + CHANNEL);
            choose(FILTER + CHANNEL, -1, FILTER + ALL);
            move(KeyEvent.KEYCODE_DPAD_LEFT, REFRESH);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Refreshed aggregate upload", false);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, FILTER + ALL);
            choose(FILTER + ALL, 2, FILTER + CHANNEL);
            await("Another first channel upload", false);
            absent("Second channel upload", "Refreshed aggregate upload", LOAD);
            assertEquals(List.of("FEsubscriptions", FIRST, FIRST, CHANNEL_NEXT, SECOND, ALL_NEXT, CHANNEL_NEXT, "FEsubscriptions"), requests);
        } finally {
            release.countDown();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static TvYouTubeAuth.Reply catalog(boolean refreshed) {
        return reply(200, """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[
                  {"tvSecondaryNavSectionRenderer":{"tabs":[
                    {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                      "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"targetId":"all-body","items":[%s]}}}}}},
                    %s,%s
                  ]}}
                ]}}}}}
                """.formatted(video("fixture0101", refreshed ? "Refreshed aggregate upload" : "Aggregate upload")
                        + "," + cursor(ALL_NEXT), tab(refreshed ? SECOND : FIRST), tab(refreshed ? FIRST : SECOND)));
    }

    private static String tab(String reload) {
        return """
                {"tabRenderer":{"title":"%s","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions","params":"not-the-route"}},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"%s"}}}}}}
                """.formatted(CHANNEL, reload);
    }

    private static TvYouTubeAuth.Reply page(String target, String rows) {
        return reply(200, """
                {"onResponseReceivedActions":[{"appendContinuationItemsAction":{"targetId":"%s","continuationItems":[%s]}}]}
                """.formatted(target, rows));
    }

    private static String video(String id, String title) {
        return "{\"videoRenderer\":{\"videoId\":\"" + id + "\",\"title\":\"" + title + "\"}}";
    }

    private static String cursor(String token) {
        return "{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"" + token + "\"}}}}";
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }
    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static void activateCard(ActivityScenario<LivingRoomActivity> scenario, View card) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long down = SystemClock.uptimeMillis();
        assertTrue("D-pad Center down was not injected", automation.injectInputEvent(center(down, KeyEvent.ACTION_DOWN), true));
        try {
            scenario.onActivity(activity -> assertTrue("D-pad Center down did not press the exact card",
                    card.isPressed() && card.isFocused() && card.hasWindowFocus()));
        } finally {
            assertTrue("D-pad Center up was not injected", automation.injectInputEvent(center(down, KeyEvent.ACTION_UP), true));
        }
    }

    private static KeyEvent center(long down, int action) {
        return new KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD);
    }

    private static void move(int code, String label) { key(code); await(label, true); }

    private static void choose(String from, int steps, String to) {
        await(from, true);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        await("Subscription channels", false);
        for (int i = 0; i < Math.abs(steps); i++) key(steps < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        await(to, true);
    }

    private static View await(String label, boolean focus) {
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            View found = visible(label, focus);
            if (found != null) return found;
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static void absent(String... labels) {
        for (String label : labels) assertNull(label, visible(label, false));
    }

    private static View visible(String label, boolean focus) {
        View[] result = {null};
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.hasWindowFocus()) continue;
                result[0] = find(root, label, focus);
                if (result[0] != null) break;
            }
        });
        return result[0];
    }

    private static View find(View view, String label, boolean focus) {
        if (!view.isShown()) return null;
        if ((!focus || view.isFocused()) && (label.equals(view.getContentDescription())
                || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View result = find(group.getChildAt(i), label, focus);
            if (result != null) return result;
        }
        return null;
    }
}
