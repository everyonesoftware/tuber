package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.InterruptedIOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class TvSearchTest {
    private static final String RESULT = "Fixture video";
    private static final String PAGE = """
            {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
              {"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"fixture0001",
                "title":{"simpleText":"Fixture video"},"longBylineText":{"simpleText":"Fixture channel"},
                "lengthText":{"simpleText":"1:23"}}}]}}
            ]}}}}}
            """;
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();

    private AtomicInteger fixtureGrid(int count) throws Exception {
        var page = new JSONObject(PAGE);
        var videos = page.getJSONObject("contents").getJSONObject("twoColumnSearchResultsRenderer")
                .getJSONObject("primaryContents").getJSONObject("sectionListRenderer").getJSONArray("contents")
                .getJSONObject(0).getJSONObject("itemSectionRenderer").getJSONArray("contents");
        for (int i = 2; i <= count; i++) {
            videos.put(new JSONObject(videos.getJSONObject(0).toString()
                    .replace("fixture0001", String.format(java.util.Locale.ROOT, "fixture%04d", i))
                    .replace(RESULT, RESULT + " " + i)));
        }
        var requests = new AtomicInteger();
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.incrementAndGet();
            return response(chain.request(), 200, page.toString());
        }).build();
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain ->
                response(chain.request(), 404, "{}")).build();
        return requests;
    }

    @Test public void searchResultsUseThreeColumnsWithDirectionalFocus() throws Exception {
        fixtureGrid(5);
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openFromHome(scenario);
            query(scenario, "fixture");
            scenario.onActivity(activity -> ((EditText) activity.getCurrentFocus())
                    .onEditorAction(EditorInfo.IME_ACTION_SEARCH));
            await(scenario, resultLabel(5), false);
            scenario.onActivity(activity -> {
                var root = activity.getWindow().getDecorView();
                var first = find(root, resultLabel(1));
                var second = find(root, resultLabel(2));
                var third = find(root, resultLabel(3));
                var fourth = find(root, resultLabel(4));
                var fifth = find(root, resultLabel(5));
                assertEquals("The first three results must share a grid row", first.getParent().getParent(), third.getParent().getParent());
                assertEquals(first.getParent().getParent(), second.getParent().getParent());
                assertNotEquals("The fourth result must start a new grid row", first.getParent().getParent(), fourth.getParent().getParent());
                assertEquals(fourth.getParent().getParent(), fifth.getParent().getParent());
                assertTrue(first.getWidth() > 0);
                assertEquals("A partial row must not stretch its cards", first.getWidth(), fourth.getWidth());
            });
            await(scenario, "Search videos", true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, resultLabel(1), true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, resultLabel(2), true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, resultLabel(5), true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, resultLabel(4), true);
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, resultLabel(1), true);
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Search videos", true);
        } finally {
            PublicVideoSearch.httpForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    @Test public void editorStaysPinnedWhileTheGridScrolls() throws Exception {
        fixtureGrid(15);
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openTallGrid(scenario);
            Rect pinned = new Rect();
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Search videos")
                    .getGlobalVisibleRect(pinned)));
            focusFourthRow(scenario);
            scenario.onActivity(activity -> {
                var root = activity.getWindow().getDecorView();
                assertFalse("The first result must have scrolled out of view",
                        find(root, resultLabel(1)).getGlobalVisibleRect(new Rect()));
                Rect visible = new Rect();
                assertTrue("The editor must remain visible below the first screen of results",
                        find(root, "Search videos").getGlobalVisibleRect(visible));
                assertEquals("The editor must stay in the same place", pinned, visible);
            });
        } finally {
            PublicVideoSearch.httpForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    @Test public void returningToSearchRestoresTheSameVideoWithoutSubmittingAgain() throws Exception {
        var requests = fixtureGrid(15);
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openTallGrid(scenario);
            focusFourthRow(scenario);
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Search", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, resultLabel(10), true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Search", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, resultLabel(10), true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, resultLabel(11), true);
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Search", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, resultLabel(11), true);
            scenario.onActivity(activity -> {
                var root = activity.getWindow().getDecorView();
                assertEquals("fixture", ((EditText) find(root, "Search videos")).getText().toString());
                assertTrue("The restored video must be in the viewport",
                        find(root, resultLabel(11)).getGlobalVisibleRect(new Rect()));
            });
            assertEquals(1, requests.get());
        } finally {
            PublicVideoSearch.httpForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    private void openTallGrid(ActivityScenario<LivingRoomActivity> scenario) {
        openFromHome(scenario);
        query(scenario, "fixture");
        key(KeyEvent.KEYCODE_ENTER);
        await(scenario, resultLabel(15), false);
    }

    private void focusFourthRow(ActivityScenario<LivingRoomActivity> scenario) {
        for (int index : new int[]{1, 4, 7, 10}) {
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, resultLabel(index), true);
        }
    }

    private static String resultLabel(int index) {
        return RESULT + (index == 1 ? "" : " " + index) + ", Fixture channel, 1:23";
    }

    @Test public void publicSearchRetriesTimeoutAndReturnsToTheLaunchingControl() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            if (!request.url().toString().equals("https://www.youtube.com/youtubei/v1/search")
                    || request.header("Authorization") != null || request.header("Cookie") != null) {
                return response(request, 400, "{}");
            }
            Buffer body = new Buffer();
            request.body().writeTo(body);
            try {
                if (!new JSONObject(body.readUtf8()).getString("query").equals("fixture")) {
                    return response(request, 400, "{}");
                }
            } catch (org.json.JSONException ex) { return response(request, 400, "{}"); }
            if (requests.incrementAndGet() == 1) {
                chain.call().cancel();
                throw new InterruptedIOException();
            }
            return response(request, 200, PAGE);
        }).build();
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain ->
                response(chain.request(), 404, "{}")).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openFromHome(scenario);
            query(scenario, "\u00a0https://youtu.be/fixture0001");
            key(KeyEvent.KEYCODE_ENTER);
            await(scenario, "Enter keywords, not a link.", false);
            assertEquals(0, requests.get());
            query(scenario, " fixture ");
            assertEquals(0, requests.get());
            key(KeyEvent.KEYCODE_ENTER);
            await(scenario, "Retry search", false);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "Retry search", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, RESULT + ", Fixture channel, 1:23", false);
            await(scenario, "Search videos", true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, RESULT + ", Fixture channel, 1:23", true);
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Search", true);
            assertEquals(2, requests.get());
        } finally {
            PublicVideoSearch.httpForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    @Test public void leavingSearchCancelsThePendingRequestAndDoesNotRestoreItsResult() throws Exception {
        CountDownLatch started = new CountDownLatch(1), released = new CountDownLatch(1), cancelled = new CountDownLatch(1);
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().eventListener(new okhttp3.EventListener() {
            @Override public void canceled(okhttp3.Call call) { cancelled.countDown(); }
        }).addInterceptor(chain -> {
            started.countDown();
            try { released.await(8, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            return response(chain.request(), 200, PAGE);
        }).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openFromHome(scenario);
            query(scenario, "fixture");
            key(KeyEvent.KEYCODE_ENTER);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Search", true);
            assertTrue(cancelled.await(5, TimeUnit.SECONDS));
            released.countDown();
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Search videos", true);
            scenario.onActivity(activity -> {
                assertEquals("", ((EditText) activity.getCurrentFocus()).getText().toString());
                assertNull(find(activity.getWindow().getDecorView(), RESULT + ", Fixture channel, 1:23"));
            });
        } finally {
            released.countDown();
            PublicVideoSearch.httpForTest = null;
        }
    }

    @Test public void switchingBetweenSameNamedProfilesRetiresSearch() throws Exception {
        var context = test.getTargetContext();
        var provider = new TvAccountsTest.Fixture();
        provider.sameNamedBrands = true;
        var accounts = new TvAccounts(new java.io.File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", provider);
        TvAccounts.Directory before = null;
        var providerRequests = new java.util.concurrent.atomic.AtomicInteger();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            providerRequests.incrementAndGet();
            throw new AssertionError("Public Search must not contact the account provider");
        };
        var started = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().eventListener(new okhttp3.EventListener() {
            @Override public void canceled(okhttp3.Call call) { cancelled.countDown(); }
        }).addInterceptor(chain -> {
            started.countDown();
            try { released.await(15, TimeUnit.SECONDS); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            return response(chain.request(), 200, PAGE);
        }).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            // Restore the signed-in Activity on Search, not on automatically loaded Home.
            openFromHome(scenario);
            before = TvAccounts.WORKER.submit(() ->
                    accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0)).get();
            var slot = before.active().id();
            scenario.recreate();
            await(scenario, "Switch accounts. Current YouTube profile: Fixture Brand", false);
            await(scenario, "Search videos", true);
            query(scenario, "fixture");
            key(KeyEvent.KEYCODE_ENTER);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var after = TvAccounts.WORKER.submit(() -> accounts.choose(accounts.profiles(slot), 1)).get();
            assertEquals("The display rows cannot tell the profiles apart", before.active(), after.active());
            assertFalse("The original selection must be retired", before.selection().isCurrent());
            assertTrue("The replacement selection must be committed", after.selection().isCurrent());
            var update = LivingRoomActivity.class.getDeclaredMethod("updateAccount", TvAccounts.Directory.class);
            update.setAccessible(true);
            scenario.onActivity(activity -> {
                try { update.invoke(activity, after); }
                catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
                var root = activity.getWindow().getDecorView();
                assertEquals("The old query must be retired", "", ((EditText) find(root, "Search videos")).getText().toString());
            });
            assertTrue("The old request must be retired", cancelled.await(5, TimeUnit.SECONDS));
            assertEquals(0, providerRequests.get());
        } finally {
            released.countDown();
            PublicVideoSearch.httpForTest = null;
            TvAccounts.transportForTest = null;
            if (before != null) {
                var slot = before.active().id();
                TvAccounts.WORKER.submit(() -> accounts.signOut(slot)).get();
            }
        }
    }

    @Test public void searchResultPlaysNativeMediaAndBackRestoresTheResult() throws Exception {
        var fixture = new java.io.File(test.getTargetContext().getCacheDir(), "tv-search-fixture.mp4");
        try (var input = test.getContext().getAssets().open("video.mp4");
                var output = new java.io.FileOutputStream(fixture)) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
        }
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain ->
                response(chain.request(), 200, PAGE)).build();
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain ->
                response(chain.request(), 404, "{}")).build();
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            if (!id.equals("fixture0001")) throw new java.io.IOException();
            return new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(test.getTargetContext())
                    .createMediaSource(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(fixture)));
        };
        var monitor = test.addMonitor(TvPlaybackActivity.class.getName(), null, false);
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openFromHome(scenario);
            query(scenario, "fixture");
            key(KeyEvent.KEYCODE_ENTER);
            await(scenario, RESULT + ", Fixture channel, 1:23", false);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, RESULT + ", Fixture channel, 1:23", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            var player = test.waitForMonitorWithTimeout(monitor, 5000);
            assertNotNull("Native player Activity did not open", player);
            boolean[] advanced = {false};
            for (int i = 0; i < 80 && !advanced[0]; i++) {
                test.runOnMainSync(() -> {
                    var view = (androidx.media3.ui.PlayerView) player.findViewById(com.everyonesoftware.tuber.tv.R.id.tv_player);
                    var media = view.getPlayer();
                    advanced[0] = media != null && media.getVideoSize().height > 0 && media.getCurrentPosition() > 250;
                });
                if (!advanced[0]) SystemClock.sleep(75);
            }
            assertTrue("Native video did not advance", advanced[0]);
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, RESULT + ", Fixture channel, 1:23", true);
            scenario.onActivity(activity -> assertEquals("fixture",
                    ((EditText) find(activity.getWindow().getDecorView(), "Search videos")).getText().toString()));
        } finally {
            test.removeMonitor(monitor);
            TvPlaybackActivity.resolverForTest = null;
            VideoThumbnails.httpForTest = null;
            PublicVideoSearch.httpForTest = null;
            fixture.delete();
        }
    }

    private static Response response(okhttp3.Request request, int status, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
    }

    private void openFromHome(ActivityScenario<LivingRoomActivity> scenario) {
        await(scenario, "Home", true);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        await(scenario, "Search", true);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        // The rail keeps focus on activation; Right enters the active page.
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        await(scenario, "Search videos", true);
    }

    private void key(int code) { test.sendKeyDownUpSync(code); }

    private static void query(ActivityScenario<LivingRoomActivity> scenario, String query) {
        scenario.onActivity(activity -> ((EditText) find(activity.getWindow().getDecorView(), "Search videos")).setText(query));
    }

    private static void await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        boolean[] found = {false};
        for (int i = 0; i < 80; i++) {
            scenario.onActivity(activity -> {
                View view = find(activity.getWindow().getDecorView(), label);
                found[0] = view != null && view.isShown() && (!focus || view.isFocused());
            });
            if (found[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static View find(View root, String label) {
        if (label.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())
                || root instanceof TextView text && label.contentEquals(text.getText())) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View match = find(group.getChildAt(i), label);
            if (match != null) return match;
        }
        return null;
    }
}
