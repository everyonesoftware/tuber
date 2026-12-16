package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

public final class TvSubscriptionsPagingTest {
    private static final String BRAND = "fixture-brand-route";
    private static final String LOAD = "Load more subscriptions";
    private static final String RETRY = "Couldn’t load more subscriptions. Press Down on the last row to retry.";
    private static final String ORIGINAL = "Original upload";
    private static final String APPENDED = "Another upload";
    private static final String ALL = "All Subscriptions";
    private static final String NEXT = "fixture-subscriptions-next";
    private static final String NEXT_TWO = "fixture-subscriptions-next-two";
    private static final String TARGET = "fixture-subscriptions-body";

    @Test public void remotePagingRetriesAndPreservesCardsUntilSuccessfulRefresh() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var requests = new AtomicInteger();
        var appendEntered = new CountDownLatch(1);
        var failAppend = new CountDownLatch(1);
        var playerEntered = new CountDownLatch(1);
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            assertEquals("fixture0002", id);
            playerEntered.countDown();
            throw new IOException("Synthetic unavailable media");
        };
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    assertEquals(BRAND, request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    if ("default".equals(request.optString("browseId"))) {
                        assertFalse(request.has("continuation"));
                        yield reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                    }
                    int number = requests.incrementAndGet();
                    boolean append = number == 2 || number == 4 || number == 5 || number == 7;
                    assertEquals(append, request.has("continuation"));
                    assertEquals(!append, request.has("browseId"));
                    assertFalse(request.has("params"));
                    assertEquals(append ? (number == 5 ? NEXT_TWO : NEXT) : "FEsubscriptions",
                            request.getString(append ? "continuation" : "browseId"));
                    yield switch (number) {
                        case 1 -> firstPage(video("fixture0001", ORIGINAL) + "," + cursor(NEXT));
                        case 2 -> {
                            appendEntered.countDown();
                            assertTrue(failAppend.await(10, TimeUnit.SECONDS));
                            yield reply(503, "{}");
                        }
                        case 3 -> reply(503, "{}");
                        case 4 -> actionPage(cursor(NEXT_TWO));
                        case 5 -> actionPage(video("fixture0001", "Duplicate upload") + ","
                                + video("fixture0002", APPENDED) + "," + cursor(NEXT));
                        case 6 -> firstPage(video("fixture0003", "Refreshed Subscriptions row") + "," + cursor(NEXT));
                        case 7 -> actionPage(video("fixture0004", "After refresh"));
                        default -> throw new AssertionError("Unexpected Subscriptions request");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected Subscriptions request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, ALL, false);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            View original = await(scenario, ORIGINAL, false);
            assertEquals("Subscriptions must not page automatically", 1, requests.get());
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ORIGINAL);
            absent(scenario, "Channel-only upload");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertTrue("Subscriptions continuation did not dispatch", appendEntered.await(5, TimeUnit.SECONDS));
            assertSame(original, await(scenario, ORIGINAL, true));
            scenario.onActivity(activity -> assertNotNull("The focused tile shows the loading border", original.getForeground()));
            absent(scenario, LOAD, "Back to Home");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertEquals("A held page must not dispatch again", 2, requests.get());
            failAppend.countDown();
            await(scenario, RETRY, false);
            assertSame(original, await(scenario, ORIGINAL, false));
            assertEquals(2, requests.get());

            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh subscriptions.", false);
            assertSame(original, await(scenario, ORIGINAL, false));
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ORIGINAL);
            assertEquals("Neither failure may automatically retry the continuation", 3, requests.get());
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitPageSettled(scenario, original, requests, 4);
            assertEquals(4, requests.get());
            assertSame(original, await(scenario, ORIGINAL, false));

            key(KeyEvent.KEYCODE_DPAD_DOWN);
            View appended = await(scenario, APPENDED, true);
            assertSame(original, await(scenario, ORIGINAL, false));
            absent(scenario, "Duplicate upload", "Foreign Subscriptions row", LOAD, RETRY);
            assertEquals("Returning a consumed cursor ends paging", 5, requests.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("The appended card must launch the player", playerEntered.await(5, TimeUnit.SECONDS));
            awaitPlaybackWindow();
            key(KeyEvent.KEYCODE_BACK);
            assertSame("Player Back must restore the exact appended card", appended, await(scenario, APPENDED, true));
            assertEquals("Player return must not reload the visit", 5, requests.get());

            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, ORIGINAL);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Refreshed Subscriptions row", false);
            absent(scenario, ORIGINAL, APPENDED);
            await(scenario, "Subscriptions", true);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, "Refreshed Subscriptions row");
            absent(scenario, "Channel-only upload");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "After refresh", true);
            absent(scenario, LOAD, RETRY);
            assertEquals(7, requests.get());
        } finally {
            failAppend.countDown();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void leavingSubscriptionsRetiresAHeldContinuationBeforeReentry() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var answered = new CountDownLatch(1);
        var requests = new AtomicInteger();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    if ("default".equals(request.optString("browseId"))) {
                        yield reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                    }
                    assertEquals(BRAND, request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    assertFalse(request.has("params"));
                    yield switch (requests.incrementAndGet()) {
                        case 1 -> {
                            assertEquals("FEsubscriptions", request.getString("browseId"));
                            assertFalse(request.has("continuation"));
                            yield firstPage(video("fixture0001", ORIGINAL) + "," + cursor(NEXT));
                        }
                        case 2 -> {
                            assertEquals(NEXT, request.getString("continuation"));
                            assertFalse(request.has("browseId"));
                            entered.countDown();
                            try { assertTrue(release.await(20, TimeUnit.SECONDS)); }
                            catch (InterruptedException retired) {
                                cancelled.countDown();
                                assertTrue(release.await(10, TimeUnit.SECONDS));
                            }
                            answered.countDown();
                            yield actionPage(video("fixture0002", "Retired Subscriptions row") + "," + cursor(NEXT_TWO));
                        }
                        case 3 -> {
                            assertEquals("FEsubscriptions", request.getString("browseId"));
                            assertFalse(request.has("continuation"));
                            yield firstPage(video("fixture0003", "New Subscriptions visit"));
                        }
                        default -> throw new AssertionError("Unexpected Subscriptions request");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected Subscriptions request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, ALL, false);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            await(scenario, ORIGINAL, false);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, ORIGINAL);
            absent(scenario, "Channel-only upload");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertTrue("Subscriptions continuation did not dispatch", entered.await(5, TimeUnit.SECONDS));
            await(scenario, ORIGINAL, true);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, "Search");
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, "Home");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "No recommendations to show yet.", false);
            assertTrue("Retired Subscriptions continuation was not cancelled", cancelled.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "New Subscriptions visit", false);
            release.countDown();
            assertTrue(answered.await(5, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            absent(scenario, ORIGINAL, "Retired Subscriptions row", LOAD, RETRY);
            assertEquals(3, requests.get());
        } finally {
            release.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static void awaitPageSettled(ActivityScenario<LivingRoomActivity> scenario, View card,
                                         AtomicInteger requests, int total) {
        var settled = new java.util.concurrent.atomic.AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        do {
            scenario.onActivity(activity -> settled.set(requests.get() == total && card.getForeground() == null));
            if (settled.get()) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Page did not settle");
    }

    private static TvYouTubeAuth.Reply firstPage(String rows) {
        return reply(200, """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[
                  {"tvSecondaryNavSectionRenderer":{"tabs":[
                    {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                      "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"targetId":"%s","items":[%s]}}}}}},
                    {"tabRenderer":{"title":"Channel","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions","params":"fixture-channel-params"}},
                      "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"targetId":"foreign-body","items":[%s]}}}}}}
                  ]}}
                ]}}}}}
                """.formatted(TARGET, rows, video("fixture0098", "Channel-only upload") + "," + cursor("foreign-cursor")));
    }

    private static TvYouTubeAuth.Reply actionPage(String rows) {
        return reply(200, """
                {"onResponseReceivedActions":[
                  {"appendContinuationItemsAction":{"targetId":"foreign-body","continuationItems":[%s]}},
                  {"reloadContinuationItemsCommand":{"targetId":"%s","slot":"RELOAD_CONTINUATION_SLOT_BODY",
                    "continuationItems":[%s]}}
                ]}
                """.formatted(video("fixture0099", "Foreign Subscriptions row"), TARGET, rows));
    }

    private static String video(String id, String title) {
        return "{\"videoRenderer\":{\"videoId\":\"" + id + "\",\"title\":\"" + title + "\"}}";
    }

    private static String cursor(String token) {
        return "{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"" + token + "\"}}}}";
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }
    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static void move(ActivityScenario<LivingRoomActivity> scenario, int code, String label) {
        key(code);
        await(scenario, label, true);
    }

    private static void awaitPlaybackWindow() {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        boolean[] ready = {false};
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            instrumentation.runOnMainSync(() -> ready[0] = WindowInspector.getGlobalWindowViews().stream()
                    .anyMatch(root -> root.hasWindowFocus() && find(root, "Retry playback", false) != null));
            if (ready[0]) return;
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Playback window never gained focus with the fixture recovery controls");
    }

    private static View await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        View[] found = {null};
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                if (!focus || decor.hasWindowFocus()) found[0] = find(decor, label, focus);
            });
            if (found[0] != null) return found[0];
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static void absent(ActivityScenario<LivingRoomActivity> scenario, String... labels) {
        scenario.onActivity(activity -> {
            for (String label : labels) assertNull(label, find(activity.getWindow().getDecorView(), label, false));
        });
    }

    private static View find(View view, String label, boolean focus) {
        if (!view.isShown()) return null;
        if ((!focus || view.isFocused()) && (label.equals(view.getContentDescription())
                || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = find(group.getChildAt(i), label, focus);
            if (found != null) return found;
        }
        return null;
    }
}
