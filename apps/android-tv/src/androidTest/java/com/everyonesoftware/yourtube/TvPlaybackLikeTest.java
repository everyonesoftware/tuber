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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

public final class TvPlaybackLikeTest {
    private static final String VIDEO = "fixture0101", BRAND = "fixture-brand-route";
    private static final String CARD = "Synthetic like video, 1 day ago";
    private static final android.app.Instrumentation TEST = InstrumentationRegistry.getInstrumentation();

    @Test public void toggleUsesReadbackAndUnknownNeverReplaysTheWrite() throws Exception {
        try (var fixture = new Fixture(0)) {
            fixture.open();
            openLike();
            await("Like status unavailable.", false);
            await("Check again", true);
            assertEquals(List.of("next"), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Like video", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Like change not confirmed.", false);
            await("Check again", true);
            assertEquals(List.of("next", "next", "next", "like/like", "next"), fixture.paths);
            key(KeyEvent.KEYCODE_BACK);
            await("Like", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Like change not confirmed.", false);
            await("Check again", true);
            assertEquals(6, fixture.paths.size());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Remove like", true);
            await("Liked", false);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Like video", true);
            await("Not liked", false);
            assertEquals(List.of("next", "next", "next", "like/like", "next", "next", "next", "next",
                    "like/removelike", "next"), fixture.paths);
            key(KeyEvent.KEYCODE_BACK);
            await("Like", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await("Startup diagnostics", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await("Open in YouTube", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await("Retry playback", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Retry playback", true);
            assertEquals(2, fixture.playback.get());
            assertEquals(10, fixture.paths.size());
        }
    }

    @Test public void dismissingDialogBeforeAdmissionDoesNotWrite() throws Exception {
        try (var fixture = new Fixture(1)) {
            fixture.open();
            openLike();
            await("Like video", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(fixture.held.await(5, TimeUnit.SECONDS));
            key(KeyEvent.KEYCODE_BACK);
            await("Like", true);
            fixture.release.countDown();
            assertTrue(fixture.finished.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("next", "next"), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Like video", true);
            assertEquals(List.of("next", "next", "next"), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Remove like", true);
            assertEquals(List.of("next", "next", "next", "next", "like/like", "next"), fixture.paths);
        }
    }

    @Test public void failedLikePreflightCanBeCheckedAndRetried() throws Exception {
        try (var fixture = new Fixture(3)) {
            fixture.open();
            openLike();
            await("Like video", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Check again", true);
            assertEquals(List.of("next", "next"), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Like video", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Remove like", true);
            assertEquals(List.of("next", "next", "next", "next", "like/like", "next"), fixture.paths);
        }
    }

    @Test public void switchingAwayAndBackBeforeAdmissionDoesNotWrite() throws Exception {
        switchWhileHeld(1, List.of("next", "next"));
    }

    @Test public void switchingAwayAndBackDuringReadbackCannotShowOldResult() throws Exception {
        switchWhileHeld(2, List.of("next", "next", "like/like", "next"));
    }

    private static void switchWhileHeld(int hold, List<String> paths) throws Exception {
        try (var fixture = new Fixture(hold)) {
            fixture.open();
            openLike();
            await("Like video", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(fixture.held.await(5, TimeUnit.SECONDS));
            TvAccounts.WORKER.submit(() -> {
                fixture.seed.choose(fixture.seed.profiles(fixture.slot), 1);
                return fixture.seed.choose(fixture.seed.profiles(fixture.slot), 0);
            }).get(10, TimeUnit.SECONDS);
            fixture.release.countDown();
            assertTrue(fixture.finished.await(5, TimeUnit.SECONDS));
            await("Retry playback", false);
            absent("Like video");
            absent("Remove like");
            absent("Liked");
            assertEquals(paths, fixture.paths);
        }
    }

    private static void openLike() {
        await("Retry playback", true);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        await("Open in YouTube", true);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        await("Startup diagnostics", true);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        await("Like", true);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static final class Fixture implements AutoCloseable {
        final List<String> paths = new CopyOnWriteArrayList<>();
        final AtomicInteger playback = new AtomicInteger();
        final CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        final TvAccounts seed;
        final String slot;
        ActivityScenario<LivingRoomActivity> host;

        Fixture(int hold) throws Exception {
            var context = TEST.getTargetContext();
            seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                    context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
            slot = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                    .get(10, TimeUnit.SECONDS).active().id();
            TvPlaybackActivity.resolverForTest = (video, attempt) -> {
                playback.incrementAndGet();
                throw new IOException("Synthetic playback unavailable");
            };
            TvAccounts.transportForTest = (uri, headers, body, limit) -> new TvYouTubeAuth.Reply(200, switch (uri.getPath()) {
                case "/tv" -> "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>";
                case "/s/tv/fixture/base.js" -> "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"";
                case "/o/oauth2/token" -> "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}";
                case "/youtubei/v1/browse" -> """
                    {"contents":{"sectionListRenderer":{"contents":[{"shelfRenderer":{"title":"Fixture",
                    "content":{"horizontalListRenderer":{"items":[{"videoRenderer":{"videoId":"fixture0101",
                    "title":"Synthetic like video", "publishedTimeText":{"simpleText":"1 day ago"}}}]}}}}]}}}
                    """;
                default -> throw new AssertionError("Unexpected account fixture request");
            });
            VideoThumbnails.httpForTest = new OkHttpClient.Builder()
                    .addInterceptor(chain -> response(chain.request(), "", 404)).build();
            var gate = VideoAccountClient.transport().networkInterceptors().get(0);
            // Install the fixture on the isolated Like seam when present; RED runs against the original APK.
            try {
                var seam = Class.forName("com.everyonesoftware.yourtube.TvLikeAccount").getDeclaredField("httpForTest");
                seam.setAccessible(true);
                seam.set(null, new OkHttpClient.Builder().addInterceptor(chain -> {
                    boolean beforeWrite = hold == 1 && held.getCount() != 0
                            && chain.request().url().encodedPath().endsWith("/like/like");
                    if (beforeWrite) hold();
                    try {
                        return gate.intercept(new SyntheticChain(chain, chain.request(), terminal -> {
                            var request = terminal.request();
                            assertEquals(BRAND, request.header("X-Goog-PageId"));
                            assertEquals("Bearer fixture-access", request.header("Authorization"));
                            assertNull(request.header("Cookie"));
                            var buffer = new Buffer();
                            request.body().writeTo(buffer);
                            var path = request.url().encodedPath().substring("/youtubei/v1/".length());
                            paths.add(path);
                            int step = paths.size();
                            try {
                                var body = new JSONObject(buffer.readUtf8());
                                assertEquals(BRAND, body.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                                if (path.equals("next")) {
                                    assertEquals(VIDEO, body.getString("videoId"));
                                    if (hold == 2 && step == 4) hold();
                                    if (hold == 3 && step == 2) return response(request, "{}", 500);
                                    var value = hold != 0 ? (paths.contains("like/like") ? "LIKE" : "INDIFFERENT")
                                            : step == 1 ? null : step == 7 || step == 8 ? "LIKE" : "INDIFFERENT";
                                    return response(request, next(value), 200);
                                }
                                assertEquals(VIDEO, body.getJSONObject("target").getString("videoId"));
                                if (hold == 0 && path.equals("like/like")) throw new IOException("Synthetic lost acknowledgement");
                                assertTrue(path.equals("like/like") || path.equals("like/removelike"));
                                return response(request, "{}", 200);
                            } catch (org.json.JSONException invalid) { throw new AssertionError("Invalid synthetic request", invalid); }
                        }));
                    } finally {
                        if (beforeWrite || hold == 2 && paths.size() == 4) finished.countDown();
                    }
                }).build());
            } catch (ClassNotFoundException red) { /* Baseline has no Like action. */ }
        }

        void open() {
            host = ActivityScenario.launch(LivingRoomActivity.class);
            var card = await(CARD, false);
            TEST.runOnMainSync(() -> assertTrue(card.requestFocus()));
            await(CARD, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
        }

        void hold() throws IOException {
            held.countDown();
            try {
                if (!release.await(12, TimeUnit.SECONDS)) throw new IOException("Synthetic hold expired");
            } catch (InterruptedException failure) { throw new IOException("Synthetic hold interrupted"); }
        }

        @Override public void close() throws Exception {
            release.countDown();
            TEST.runOnMainSync(() -> {
                for (var view : WindowInspector.getGlobalWindowViews()) {
                    if (view.getContext() instanceof TvPlaybackActivity player) player.finish();
                }
            });
            if (host != null) host.close();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            try {
                var seam = Class.forName("com.everyonesoftware.yourtube.TvLikeAccount").getDeclaredField("httpForTest");
                seam.setAccessible(true);
                seam.set(null, null);
            } catch (ClassNotFoundException red) { /* Baseline. */ }
            TvAccounts.WORKER.submit(() -> seed.signOut(slot)).get(10, TimeUnit.SECONDS);
        }
    }

    private record SyntheticChain(Interceptor.Chain base, Request request, Interceptor terminal) implements Interceptor.Chain {
        @Override public Response proceed(Request admitted) throws IOException {
            if (terminal == null) throw new AssertionError("No live terminal");
            return terminal.intercept(new SyntheticChain(base, admitted, null));
        }
        @Override public okhttp3.Connection connection() { return null; }
        @Override public okhttp3.Call call() { return base.call(); }
        @Override public int connectTimeoutMillis() { return base.connectTimeoutMillis(); }
        @Override public int readTimeoutMillis() { return base.readTimeoutMillis(); }
        @Override public int writeTimeoutMillis() { return base.writeTimeoutMillis(); }
        @Override public Interceptor.Chain withConnectTimeout(int timeout, TimeUnit unit) { throw new AssertionError(); }
        @Override public Interceptor.Chain withReadTimeout(int timeout, TimeUnit unit) { throw new AssertionError(); }
        @Override public Interceptor.Chain withWriteTimeout(int timeout, TimeUnit unit) { throw new AssertionError(); }
    }

    private static String next(String rating) {
        return """
                {"contents":{"singleColumnWatchNextResults":{"results":{"results":{"contents":[
                {"itemSectionRenderer":{"contents":[{"videoMetadataRenderer":{"videoId":"fixture0101" %s}}]}}
                ]}}}}}
                """.formatted(rating == null ? "" : ",\"likeStatus\":\"" + rating + "\"");
    }

    private static Response response(Request request, String body, int code) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(ResponseBody.create(body, null)).build();
    }

    private static void key(int code) { TEST.sendKeyDownUpSync(code); }

    private static View await(String label, boolean focused) {
        long end = SystemClock.uptimeMillis() + 5_000;
        do {
            var found = locate(label, focused);
            if (found != null) return found;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < end);
        throw new AssertionError("Missing " + (focused ? "focused " : "") + label);
    }

    private static void absent(String label) {
        var end = SystemClock.uptimeMillis() + 300;
        do {
            assertNull("Retired dialog still shows " + label, locate(label, false));
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < end);
    }

    private static View locate(String label, boolean focused) {
        var result = new View[1];
        TEST.runOnMainSync(() -> {
            for (var root : WindowInspector.getGlobalWindowViews()) {
                result[0] = find(root, label, focused);
                if (result[0] != null) break;
            }
        });
        return result[0];
    }

    private static View find(View view, String label, boolean focused) {
        if (!view.isShown()) return null;
        if ((!focused || view.hasFocus() && view.hasWindowFocus())
                && (label.equals(view.getContentDescription()) || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), label, focused);
            if (found != null) return found;
        }
        return null;
    }
}
