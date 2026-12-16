package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

public final class TvHistorySearchTest {
    private static final String SEARCH = "Search loaded History";
    private static final String REFRESH = "Refresh History";
    private static final String OLDER = "Load older videos";
    private static final String MATCH = "Mountain walk, Trail Channel, 42% watched";
    private static final String NEW = "New mountain walk, Trail Channel, 42% watched";
    private static final String OTHER = "Cooking ΟΣ, Kitchen";
    private static final String OWNER = "Different profile row";
    private static final String CURSOR = "fixture-history-search-next";

    @Test public void localSearchUsesRemoteKeyboardAndKeepsResultFocusWithoutPaging() throws Exception {
        try (var fixture = new Fixture(); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fixture.open(scenario);
            View original = await(scenario, MATCH, false);
            View older = await(scenario, OLDER, false);
            absent(scenario, "Back to Home");
            View editor = getEditorWithRemote(scenario);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            eventually("TV keyboard did not open", () -> keyboardVisible(scenario));
            try (var command = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .executeShellCommand("input text tRAIL")) {
                // Closing the descriptor is safe; await the committed text through the live editor.
                eventually("The native editor did not receive input", () -> queryIs(scenario, editor, "tRAIL"));
            }
            key(KeyEvent.KEYCODE_BACK);
            eventually("Back did not dismiss only the keyboard", () -> !keyboardVisible(scenario));
            assertSame(editor, await(scenario, SEARCH, true));
            assertTrue(queryIs(scenario, editor, "tRAIL"));
            assertSame(original, await(scenario, MATCH, false));
            absent(scenario, OTHER, OLDER);
            assertEquals(1, fixture.history.get());
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertSame(original, await(scenario, MATCH, true));
            var test = InstrumentationRegistry.getInstrumentation();
            var monitor = test.addMonitor(TvPlaybackActivity.class.getName(), null, false);
            try {
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                var player = test.waitForMonitorWithTimeout(monitor, 6_000);
                assertNotNull("Center did not launch the native player", player);
                eventually("Player did not resolve the filtered card and take input focus", () -> {
                    boolean[] focused = {false};
                    test.runOnMainSync(() -> {
                        var decor = player.getWindow().getDecorView();
                        var insets = decor.getRootWindowInsets();
                        focused[0] = decor.hasWindowFocus() && insets != null && !insets.isVisible(WindowInsets.Type.ime());
                    });
                    return focused[0] && fixture.plays.get() == 1;
                });
                key(KeyEvent.KEYCODE_BACK);
            } finally {
                test.removeMonitor(monitor);
            }
            assertSame(original, await(scenario, MATCH, true));
            assertTrue(queryIs(scenario, editor, "tRAIL"));
            assertEquals(1, fixture.history.get());
            assertEquals(1, fixture.plays.get());

            key(KeyEvent.KEYCODE_DPAD_UP);
            assertSame(editor, await(scenario, SEARCH, true));
            edit(scenario, editor, "  οσ  ");
            await(scenario, OTHER, false);
            absent(scenario, MATCH, OLDER);
            edit(scenario, editor, "not a loaded row");
            await(scenario, "No matches in loaded History.", false);
            absent(scenario, MATCH, OTHER, OLDER);
            assertEquals(1, fixture.history.get());
            edit(scenario, editor, "  ");
            assertSame(older, await(scenario, OLDER, false));
            assertSame(original, await(scenario, MATCH, false));
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, MATCH, true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, OTHER, true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, OLDER, true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertSame(older, await(scenario, OLDER, true));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "An older walk", true);
            assertEquals(1, fixture.pages.get());
            edit(scenario, editor, " trail ");
            await(scenario, MATCH, false);
            absent(scenario, OTHER, "An older walk");
            scenario.onActivity(a -> find(a.getWindow().getDecorView(), "History", false).performClick());
            await(scenario, NEW, false);
            assertSame(editor, await(scenario, SEARCH, true));
            assertTrue(queryIs(scenario, editor, " trail "));
            absent(scenario, MATCH, OTHER, OLDER);
            assertEquals(2, fixture.history.get());
            assertEquals(1, fixture.pages.get());
            assertEquals(0, fixture.publicSearches.get());
        }
    }

    @Test public void searchIsClearedAfterAccountCheckFailureOrProfileSwitch() throws Exception {
        try (var fixture = new Fixture(); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            fixture.open(scenario);
            await(scenario, MATCH, false);
            View editor = getEditorWithRemote(scenario);
            edit(scenario, editor, "private marker");
            scenario.moveToState(Lifecycle.State.CREATED);
            byte[] saved = Files.readAllBytes(fixture.vault.toPath());
            Files.write(fixture.vault.toPath(), new byte[]{0});
            try {
                scenario.moveToState(Lifecycle.State.RESUMED);
                await(scenario, "Couldn’t check the saved YouTube sign-ins on this TV.", false);
                absent(scenario, SEARCH, MATCH, OTHER, REFRESH);
                assertTrue("An unverified editor must not contain a private query", queryIs(scenario, editor, ""));
                assertEquals(1, fixture.history.get());
            } finally { Files.write(fixture.vault.toPath(), saved); }
            scenario.onActivity(a -> find(a.getWindow().getDecorView(), "Retry sign-in check", false).performClick());
            await(scenario, NEW, false);
            assertTrue(queryIs(scenario, editor, ""));
            edit(scenario, editor, "trail");
            scenario.moveToState(Lifecycle.State.CREATED);
            TvAccounts.WORKER.submit(() -> fixture.seed.choose(fixture.seed.profiles(fixture.saved.id()), 1))
                    .get(5, TimeUnit.SECONDS);
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, OWNER, false);
            assertTrue(queryIs(scenario, editor, ""));
            absent(scenario, MATCH, NEW, OTHER);
            assertEquals(3, fixture.history.get());
            assertEquals(0, fixture.pages.get());
            assertEquals(0, fixture.publicSearches.get());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final AtomicInteger history = new AtomicInteger(), pages = new AtomicInteger(), plays = new AtomicInteger();
        final AtomicInteger publicSearches = new AtomicInteger();
        final TvAccounts seed;
        final TvAccounts.Account saved;
        final File vault;

        Fixture() throws Exception {
            var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
            vault = new File(root, "accounts.enc");
            seed = new TvAccounts(root, context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
            saved = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                    .get(10, TimeUnit.SECONDS).active();
            TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
                case "/tv" -> reply("<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
                case "/s/tv/fixture/base.js" -> reply("clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
                case "/o/oauth2/token" -> reply("{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                case "/youtubei/v1/browse" -> {
                    try {
                        var request = new JSONObject(body);
                        if ("default".equals(request.optString("browseId"))) {
                            yield reply("{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                        }
                        if (request.has("continuation")) {
                            assertEquals(CURSOR, request.getString("continuation"));
                            assertEquals(1, pages.incrementAndGet());
                            yield reply("{\"continuationContents\":{\"gridContinuation\":{\"items\":["
                                    + video("fixture0003", "An older walk", "", false) + "]}}}");
                        }
                        assertEquals("FEhistory", request.getString("browseId"));
                        int visit = history.incrementAndGet();
                        if (headers.get("X-Goog-PageId") == null) yield firstPage(video("fixture0004", OWNER, "", false));
                        String rows = video("fixture0001", visit == 1 ? "Mountain walk" : "New mountain walk", "Trail Channel", true)
                                + "," + video("fixture0002", "Cooking ΟΣ", "Kitchen", false);
                        if (visit == 1) rows += ", {\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"" + CURSOR + "\"}}}}";
                        yield firstPage(rows);
                    } catch (org.json.JSONException invalid) { throw new AssertionError("Unexpected History request shape"); }
                }
                default -> throw new AssertionError("Unexpected provider endpoint");
            };
            VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                    .body(ResponseBody.create(new byte[0], null)).build()).build();
            PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
                publicSearches.incrementAndGet();
                throw new IOException("History must not call public search");
            }).build();
            TvPlaybackActivity.resolverForTest = (id, attempt) -> {
                assertEquals("fixture0001", id);
                plays.incrementAndGet();
                throw new IOException("Synthetic unavailable media");
            };
        }

        void open(ActivityScenario<LivingRoomActivity> scenario) {
            await(scenario, "No recommendations to show yet.", false);
            scenario.onActivity(a -> assertTrue(find(a.getWindow().getDecorView(), "History", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "History", true);
        }

        @Override public void close() throws Exception {
            TvPlaybackActivity.resolverForTest = null;
            PublicVideoSearch.httpForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.transportForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(saved.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static String video(String id, String title, String channel, boolean progress) {
        return "{\"videoRenderer\":{\"videoId\":\"" + id + "\",\"title\":\"" + title + "\",\"shortBylineText\":\"" + channel + "\""
                + (progress ? ",\"thumbnailOverlays\":[{\"thumbnailOverlayResumePlaybackRenderer\":{\"percentDurationWatched\":42}}]" : "") + "}}";
    }

    private static TvYouTubeAuth.Reply firstPage(String rows) {
        return reply("{\"contents\":{\"tvBrowseRenderer\":{\"content\":{\"tvSurfaceContentRenderer\":{\"content\":{"
                + "\"gridRenderer\":{\"items\":[" + rows + "]}}}}}}}");
    }

    private static TvYouTubeAuth.Reply reply(String body) { return new TvYouTubeAuth.Reply(200, body); }
    private static void key(int code) {
        // Route a remote event through the system, including the separate TV IME window.
        // Instrumentation.sendKeyDownUpSync sends a keyboard-sourced event instead.
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            var event = new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD);
            assertTrue("Remote key injection failed", automation.injectInputEvent(event, true));
        }
    }
    private static View getEditorWithRemote(ActivityScenario<LivingRoomActivity> scenario) {
        assertTrue(await(scenario, SEARCH, false) instanceof EditText);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        return await(scenario, SEARCH, true);
    }
    private static void edit(ActivityScenario<LivingRoomActivity> scenario, View editor, String text) {
        scenario.onActivity(a -> {
            assertTrue(editor.requestFocus());
            ((EditText) editor).setText(text);
        });
    }
    private static boolean queryIs(ActivityScenario<LivingRoomActivity> scenario, View editor, String text) {
        boolean[] matches = {false};
        scenario.onActivity(a -> matches[0] = text.contentEquals(((EditText) editor).getText()));
        return matches[0];
    }
    private static boolean keyboardVisible(ActivityScenario<LivingRoomActivity> scenario) {
        boolean[] visible = {false};
        scenario.onActivity(a -> {
            var insets = a.getWindow().getDecorView().getRootWindowInsets();
            visible[0] = insets != null && insets.isVisible(WindowInsets.Type.ime());
        });
        return visible[0];
    }
    private static void eventually(String message, BooleanSupplier condition) {
        long end = SystemClock.elapsedRealtime() + 6_000;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < end);
        fail(message);
    }
    private static View await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        View[] found = {null};
        eventually("Missing " + (focus ? "focused " : "visible ") + label, () -> {
            scenario.onActivity(a -> {
                var decor = a.getWindow().getDecorView();
                if (!focus || decor.hasWindowFocus()) found[0] = find(decor, label, focus);
            });
            return found[0] != null;
        });
        return found[0];
    }
    private static void absent(ActivityScenario<LivingRoomActivity> scenario, String... labels) {
        scenario.onActivity(a -> {
            for (String label : labels) assertNull(label, find(a.getWindow().getDecorView(), label, false));
        });
    }
    private static View find(View view, String label, boolean focus) {
        if (!view.isShown()) return null;
        if ((!focus || view.isFocused()) && (label.equals(view.getContentDescription())
                || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), label, focus);
            if (found != null) return found;
        }
        return null;
    }
}
