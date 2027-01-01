package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.RadioButton;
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
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

public final class TvPlaybackPlaylistTest {
    private static final android.app.Instrumentation TEST = InstrumentationRegistry.getInstrumentation();
    private static final String VIDEO = "fixture0101", BRAND = "fixture-brand-route";
    private static final String CARD = "Synthetic playlist video, 1 day ago", SAVE = "Save to playlist";
    private static final String PICK = "playlist/get_add_to_playlist", EDIT = "browse/edit_playlist";
    private static final String CREATE = "playlist/create", NEW = "New playlist", NAME = "Playlist name";
    private static final String NEW_ID = "PL98765432109876543210987654321098", TITLE = "Synthetic new list";
    private static final String ABSENT = "Watch later — Not saved", SAVED = "Watch later — Saved";
    private static final String REMOVED = "Watch later — Removed", UNKNOWN = "Fixture unknown — Membership unknown";
    private static final String UNCONFIRMED = "Watch later — Change not confirmed";

    @Test public void remotePickerKeepsUnknownAndNeverReplaysAmbiguousEdits() throws Exception {
        try (var fixture = new Fixture(0)) {
            fixture.open();
            openPicker(fixture);
            await(ABSENT, true);
            await(UNKNOWN, false);
            assertEquals(List.of(PICK), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(UNCONFIRMED, true);
            assertEquals(List.of(PICK, PICK, EDIT, PICK), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(UNCONFIRMED, true);
            assertEquals(List.of(PICK, PICK, EDIT, PICK, PICK), fixture.paths);
            key(KeyEvent.KEYCODE_BACK);
            await(SAVE, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(SAVED, true);
            assertEquals(6, fixture.paths.size());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(REMOVED, true);
            assertEquals(List.of(PICK, PICK, EDIT, PICK, PICK, PICK, PICK, EDIT, PICK), fixture.paths);
            assertEquals(List.of("ACTION_ADD_VIDEO", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID"), fixture.changes);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(UNKNOWN, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(UNKNOWN, true);
            assertEquals(10, fixture.paths.size());
            assertEquals(PICK, fixture.paths.get(9));
            key(KeyEvent.KEYCODE_BACK);
            await(SAVE, true);
        }
    }

    @Test public void dismissBeforeMembershipAdmissionSendsNoEdit() throws Exception {
        try (var fixture = new Fixture(1)) {
            fixture.open();
            openPicker(fixture);
            await(ABSENT, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(fixture.held.await(5, TimeUnit.SECONDS));
            key(KeyEvent.KEYCODE_BACK);
            await(SAVE, true);
            fixture.release.countDown();
            assertTrue(fixture.finished.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(PICK, PICK), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(ABSENT, true);
            assertEquals(List.of(PICK, PICK, PICK), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(SAVED, true);
            assertEquals(List.of(PICK, PICK, PICK, PICK, EDIT, PICK), fixture.paths);
        }
    }

    @Test public void failedMembershipPreflightAllowsExplicitRetry() throws Exception {
        try (var fixture = new Fixture(5)) {
            fixture.open();
            openPicker(fixture);
            await(ABSENT, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Playlists unavailable.", false);
            await(ABSENT, true);
            assertEquals(List.of(PICK, PICK), fixture.paths);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(SAVED, true);
            assertEquals(List.of(PICK, PICK, PICK, EDIT, PICK), fixture.paths);
        }
    }

    @Test public void failedCreationPreflightAllowsExplicitRetry() throws Exception {
        try (var fixture = new Fixture(6)) {
            fixture.open();
            openPicker(fixture);
            submitNewPlaylist();
            await("Playlists unavailable.", false);
            assertEquals(List.of(PICK, PICK), fixture.paths);
            submitNewPlaylist(UNKNOWN, "Check again", NEW);
            await("Playlist created and video saved.", false);
            assertEquals(List.of(PICK, PICK, PICK, CREATE, PICK), fixture.paths);
        }
    }

    @Test public void creationDefaultsPrivateAndOnlyClaimsSuccessForVerifiedNewId() throws Exception {
        for (int mode : new int[]{3, 4}) {
            try (var fixture = new Fixture(mode)) {
                fixture.open();
                openPicker(fixture);
                await(ABSENT, true);
                assertEquals(List.of(PICK), fixture.paths);
                submitNewPlaylist();
                await(mode == 3 ? "Playlist created and video saved." : "Playlist creation not confirmed.", false);
                await(TITLE + " — Saved", false);
                assertEquals(List.of(PICK, PICK, CREATE, PICK), fixture.paths);
                assertEquals(List.of(CREATE), fixture.changes);
                assertNull(find(NAME, false));
                if (mode == 4) {
                    key(KeyEvent.KEYCODE_BACK);
                    await(SAVE, true);
                    key(KeyEvent.KEYCODE_DPAD_CENTER);
                    await("Playlist creation not confirmed.", false);
                    assertNull("Ambiguous creation cannot offer another create", find(NEW, false));
                    assertEquals(List.of(PICK, PICK, CREATE, PICK, PICK), fixture.paths);
                }
            }
        }
    }

    @Test public void delayedCreationNeedsExactIdMembershipAndVisibility() throws Exception {
        try (var fixture = new Fixture(7)) {
            fixture.open();
            openPicker(fixture);
            submitNewPlaylist();
            assertCreationPending();
            checkCreationAgain(UNKNOWN); // Same title, different ID.
            await(TITLE + " — Saved", false);
            assertCreationPending();
            checkCreationAgain(UNKNOWN, TITLE + " — Saved"); // Exact ID, wrong visibility.
            await("Visibility mismatch — Change not confirmed", false);
            assertCreationPending();
            checkCreationAgain(UNKNOWN, "Visibility mismatch — Change not confirmed"); // Exact ID and visibility, not saved.
            await("Membership mismatch — Change not confirmed", false);
            assertCreationPending();
            checkCreationAgain(UNKNOWN, "Membership mismatch — Change not confirmed");
            awaitConfirmedCreation(fixture);
            assertEquals(List.of(PICK, PICK, CREATE, PICK, PICK, PICK, PICK, PICK), fixture.paths);
        }
    }

    @Test public void creationEvidenceSurvivesDismissalDuringReadback() throws Exception {
        try (var fixture = new Fixture(8)) {
            fixture.open();
            openPicker(fixture);
            submitNewPlaylist();
            assertTrue(fixture.held.await(5, TimeUnit.SECONDS));
            key(KeyEvent.KEYCODE_BACK);
            await(SAVE, true);
            fixture.release.countDown();
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitConfirmedCreation(fixture);
            assertEquals(List.of(PICK, PICK, CREATE, PICK, PICK), fixture.paths);
        }
    }

    private static void assertCreationPending() {
        await("Playlist creation not confirmed.", false);
        assertNull(find(NEW, false));
    }

    private static void checkCreationAgain(String... labels) {
        await(ABSENT, true);
        for (String label : labels) {
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(label, true);
        }
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        await("Check again", true);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static void awaitConfirmedCreation(Fixture fixture) {
        await("Playlist created and video saved.", false);
        await("Renamed by provider — Saved", false);
        await(NEW, false);
        assertNull(find("Check again", false));
        assertEquals(List.of(CREATE), fixture.changes);
    }

    private static void submitNewPlaylist() {
        submitNewPlaylist(UNKNOWN, NEW);
    }

    private static void submitNewPlaylist(String... labels) {
        await(ABSENT, true);
        for (String label : labels) {
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(label, true);
        }
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        var input = (EditText) await(NAME, true);
        var privacy = (RadioButton) await("Private", false);
        TEST.runOnMainSync(() -> {
            assertTrue("Creation must default to Private", privacy.isChecked());
            input.setText(TITLE);
        });
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        await("Private", true);
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        await("Create", true);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    @Test public void switchedSelectionCannotEditOrDeliverReadbackEvenAfterSwitchBack() throws Exception {
        for (int hold : new int[]{1, 2}) {
            try (var fixture = new Fixture(hold)) {
                fixture.open();
                openPicker(fixture);
                await(ABSENT, true);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                assertTrue(fixture.held.await(5, TimeUnit.SECONDS));
                TvAccounts.WORKER.submit(() -> {
                    fixture.seed.choose(fixture.seed.profiles(fixture.slot), 1);
                    return fixture.seed.choose(fixture.seed.profiles(fixture.slot), 0);
                }).get(10, TimeUnit.SECONDS);
                fixture.release.countDown();
                assertTrue(fixture.finished.await(5, TimeUnit.SECONDS));
                // Renewing the sign-in during the switch can close the picker while the old account
                // is still current. The player then rechecks when it next gains window focus.
                TEST.runOnMainSync(() -> fixture.player.onWindowFocusChanged(true));
                awaitGone(SAVE);
                assertNull(find(SAVED, false));
                assertNull(find(ABSENT, false));
                assertEquals(hold == 1 ? List.of(PICK, PICK) : List.of(PICK, PICK, EDIT, PICK), fixture.paths);
            }
        }
    }

    private static void openPicker(Fixture fixture) {
        await("Retry playback", true);
        for (String label : List.of("Open in YouTube", "Startup diagnostics", "Like", SAVE)) {
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(label, true);
        }
        assertTrue("Binding the player must not read any playlists", fixture.paths.isEmpty());
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static final class Fixture implements AutoCloseable {
        final TvAccounts seed;
        final String slot;
        final CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
        final List<String> paths = new CopyOnWriteArrayList<>(), changes = new CopyOnWriteArrayList<>();
        final android.app.Instrumentation.ActivityMonitor playerMonitor;
        ActivityScenario<LivingRoomActivity> host;
        TvPlaybackActivity player;

        Fixture(int hold) throws Exception {
            var context = TEST.getTargetContext();
            seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                    context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
            slot = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                    .get(10, TimeUnit.SECONDS).active().id();
            playerMonitor = TEST.addMonitor(TvPlaybackActivity.class.getName(), null, false);
            TvPlaybackActivity.resolverForTest = (id, attempt) -> { throw new IOException("Synthetic playback failure"); };
            TvAccounts.transportForTest = (uri, headers, body, limit) -> new TvYouTubeAuth.Reply(200, switch (uri.getPath()) {
                case "/tv" -> "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>";
                case "/s/tv/fixture/base.js" -> "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"";
                case "/o/oauth2/token" -> "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}";
                case "/youtubei/v1/browse" -> """
                    {"contents":{"sectionListRenderer":{"contents":[{"shelfRenderer":{"title":"Fixture",
                    "content":{"horizontalListRenderer":{"items":[{"videoRenderer":{"videoId":"fixture0101",
                    "title":"Synthetic playlist video", "publishedTimeText":{"simpleText":"1 day ago"}}}]}}}}]}}}
                    """;
                default -> throw new AssertionError("Unexpected account request in playlist fixture");
            });
            VideoThumbnails.httpForTest = new OkHttpClient.Builder()
                    .addInterceptor(chain -> response(chain.request(), "", 404)).build();
            var gate = VideoAccountClient.transport().networkInterceptors().get(0);
            setHttp(new OkHttpClient.Builder().addInterceptor(chain -> {
                boolean before = hold == 1 && held.getCount() != 0 && chain.request().url().encodedPath().endsWith(EDIT);
                if (before) waitAtGate();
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
                            if (path.equals(PICK)) {
                                assertEquals(VIDEO, body.getJSONArray("videoIds").getString(0));
                                assertEquals(1, body.getJSONArray("videoIds").length());
                                if (hold == 2 && step == 4) waitAtGate();
                                if ((hold == 5 || hold == 6) && step == 2) return response(request, "{}", 500);
                                if (hold >= 7 && step >= 4) {
                                    if (step == 4) {
                                        if (hold == 8) waitAtGate();
                                        return response(request, "{}", 500);
                                    }
                                    String row = hold == 8 || step == 8 ? newRow(NEW_ID, "Renamed by provider", "PRIVATE", "ALL")
                                            : step == 5 ? newRow("PL11234567890123456789012345678901", TITLE, "PRIVATE", "ALL")
                                            : step == 6 ? newRow(NEW_ID, "Visibility mismatch", "PUBLIC", "ALL")
                                            : newRow(NEW_ID, "Membership mismatch", "PRIVATE", "NONE");
                                    return response(request, picker(false, row), 200);
                                }
                                boolean saved = (hold == 1 || hold == 2 || hold == 5) && paths.contains(EDIT)
                                        || hold == 0 && (step == 6 || step == 7);
                                return response(request, picker(saved, paths.contains(CREATE)), 200);
                            }
                            if (path.equals(CREATE)) {
                                assertTrue(hold >= 3);
                                assertEquals(TITLE, body.getString("title"));
                                assertEquals("PRIVATE", body.getString("privacyStatus"));
                                assertEquals(VIDEO, body.getJSONArray("videoIds").getString(0));
                                assertEquals(1, body.getJSONArray("videoIds").length());
                                changes.add(CREATE);
                                if (hold == 4) throw new IOException("Synthetic lost create reply");
                                return response(request, "{\"playlistId\":\"" + NEW_ID + "\",\"status\":\"STATUS_SUCCEEDED\"}", 200);
                            }
                            assertEquals(EDIT, path);
                            assertEquals("WL", body.getString("playlistId"));
                            assertEquals(1, body.getJSONArray("actions").length());
                            var action = body.getJSONArray("actions").getJSONObject(0);
                            String command = action.getString("action");
                            changes.add(command);
                            assertEquals(VIDEO, action.getString(step == 8 ? "removedVideoId" : "addedVideoId"));
                            if (hold == 0 && step == 3) throw new IOException("Synthetic lost acknowledgement");
                            return response(request, "{}", 200);
                        } catch (org.json.JSONException malformed) { throw new AssertionError("Invalid playlist fixture request", malformed); }
                    }));
                } finally {
                    if (before || hold == 2 && paths.size() == 4) finished.countDown();
                }
            }).build());
        }

        void open() {
            host = ActivityScenario.launch(LivingRoomActivity.class);
            var card = await(CARD, false);
            TEST.runOnMainSync(() -> assertTrue(card.requestFocus()));
            await(CARD, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            player = (TvPlaybackActivity) TEST.waitForMonitorWithTimeout(playerMonitor, 5_000);
            assertNotNull(player);
        }

        private void waitAtGate() throws IOException {
            held.countDown();
            try { if (!release.await(12, TimeUnit.SECONDS)) throw new IOException("Synthetic hold expired"); }
            catch (InterruptedException interrupted) { throw new IOException("Synthetic hold interrupted"); }
        }

        @Override public void close() throws Exception {
            release.countDown();
            if (player != null) TEST.runOnMainSync(player::finish);
            if (host != null) host.close();
            TEST.removeMonitor(playerMonitor);
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            setHttp(null);
            TvAccounts.WORKER.submit(() -> seed.signOut(slot)).get(10, TimeUnit.SECONDS);
        }
    }

    private static void setHttp(OkHttpClient client) throws Exception {
        try {
            var field = Class.forName("com.everyonesoftware.yourtube.TvPlaylistAccount").getDeclaredField("httpForTest");
            field.setAccessible(true);
            field.set(null, client);
        } catch (ClassNotFoundException red) { /* The same test APK also runs on the baseline. */ }
    }

    private static String picker(boolean saved, boolean newRow) {
        return picker(saved, newRow ? newRow(NEW_ID, TITLE, "PRIVATE", "ALL") : "");
    }

    private static String newRow(String id, String title, String visibility, String membership) {
        return ", {\"playlistAddToOptionRenderer\":{\"playlistId\":\"%s\",\"title\":{\"simpleText\":\"%s\"},"
                .formatted(id, title) + "\"privacy\":\"%s\",\"containsSelectedVideos\":\"%s\"}}".formatted(visibility, membership);
    }

    private static String picker(boolean saved, String newRow) {
        return """
                {"contents":[{"addToPlaylistRenderer":{"playlists":[
                  {"playlistAddToOptionRenderer":{"playlistId":"WL","title":{"simpleText":"Watch later"},"containsSelectedVideos":"%s"}},
                  {"playlistAddToOptionRenderer":{"playlistId":"PL01234567890123456789012345678901","title":{"simpleText":"Fixture unknown"},"privacy":"PRIVATE","containsSelectedVideos":"SOME"}}%s
                ]}}]}
                """.formatted(saved ? "ALL" : "NONE", newRow);
    }

    private record SyntheticChain(Interceptor.Chain base, Request request, Interceptor terminal) implements Interceptor.Chain {
        @Override public Response proceed(Request admitted) throws IOException {
            if (terminal == null) throw new AssertionError("No live network terminal");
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

    private static Response response(Request request, String body, int code) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                .body(ResponseBody.create(body, null)).build();
    }

    private static void key(int code) { TEST.sendKeyDownUpSync(code); }

    private static View await(String label, boolean focused) {
        long deadline = SystemClock.uptimeMillis() + 6_000;
        do {
            var found = find(label, focused);
            if (found != null) return found;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Missing " + (focused ? "focused " : "") + label);
    }

    private static void awaitGone(String label) {
        long deadline = SystemClock.uptimeMillis() + 5_000;
        do {
            if (find(label, false) == null) return;
            SystemClock.sleep(40);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Retired launcher still visible");
    }

    private static View find(String label, boolean focused) {
        View[] result = new View[1];
        TEST.runOnMainSync(() -> {
            for (var root : WindowInspector.getGlobalWindowViews()) {
                result[0] = find(root, label, focused);
                if (result[0] != null) break;
            }
        });
        return result[0];
    }

    private static View find(View view, String label, boolean focused) {
        if (!view.isShown() || focused && !view.hasWindowFocus()) return null;
        if (focused && view instanceof ListView list && list.hasFocus()) {
            View selected = list.getSelectedView();
            if (selected instanceof TextView row && label.contentEquals(row.getText())) return row;
        }
        if ((!focused || view.hasFocus()) && (label.equals(view.getContentDescription())
                || view instanceof EditText edit && label.contentEquals(edit.getHint() == null ? "" : edit.getHint())
                || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), label, focused);
            if (found != null) return found;
        }
        return null;
    }
}
