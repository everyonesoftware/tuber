package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

public final class TvHistoryPagingTest {
    private static final String BRAND = "fixture-brand-route";
    private static final String LOAD = "Load older videos";
    private static final String RETRY = "Retry loading older videos";
    private static final String ORIGINAL = "Originally watched";
    private static final String APPENDED = "Previously watched";
    private static final String SEARCH = "Search loaded History";
    private static final String NEXT = "fixture-history-next";
    private static final String NEXT_TWO = "fixture-history-next-two";
    private static final String TARGET = "fixture-history-body";

    @Test public void remotePagingRetriesAndPreservesCardsUntilSuccessfulRefresh() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var requests = new AtomicInteger();
        var appendEntered = new CountDownLatch(1);
        var failAppend = new CountDownLatch(1);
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
                    assertEquals(append ? (number == 5 ? NEXT_TWO : NEXT) : "FEhistory",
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
                        case 5 -> actionPage(video("fixture0001", "Duplicate watched") + ","
                                + video("fixture0002", APPENDED) + "," + cursor(NEXT));
                        case 6 -> firstPage(video("fixture0003", "Refreshed History row") + "," + cursor(NEXT));
                        case 7 -> actionPage(video("fixture0004", "After refresh"));
                        default -> throw new AssertionError("Unexpected History request");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected History request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "History", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "History", true);
            View original = await(scenario, ORIGINAL, false);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, SEARCH);
            assertEquals("History must not page automatically", 1, requests.get());
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, ORIGINAL);
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, LOAD);
            scenario.onActivity(activity -> {
                View focused = activity.getCurrentFocus();
                var visible = new Rect();
                assertTrue(focused.getGlobalVisibleRect(visible));
                assertEquals("The footer must scroll fully into view", focused.getHeight(), visible.height());
            });
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("History continuation did not dispatch", appendEntered.await(5, TimeUnit.SECONDS));
            await(scenario, "Loading older videos…", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertEquals("A held page must not dispatch again", 2, requests.get());
            failAppend.countDown();
            await(scenario, RETRY, true);
            assertSame(original, await(scenario, ORIGINAL, false));
            assertEquals(2, requests.get());

            move(scenario, KeyEvent.KEYCODE_DPAD_UP, ORIGINAL);
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, SEARCH);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, "History");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh History.", false);
            assertSame(original, await(scenario, ORIGINAL, false));
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, SEARCH);
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, ORIGINAL);
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, RETRY);
            assertEquals("Neither failure may automatically retry the continuation", 3, requests.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, LOAD, true);
            assertEquals(4, requests.get());
            assertSame(original, await(scenario, ORIGINAL, false));

            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, APPENDED, true);
            assertSame(original, await(scenario, ORIGINAL, false));
            absent(scenario, "Duplicate watched", "Foreign History row", LOAD, RETRY);
            assertEquals("Returning a consumed cursor ends paging", 5, requests.get());

            move(scenario, KeyEvent.KEYCODE_DPAD_UP, ORIGINAL);
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, SEARCH);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, "History");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Refreshed History row", false);
            absent(scenario, ORIGINAL, APPENDED);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, SEARCH);
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, "Refreshed History row");
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, LOAD);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "After refresh", true);
            absent(scenario, LOAD, RETRY);
            assertEquals(7, requests.get());
        } finally {
            failAppend.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void leavingHistoryRetiresAHeldContinuationBeforeReentry() throws Exception {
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
                    yield switch (requests.incrementAndGet()) {
                        case 1 -> firstPage(video("fixture0001", ORIGINAL) + "," + cursor(NEXT));
                        case 2 -> {
                            assertEquals(NEXT, request.getString("continuation"));
                            entered.countDown();
                            try { assertTrue(release.await(20, TimeUnit.SECONDS)); }
                            catch (InterruptedException retired) {
                                cancelled.countDown();
                                assertTrue(release.await(10, TimeUnit.SECONDS));
                            }
                            answered.countDown();
                            yield actionPage(video("fixture0002", "Retired History row") + "," + cursor(NEXT_TWO));
                        }
                        case 3 -> {
                            assertEquals("FEhistory", request.getString("browseId"));
                            assertFalse(request.has("continuation"));
                            yield firstPage(video("fixture0003", "New History visit"));
                        }
                        default -> throw new AssertionError("Unexpected History request");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected History request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "History", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, ORIGINAL, false);
            move(scenario, KeyEvent.KEYCODE_DPAD_RIGHT, SEARCH);
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, ORIGINAL);
            move(scenario, KeyEvent.KEYCODE_DPAD_DOWN, LOAD);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("History continuation did not dispatch", entered.await(5, TimeUnit.SECONDS));
            await(scenario, "Loading older videos…", true);
            move(scenario, KeyEvent.KEYCODE_DPAD_LEFT, "History");
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, "Subscriptions");
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, "Search");
            move(scenario, KeyEvent.KEYCODE_DPAD_UP, "Home");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "No recommendations to show yet.", false);
            assertTrue("Retired History continuation was not cancelled", cancelled.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "History", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "New History visit", false);
            release.countDown();
            assertTrue(answered.await(5, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            absent(scenario, ORIGINAL, "Retired History row", LOAD, RETRY);
            assertEquals(3, requests.get());
        } finally {
            release.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static TvYouTubeAuth.Reply firstPage(String rows) {
        return reply(200, """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                  "gridRenderer":{"targetId":"%s","items":[%s]}
                }}}}}}
                """.formatted(TARGET, rows));
    }

    private static TvYouTubeAuth.Reply actionPage(String rows) {
        return reply(200, """
                {"onResponseReceivedActions":[
                  {"appendContinuationItemsAction":{"targetId":"foreign-body","continuationItems":[%s]}},
                  {"reloadContinuationItemsCommand":{"targetId":"%s","slot":"RELOAD_CONTINUATION_SLOT_BODY",
                    "continuationItems":[%s]}}
                ]}
                """.formatted(video("fixture0099", "Foreign History row"), TARGET, rows));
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
