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
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class TvHomePagingTest {
    @Before public void isolateWatchLookups() { VideoPublicationDates.httpForTest = TvHomeTest.noDateReplies(); }
    @After public void resetWatchLookups() { VideoPublicationDates.httpForTest = null; }

    @Test public void bottomActionRetriesAndAppendsWithoutDuplicateVideosOrCursorLoops() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(5, TimeUnit.SECONDS).active();
        var requests = new AtomicInteger();
        var shelfRequests = new AtomicInteger();
        var shelfEntered = new CountDownLatch(1);
        var releaseShelf = new CountDownLatch(1);
        var appendEntered = new CountDownLatch(1);
        var releaseAppend = new CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                if (body.contains("\"continuation\":\"fixture-shelf\"")) {
                    assertEquals(1, shelfRequests.incrementAndGet());
                    shelfEntered.countDown();
                    assertTrue(releaseShelf.await(15, TimeUnit.SECONDS));
                    yield reply(200, """
                            {"continuationContents":{"horizontalListContinuation":{"items":[
                              {"videoRenderer":{"videoId":"fixture0001","title":"Duplicate shelf video"}},
                              {"videoRenderer":{"videoId":"fixture0030","title":"Appended shelf video"}},
                              %s
                            ]}}}
                            """.formatted(cursor("fixture-shelf")));
                }
                int number = requests.incrementAndGet();
                boolean append = number == 2 || number == 4 || number == 5;
                try {
                    var request = new JSONObject(body);
                    assertEquals("fixture-brand-route", request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    assertEquals(append, request.has("continuation"));
                    assertEquals(!append, request.has("browseId"));
                    assertEquals(append ? (number == 5 ? "fixture-next-two" : "fixture-next") : "default",
                            request.getString(append ? "continuation" : "browseId"));
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected Home request shape"); }
                yield switch (number) {
                    case 1 -> reply(200, firstPage("Original recommendation", true));
                    case 2, 3 -> reply(503, "{}");
                    case 4 -> reply(200, """
                            {"continuationContents":{"sectionListContinuation":{"contents":[%s]}}}
                            """.formatted(cursor("fixture-next-two")));
                    case 5 -> {
                        appendEntered.countDown();
                        assertTrue(releaseAppend.await(15, TimeUnit.SECONDS));
                        yield reply(200, """
                            {"continuationContents":{"sectionListContinuation":{"contents":[
                              {"videoRenderer":{"videoId":"fixture0001","title":"Duplicate recommendation"}},
                              {"videoRenderer":{"videoId":"fixture0002","title":"Appended recommendation"}},
                              %s
                            ]}}}
                            """.formatted(cursor("fixture-next")));
                    }
                    case 6 -> reply(200, firstPage("Refreshed recommendation", false));
                    default -> throw new AssertionError("Unexpected additional Home request");
                };
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            View original = await(scenario, "Original recommendation", false);
            assertEquals("No page before reaching the end", 1, requests.get());
            absent(scenario, "Load more recommendations");
            await(scenario, "Home", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Original recommendation", true);
            assertEquals(0, shelfRequests.get());
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            assertTrue("Right at the row edge should load shelf videos", shelfEntered.await(5, TimeUnit.SECONDS));
            assertPagingBorderMoves(scenario, original);
            releaseShelf.countDown();
            await(scenario, "Appended shelf video", true);
            absent(scenario, "Duplicate shelf video");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Appended shelf video", true);
            assertEquals(1, shelfRequests.get());
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Original recommendation", true);
            scrollToLastShelf(scenario, requests, 1);
            assertEquals("Reaching the last row must not request another page", 1, requests.get());
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "Retry loading recommendations", false);
            await(scenario, "Shelf 5 recommendation", true);
            downTo(scenario, "Retry loading recommendations");
            assertFocusedActionFullyVisible(scenario);
            assertSame(original, await(scenario, "Original recommendation", false));
            assertEquals("Failed append must not retry on its own", 2, requests.get());

            upTo(scenario, "Shelf 5 recommendation");
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            downToSettings(scenario);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Settings", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Back to Home", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Settings", true);
            upTo(scenario, "Playlists");
            upTo(scenario, "Likes");
            upTo(scenario, "History");
            upTo(scenario, "Subscriptions");
            upTo(scenario, "Search");
            upTo(scenario, "Home");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh recommendations.", false);
            await(scenario, "Home", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            assertSame(original, await(scenario, "Original recommendation", true));
            scrollToLastShelf(scenario, requests, 3);
            downTo(scenario, "Retry loading recommendations");
            assertEquals(3, requests.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Shelf 5 recommendation", true);
            awaitCount(requests, 4);
            awaitAbsent(scenario, "Loading more recommendations…");
            assertEquals(4, requests.get());
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertTrue("Another Down should continue after an empty page", appendEntered.await(5, TimeUnit.SECONDS));
            var last = await(scenario, "Shelf 5 recommendation", true);
            assertPagingBorderMoves(scenario, last);
            releaseAppend.countDown();
            await(scenario, "Appended recommendation", true);
            scenario.onActivity(activity -> assertNull("Paging border must clear after append", last.getForeground()));
            assertSame(original, await(scenario, "Original recommendation", false));
            absent(scenario, "Duplicate recommendation");
            absent(scenario, "Load more recommendations");
            absent(scenario, "Retry loading recommendations");
            downTo(scenario, "Appended recommendation");
            assertEquals("A returned, already used cursor must terminate paging", 5, requests.get());

            upTo(scenario, "Shelf 5 recommendation");
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Refreshed recommendation", false);
            await(scenario, "Home", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Refreshed recommendation", true);
            absent(scenario, "Original recommendation");
            absent(scenario, "Appended recommendation");
            assertEquals(6, requests.get());
        } finally {
            releaseAppend.countDown();
            releaseShelf.countDown();
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(5, TimeUnit.SECONDS);
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    @Test public void leavingHomeRetiresHeldPageAndCursorBeforeTheNextVisit() throws Exception {
        assertHeldPageRetired(false);
    }

    @Test public void switchingAccountRetiresHeldPageAndCursor() throws Exception {
        assertHeldPageRetired(true);
    }

    private static void assertHeldPageRetired(boolean switchAccount) throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var fixture = new TvAccountsTest.Fixture();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", fixture);
        TvAccounts.WORKER.submit(() -> {
            var selected = seed.choose(seed.profiles(seed.approve(seed.begin())), 0).active();
            if (switchAccount) {
                fixture.second = true;
                seed.choose(seed.profiles(seed.approve(seed.begin())), 0);
                seed.switchTo(selected.id());
            }
            return null;
        }).get(5, TimeUnit.SECONDS);
        var requests = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                int number = requests.incrementAndGet();
                assertEquals(switchAccount && number == 3 ? null : "fixture-brand-route", headers.get("X-Goog-PageId"));
                switch (number) {
                    case 1 -> { yield reply(200, firstPage("Original recommendation", true)); }
                    case 2 -> {
                        assertTrue(body.contains("\"continuation\":\"fixture-next\""));
                        entered.countDown();
                        try { assertTrue(release.await(60, TimeUnit.SECONDS)); }
                        catch (InterruptedException retired) {
                            cancelled.countDown();
                            assertTrue(release.await(30, TimeUnit.SECONDS));
                        }
                        yield reply(200, """
                                {"continuationContents":{"gridContinuation":{"items":[
                                  {"videoRenderer":{"videoId":"fixture0003","title":"Retired recommendation"}}
                                ]}}}
                                """);
                    }
                    case 3 -> {
                        assertTrue(body.contains("\"browseId\":\"default\""));
                        yield reply(200, firstPage("New visit recommendation", false));
                    }
                    default -> throw new AssertionError("Unexpected additional Home request");
                }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var still = TvHomeTest.withoutAnimations();
             var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Original recommendation", false);
            await(scenario, "Home", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Original recommendation", true);
            scrollToLastShelf(scenario, requests, 1);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertTrue("Continuation did not dispatch", entered.await(5, TimeUnit.SECONDS));
            await(scenario, "Loading more recommendations…", false);
            var last = await(scenario, "Shelf 5 recommendation", true);
            scenario.onActivity(activity -> assertNotNull("Focused video must show the paging border", last.getForeground()));
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertEquals("A pending page cannot dispatch twice", 2, requests.get());
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            scenario.onActivity(activity -> assertNull("The video border must clear when focus leaves", last.getForeground()));
            downToSettings(scenario);
            if (switchAccount) {
                downTo(scenario, "Switch accounts. Current YouTube profile: Fixture Brand");
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitDialogFocus("Fixture Owner\nYouTube profile: Fixture Brand · Active");
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                awaitDialogFocus("Fixture Second\nYouTube profile: Fixture Second");
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await(scenario, "Switch accounts. Current YouTube profile: Fixture Second", true);
            } else {
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await(scenario, "Manage YouTube accounts", false);
            }
            assertTrue("Retiring Home ownership did not cancel the continuation", cancelled.await(5, TimeUnit.SECONDS));
            release.countDown();
            if (!switchAccount) key(KeyEvent.KEYCODE_BACK);
            await(scenario, "New visit recommendation", false);
            absent(scenario, "Retired recommendation");
            absent(scenario, "Load more recommendations");
            assertEquals(3, requests.get());
        } finally {
            release.countDown();
            TvAccounts.WORKER.submit(() -> {
                for (var account : seed.load().accounts()) seed.signOut(account.id());
                return null;
            }).get(5, TimeUnit.SECONDS);
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    private static String firstPage(String title, boolean more) {
        var items = new java.util.ArrayList<String>();
        items.add(shelf(1, title));
        if (more) {
            for (int i = 2; i <= 5; i++) items.add(shelf(i, "Shelf " + i + " recommendation"));
            items.add(cursor("fixture-next"));
        }
        return """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                  "sectionListRenderer":{"contents":[%s]}
                }}}}}}
                """.formatted(String.join(",", items));
    }

    private static String shelf(int index, String title) {
        return """
                {"shelfRenderer":{"title":"Shelf %d","content":{"horizontalListRenderer":{"items":[
                  {"videoRenderer":{"videoId":"fixture00%02d","title":"%s"}}%s
                ]}}}}
                """.formatted(index, index == 1 ? 1 : index + 10, title,
                index == 1 ? "," + cursor("fixture-shelf") : "");
    }

    private static void scrollToLastShelf(ActivityScenario<LivingRoomActivity> scenario, AtomicInteger requests, int before) {
        for (int i = 2; i <= 5; i++) {
            String label = "Shelf " + i + " recommendation";
            downTo(scenario, label);
            if (i == 3) {
                View card = await(scenario, label, true);
                key(KeyEvent.KEYCODE_DPAD_LEFT);
                await(scenario, "Home", true);
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                assertSame("Right from the rail should restore the exact Home card", card, await(scenario, label, true));
            }
            if (i < 5) assertEquals("No continuation before the last shelf", before, requests.get());
        }
    }

    private static String cursor(String token) {
        return "{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"" + token + "\"}}}}";
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }

    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static void downToSettings(ActivityScenario<LivingRoomActivity> scenario) {
        for (String label : new String[]{"Search", "Subscriptions", "History", "Likes", "Playlists", "Settings"}) downTo(scenario, label);
    }

    private static void downTo(ActivityScenario<LivingRoomActivity> scenario, String label) {
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        await(scenario, label, true);
    }

    private static void upTo(ActivityScenario<LivingRoomActivity> scenario, String label) {
        key(KeyEvent.KEYCODE_DPAD_UP);
        await(scenario, label, true);
    }

    private static void assertFocusedActionFullyVisible(ActivityScenario<LivingRoomActivity> scenario) {
        scenario.onActivity(activity -> {
            View focused = activity.getCurrentFocus();
            Rect visible = new Rect();
            assertTrue(focused.getGlobalVisibleRect(visible));
            assertEquals("Paging action must scroll into view", focused.getHeight(), visible.height());
        });
    }

    private static void awaitCount(AtomicInteger count, int expected) {
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        while (count.get() < expected && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
        assertEquals(expected, count.get());
    }

    private static void assertPagingBorderMoves(ActivityScenario<LivingRoomActivity> scenario, View card) {
        var first = new java.util.concurrent.atomic.AtomicReference<android.graphics.Bitmap>();
        scenario.onActivity(activity -> first.set(pagingBorderFrame(card)));
        SystemClock.sleep(300);
        scenario.onActivity(activity -> assertEquals(!android.animation.ValueAnimator.areAnimatorsEnabled(),
                first.get().sameAs(pagingBorderFrame(card))));
    }

    private static android.graphics.Bitmap pagingBorderFrame(View card) {
        var border = card.getForeground();
        assertNotNull("Focused video must show the paging border", border);
        var frame = android.graphics.Bitmap.createBitmap(card.getWidth(), card.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
        border.draw(new android.graphics.Canvas(frame));
        return frame;
    }

    private static void awaitDialogFocus(String label) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        do {
            var root = automation.getRootInActiveWindow();
            if (root != null && root.findAccessibilityNodeInfosByText(label).stream().anyMatch(node -> node.isFocused())) return;
            SystemClock.sleep(75);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Missing focused account-picker row");
    }

    private static View await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        View[] result = {null};
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                if (!focus || decor.hasWindowFocus()) result[0] = find(decor, label, focus);
            });
            if (result[0] != null) return result[0];
            SystemClock.sleep(75);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static void absent(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertNull(label, find(activity.getWindow().getDecorView(), label, false)));
    }

    private static void awaitAbsent(ActivityScenario<LivingRoomActivity> scenario, String label) {
        var hidden = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        do {
            scenario.onActivity(activity -> hidden.set(find(activity.getWindow().getDecorView(), label, false) == null));
            if (hidden.get()) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Still visible: " + label);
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
