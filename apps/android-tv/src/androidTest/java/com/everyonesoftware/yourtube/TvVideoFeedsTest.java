package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class TvVideoFeedsTest {
    private static final String BRAND = "fixture-brand-route";
    private static final String HISTORY = "A recently watched fixture";
    private static final String SECOND = "A second watched fixture";
    private static final String SUBSCRIPTION = "An aggregate subscription fixture";
    private static final String GRID = """
            {"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
              {"videoRenderer":{"videoId":"fixture0004","title":"%s","shortBylineText":"Fixture Channel",
                 "thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":42}}]}},
              {"videoRenderer":{"videoId":"fixture0005","title":"%s"}},
              {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-cursor"}}}}
            ]}}}}
            """;
    private static final String SUBSCRIPTION_NAV = """
            {"tvSecondaryNavRenderer":{"sections":[{"tvSecondaryNavSectionRenderer":{"tabs":[
              {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},"content":%s}},
              {"tabRenderer":{"title":"Decoy channel","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},"content":%s}}
            ]}}]}}
            """;

    @Test public void privateFeedsReadOnePagePreserveRowsAndReturnFocus() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        var seed = new TvAccounts(root, alias, new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var refresh = new AtomicInteger();
        var home = new AtomicInteger();
        var history = new AtomicInteger();
        var subscriptions = new AtomicInteger();
        var plays = new AtomicInteger();
        var oldVisit = new HeldReply();
        var signingOut = new HeldReply();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> {
                assertTrue(stored(root, alias).optBoolean("refreshing"));
                assertEquals(1, refresh.incrementAndGet());
                yield reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            }
            case "/youtubei/v1/browse" -> {
                assertFalse(stored(root, alias).optBoolean("refreshing"));
                assertEquals("fixture-rotated", stored(root, alias).optString("grant"));
                assertEquals("Bearer fixture-access", headers.get("Authorization"));
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    assertFalse("A feed visit must never crawl continuations", request.has("continuation"));
                    assertEquals(BRAND, request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    yield switch (request.getString("browseId")) {
                        case "default" -> {
                            assertEquals("Only the initial Home visit may browse Home", 1, home.incrementAndGet());
                            yield page("{\"tvSurfaceContentRenderer\":{\"content\":{\"sectionListRenderer\":{\"contents\":[]}}}}");
                        }
                        case "FEhistory" -> switch (history.incrementAndGet()) {
                            case 1 -> page(GRID.formatted(HISTORY, SECOND));
                            case 2 -> reply(503, "{}");
                            case 3 -> oldVisit.answer(page(GRID.formatted("Retired History row", SECOND)));
                            case 4 -> page("{\"tvSurfaceContentRenderer\":{\"content\":{\"gridRenderer\":{\"items\":[]}}}}");
                            default -> throw new AssertionError("Unexpected History request");
                        };
                        case "FEsubscriptions" -> {
                            var all = page(SUBSCRIPTION_NAV.formatted(GRID.formatted(SUBSCRIPTION, "Another upload"),
                                    GRID.formatted("Foreign tab card", "Another foreign card")));
                            yield switch (subscriptions.incrementAndGet()) {
                                case 1, 2 -> all;
                                case 3 -> signingOut.answer(all);
                                default -> throw new AssertionError("Unexpected subscription request");
                            };
                        }
                        default -> throw new AssertionError("Unexpected browse destination");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected feed request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider request outside read-only feeds");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            assertEquals("fixture0005", id);
            plays.incrementAndGet();
            throw new IOException("Synthetic unavailable media");
        };
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Switch accounts. Current YouTube profile: Fixture Brand", false);
            await(scenario, "No recommendations to show yet.", false);
            assertEquals(1, refresh.get());
            assertEquals(1, home.get());
            assertEquals(0, history.get());
            assertEquals(0, subscriptions.get());
            open(scenario, "History");
            await(scenario, HISTORY, false);
            await(scenario, HISTORY + ", Fixture Channel, 42% watched", false);
            assertEquals(1, history.get());
            await(scenario, "Refresh History", true);
            var historyEntry = new View[1];
            scenario.onActivity(activity -> historyEntry[0] = activity.getCurrentFocus());
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Refresh History", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "History", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Refresh History", true);
            scenario.onActivity(activity -> assertSame(historyEntry[0], activity.getCurrentFocus()));
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, HISTORY, true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, SECOND, true);
            View[] origin = new View[1];
            scenario.onActivity(activity -> origin[0] = activity.getCurrentFocus());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            long deadline = SystemClock.elapsedRealtime() + 5_000;
            while (plays.get() == 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
            assertEquals(1, plays.get());
            awaitPlayerRetry();
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, SECOND, true);
            scenario.onActivity(activity -> assertSame(origin[0], activity.getCurrentFocus()));
            assertEquals(1, history.get());
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, HISTORY, true);
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Refresh History", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh History.", false);
            await(scenario, HISTORY, false);
            assertEquals(2, history.get());
            open(scenario, "History"); // Reselecting the current rail item is not another visit.
            assertEquals(2, history.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(oldVisit.entered.await(5, TimeUnit.SECONDS));
            await(scenario, HISTORY, false);
            assertRailLoading(scenario, "History", true);
            assertAbsent(scenario, "Loading History…");
            open(scenario, "Subscriptions");
            await(scenario, SUBSCRIPTION, false);
            assertRailLoading(scenario, "History", false);
            assertAbsent(scenario, "Foreign tab card");
            assertAbsent(scenario, HISTORY);
            assertEquals(1, subscriptions.get());
            assertTrue(oldVisit.cancelled.await(5, TimeUnit.SECONDS));
            open(scenario, "History");
            await(scenario, "No watch history to show yet.", false);
            oldVisit.finish();
            assertAbsent(scenario, "Retired History row");
            assertEquals(4, history.get());

            open(scenario, "Subscriptions");
            await(scenario, SUBSCRIPTION, false);
            open(scenario, "Subscriptions");
            assertTrue(signingOut.entered.await(5, TimeUnit.SECONDS));
            assertRailLoading(scenario, "Subscriptions", true);
            open(scenario, "Switch accounts. Current YouTube profile: Fixture Brand");
            awaitDialog("Fixture Owner\nYouTube profile: Fixture Brand · Active");
            for (int i = 0; i < 3; i++) key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitDialog("Sign out");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitDialog("Cancel");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitDialog("Sign out on this TV");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Connect YouTube in Settings to see your subscriptions.", false);
            assertTrue(signingOut.cancelled.await(5, TimeUnit.SECONDS));
            assertRailLoading(scenario, "Subscriptions", false);
            assertNull(TvAccounts.WORKER.submit(() -> seed.load().active()).get(5, TimeUnit.SECONDS));
            signingOut.finish();
            assertAbsent(scenario, SUBSCRIPTION);
            assertEquals(3, subscriptions.get());
            assertEquals(1, refresh.get());
            assertEquals(1, home.get());
        } finally {
            oldVisit.release.countDown();
            signingOut.release.countDown();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static final class HeldReply {
        final CountDownLatch entered = new CountDownLatch(1), cancelled = new CountDownLatch(1),
                release = new CountDownLatch(1), answered = new CountDownLatch(1);

        TvYouTubeAuth.Reply answer(TvYouTubeAuth.Reply page) throws InterruptedException {
            entered.countDown();
            try { assertTrue(release.await(20, TimeUnit.SECONDS)); }
            catch (InterruptedException retired) {
                cancelled.countDown();
                assertTrue("Simulate an already in-flight reply", release.await(10, TimeUnit.SECONDS));
            }
            answered.countDown();
            return page;
        }

        void finish() throws InterruptedException {
            release.countDown();
            assertTrue(answered.await(5, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
    }

    private static TvYouTubeAuth.Reply page(String content) {
        return reply(200, "{\"contents\":{\"tvBrowseRenderer\":{\"content\":" + content + "}}}");
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }

    private static JSONObject stored(File root, String alias) {
        byte[] bytes = null;
        try {
            bytes = new TvAccountStore(root, alias).load();
            return new JSONArray(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).getJSONObject(0);
        } catch (Exception failure) { throw new AssertionError("Could not inspect fixture storage"); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static void open(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), label, false).requestFocus()));
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static void assertRailLoading(ActivityScenario<LivingRoomActivity> scenario, String label, boolean loading) {
        scenario.onActivity(activity -> {
            var railItem = find(activity.getWindow().getDecorView(), label, false);
            assertNotNull(railItem);
            assertEquals(label + " rail loading border", loading, railItem.getForeground() != null);
        });
    }

    private static void await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        boolean[] found = {false};
        for (int i = 0; i < 80; i++) {
            scenario.onActivity(activity -> found[0] = (!focus || activity.hasWindowFocus())
                    && find(activity.getWindow().getDecorView(), label, focus) != null);
            if (found[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static void awaitPlayerRetry() {
        boolean[] focused = {false};
        var test = InstrumentationRegistry.getInstrumentation();
        for (int i = 0; i < 80; i++) {
            test.runOnMainSync(() -> {
                for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                    if (window.hasWindowFocus() && find(window, "Retry playback", true) != null) focused[0] = true;
                }
            });
            if (focused[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing focused Retry playback action");
    }

    private static void awaitDialog(String label) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        for (int i = 0; i < 80; i++) {
            var root = automation.getRootInActiveWindow();
            if (root != null && root.findAccessibilityNodeInfosByText(label).stream().anyMatch(node -> node.isFocused()
                    && label.contentEquals(node.getText() == null ? "" : node.getText()))) return;
            SystemClock.sleep(75);
        }
        fail("Missing focused dialog action " + label);
    }

    private static void assertAbsent(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertNull(find(activity.getWindow().getDecorView(), label, false)));
    }

    private static View find(View root, String label, boolean focus) {
        if (!root.isShown()) return null;
        if ((!focus || root.isFocused()) && (label.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())
                || root instanceof TextView text && (label.contentEquals(text.getText())
                        || text.getText().toString().startsWith(label + "\n")))) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var match = find(group.getChildAt(i), label, focus);
            if (match != null) return match;
        }
        return null;
    }
}
