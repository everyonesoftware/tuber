package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.R;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

@OptIn(markerClass = UnstableApi.class)
public class TvSponsorBlockTest {
    private static final String ID = "fixture0001";
    private static final String SKIP = "Skip Sponsors";
    private static final String UNDO = "Undo skip";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();

    @Test public void settingsRemoteKeepsModesWhenMasterIsToggled() {
        var prefs = test.getTargetContext().getSharedPreferences("sponsor_block", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            awaitFocused("Home");
            for (String stop : new String[]{"Search", "Subscriptions", "History", "Likes", "Playlists", "Settings"}) {
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                awaitFocused(stop);
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("signed-out Settings account action", () -> activeRoot() != null
                    && find(activeRoot(), "Connect YouTube") != null);
            awaitFocused("Settings");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            awaitFocused("Back to Home");
            key(KeyEvent.KEYCODE_DPAD_UP);
            awaitFocused("Connect YouTube");
            key(KeyEvent.KEYCODE_DPAD_UP);
            awaitFocused("Update YouTube History");
            key(KeyEvent.KEYCODE_DPAD_UP);
            awaitFocused("SponsorBlock");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocused("Enable SponsorBlock");
            await("master defaults off and categories are hidden", () -> activeRoot() != null
                    && activeRoot().findFocus() instanceof Switch toggle && !toggle.isChecked()
                    && find(activeRoot(), "Sponsors: Ask to skip") == null);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("master persists its explicit opt-in", () -> prefs.getBoolean("enabled", false));
            awaitFocused("Enable SponsorBlock");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitFocused("Uses SponsorBlock data");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitFocused("Sponsors: Ask to skip");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocused("Ask to skip");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitFocused("Auto-skip");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocused("Sponsors: Auto-skip");
            assertEquals("AUTO", prefs.getString("mode:sponsor", null));
            key(KeyEvent.KEYCODE_DPAD_UP);
            awaitFocused("Uses SponsorBlock data");
            key(KeyEvent.KEYCODE_DPAD_UP);
            awaitFocused("Enable SponsorBlock");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("master off hides saved choices without erasing them", () -> !prefs.getBoolean("enabled", true)
                    && activeRoot() != null && find(activeRoot(), "Sponsors: Auto-skip") == null);
            awaitFocused("Enable SponsorBlock");
            key(KeyEvent.KEYCODE_BACK);
            awaitFocused("SponsorBlock");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitFocused("Enable SponsorBlock");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("reopening and enabling restores the saved category", () -> activeRoot() != null
                    && find(activeRoot(), "Sponsors: Auto-skip") != null);
        } finally {
            prefs.edit().clear().commit();
        }
    }

    @Test public void optInAskAndUndoUseRemoteAndTheSameNativePlayer() throws Exception {
        var prefs = test.getTargetContext().getSharedPreferences("sponsor_block", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        var request = new AtomicReference<Request>();
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            request.set(chain.request());
            return new Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create("""
                            [{"videoID":"fixture0002","segments":[{"category":"sponsor","actionType":"skip","segment":[0,16]}]},
                             {"videoID":"fixture0001","segments":[{"category":"sponsor","actionType":"skip","segment":[1,12],"videoDuration":18}]}]
                            """, MediaType.get("application/json"))).build();
        }).build();
        var seam = setTransport(client);
        try (var fixture = new TvAdaptivePlaybackFixture(test)) {
            TvPlaybackActivity.resolverForTest = (id, attempt) -> fixture.source();
            TvPlaybackActivity[] host = {null};
            try (var scenario = launch()) {
                scenario.onActivity(activity -> host[0] = activity);
                await("master-off playback advances into the segment", () -> {
                    var p = media(host[0]);
                    return p != null && p.getVideoSize().height > 0 && p.isPlaying() && p.getCurrentPosition() > 1500;
                });
                assertNull("master off must not make a lookup", request.get());
                test.runOnMainSync(() -> assertNull(find(host[0].getWindow().getDecorView(), SKIP)));
            }
            prefs.edit().putBoolean("enabled", true).putString("mode:sponsor", "OFF").commit();
            try (var scenario = launch()) {
                scenario.onActivity(activity -> host[0] = activity);
                await("all-Off playback advances", () -> {
                    var p = media(host[0]);
                    return p != null && p.isPlaying() && p.getCurrentPosition() > 300;
                });
                assertNull("all categories off must not make a lookup", request.get());
            }
            // No override: sponsors must default to Ask, not Auto.
            prefs.edit().remove("mode:sponsor").commit();
            try (var scenario = launch()) {
                scenario.onActivity(activity -> host[0] = activity);
                var activity = host[0];
                var root = activity.getWindow().getDecorView();
                await("SponsorBlock Ask action on the active playback window", () -> root.hasWindowFocus()
                        && find(root, SKIP) != null && media(activity).getVideoSize().height > 0);
                assertNotNull("opt-in sends a lookup", request.get());
                var url = request.get().url();
                assertEquals("https", url.scheme());
                assertEquals("sponsor.ajay.app", url.host());
                assertEquals("/api/skipSegments/2685", url.encodedPath());
                assertEquals("[\"sponsor\"]", url.queryParameter("categories"));
                assertEquals("[\"skip\"]", url.queryParameter("actionTypes"));
                assertNull(request.get().header("Authorization"));
                assertNull(request.get().header("Cookie"));
                await("center Play/Pause retains focus while the prompt appears", () -> centerFocused(root));
                key(KeyEvent.KEYCODE_DPAD_UP);
                await("D-pad Up focuses Skip Sponsors", () -> focused(root, SKIP));
                key(KeyEvent.KEYCODE_MEDIA_PAUSE);
                var player = new Player[1];
                var action = new View[1];
                var before = new long[1];
                var jumps = new long[]{-1, -1};
                await("same prompt remains focused on paused Ask segment", () -> {
                    var p = media(activity);
                    if (p.getPlayWhenReady() || p.getPlaybackState() != Player.STATE_READY || !focused(root, SKIP)) return false;
                    player[0] = p;
                    before[0] = p.getCurrentPosition();
                    action[0] = root.findFocus();
                    return before[0] > 1000 && before[0] < 11000;
                });
                test.runOnMainSync(() -> player[0].addListener(new Player.Listener() {
                    @Override public void onPositionDiscontinuity(Player.PositionInfo from, Player.PositionInfo to, int reason) {
                        if (reason != Player.DISCONTINUITY_REASON_SEEK) return;
                        if (to.positionMs == 12000) jumps[0] = from.positionMs;
                        else jumps[1] = to.positionMs;
                    }
                }));
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Center skips to 12 seconds and keeps the same button focused for Undo", () -> media(activity) == player[0]
                        && root.findFocus() == action[0] && focused(root, UNDO)
                        && player[0].getPlaybackState() == Player.STATE_READY && player[0].getCurrentPosition() == 12000);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                try {
                    await("Center restores the native pre-skip position", () -> media(activity) == player[0]
                            && jumps[0] > 1000 && jumps[1] == jumps[0]
                            && player[0].getPlaybackState() == Player.STATE_READY && player[0].getCurrentPosition() == jumps[0]);
                    await("Undo returns focus to center Play/Pause and removes the action", () -> centerFocused(root)
                            && find(root, SKIP) == null && find(root, UNDO) == null);
                } catch (AssertionError missing) {
                    test.runOnMainSync(() -> missing.addSuppressed(new AssertionError("paused=" + before[0]
                            + " forward origin=" + jumps[0] + " undo target=" + jumps[1]
                            + " settled=" + player[0].getCurrentPosition() + " center focused=" + centerFocused(root)
                            + " undo shown=" + (find(root, UNDO) != null))));
                    throw missing;
                }
                key(KeyEvent.KEYCODE_MEDIA_PLAY);
                await("the restored interval advances without re-skipping", () -> player[0].isPlaying()
                        && player[0].getCurrentPosition() > before[0] + 250 && player[0].getCurrentPosition() < 12000);
            }
        } finally {
            TvPlaybackActivity.resolverForTest = null;
            if (seam != null) seam.set(null, null);
            prefs.edit().clear().commit();
        }
    }

    @Test public void explicitAutoSkipWaitsForPlayAndRemoteUndoRestoresItsOwnOrigin() throws Exception {
        var prefs = test.getTargetContext().getSharedPreferences("sponsor_block", Context.MODE_PRIVATE);
        prefs.edit().clear().putBoolean("enabled", true).putString("mode:sponsor", "AUTO").commit();
        var transport = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create("""
                        [{"videoID":"fixture0001","segments":[{"category":"sponsor","actionType":"skip","segment":[6,12]}]}]
                        """, MediaType.get("application/json"))).build()).build();
        var seam = setTransport(transport);
        try (var fixture = new TvAdaptivePlaybackFixture(test)) {
            TvPlaybackActivity.resolverForTest = (id, attempt) -> fixture.source();
            try (var scenario = launch()) {
                var host = new TvPlaybackActivity[1];
                scenario.onActivity(activity -> host[0] = activity);
                var root = host[0].getWindow().getDecorView();
                var attached = new Player[1];
                await("Auto fixture initially plays before the interval", () -> {
                    var p = media(host[0]);
                    if (!centerFocused(root) || p == null || !p.isPlaying() || p.getVideoSize().height == 0) return false;
                    attached[0] = p;
                    return p.getCurrentPosition() < 6000;
                });
                var p = attached[0];
                key(KeyEvent.KEYCODE_MEDIA_PAUSE);
                await("native media pause", () -> !p.getPlayWhenReady());
                test.runOnMainSync(() -> p.seekTo(7500));
                await("paused inside the Auto interval without jumping", () -> p.getPlaybackState() == Player.STATE_READY
                        && p.getCurrentPosition() == 7500 && find(root, UNDO) == null);
                var origin = new long[]{-1};
                test.runOnMainSync(() -> p.addListener(new Player.Listener() {
                    @Override public void onPositionDiscontinuity(Player.PositionInfo before, Player.PositionInfo after, int reason) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK && after.positionMs == 12000 && origin[0] < 0) {
                            origin[0] = before.positionMs;
                            new android.os.Handler(p.getApplicationLooper()).post(p::pause);
                        }
                    }
                }));
                key(KeyEvent.KEYCODE_MEDIA_PLAY);
                await("Auto seek from inside the interval on the same player", () -> media(host[0]) == p
                        && origin[0] >= 7500 && origin[0] < 12000 && !p.getPlayWhenReady() && find(root, UNDO) != null);
                key(KeyEvent.KEYCODE_DPAD_UP);
                await("D-pad Up focuses Undo skip", () -> focused(root, UNDO));
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Undo restores the Auto seek's exact origin", () -> p.getPlaybackState() == Player.STATE_READY
                        && p.getCurrentPosition() == origin[0] && find(root, UNDO) == null);
                key(KeyEvent.KEYCODE_MEDIA_PLAY);
                await("restored Auto interval plays through without a skip loop", () -> p.isPlaying()
                        && p.getCurrentPosition() > origin[0] + 200 && p.getCurrentPosition() < 12000);
            }
        } finally {
            if (seam != null) seam.set(null, null);
            TvPlaybackActivity.resolverForTest = null;
            prefs.edit().clear().commit();
        }
    }

    private static boolean centerFocused(View root) {
        var focused = root.findFocus();
        return root.hasWindowFocus() && focused != null && focused.isShown()
                && focused.getId() == androidx.media3.ui.R.id.exo_play_pause;
    }

    // Keep this test installable on the unmodified RED app; it fails at the missing UI behavior.
    private static java.lang.reflect.Field setTransport(Call.Factory client) throws ReflectiveOperationException {
        try {
            var seam = Class.forName("com.everyonesoftware.yourtube.TvSponsorBlock").getDeclaredField("httpForTest");
            seam.setAccessible(true);
            seam.set(null, client);
            return seam;
        } catch (ClassNotFoundException baseline) { return null; }
    }

    private ActivityScenario<TvPlaybackActivity> launch() {
        return ActivityScenario.launch(new Intent(test.getTargetContext(), TvPlaybackActivity.class)
                .putExtra("video-id", ID).putExtra("video-title", "SponsorBlock fixture"));
    }

    private static Player media(TvPlaybackActivity activity) {
        return ((PlayerView) activity.findViewById(R.id.tv_player)).getPlayer();
    }

    private static View find(View view, String label) {
        if (view instanceof TextView text && view.isShown() && label.contentEquals(text.getText())) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), label);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean focused(View root, String label) {
        return root.hasWindowFocus() && root.findFocus() instanceof TextView text && label.contentEquals(text.getText());
    }

    private static View activeRoot() {
        return WindowInspector.getGlobalWindowViews().stream().filter(View::hasWindowFocus).findFirst().orElse(null);
    }

    private void awaitFocused(String label) { await("focus on " + label, () -> focusMatches(label)); }


    private static boolean focusMatches(String label) {
        var root = activeRoot();
        View focus = root == null ? null : root.findFocus();
        if (focus instanceof ListView list) focus = list.getSelectedView();
        return focus != null && (label.equals(focus.getContentDescription())
                || focus instanceof TextView text && label.contentEquals(text.getText()));
    }

    private void key(int code) {
        var now = SystemClock.uptimeMillis();
        var device = code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_CENTER
                ? InputDevice.SOURCE_DPAD : InputDevice.SOURCE_KEYBOARD;
        var down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0, -1, 0, 0, device);
        assertTrue(test.getUiAutomation().injectInputEvent(down, true));
        assertTrue(test.getUiAutomation().injectInputEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP), true));
    }

    private void await(String label, BooleanSupplier condition) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        boolean[] found = {false};
        do {
            test.runOnMainSync(() -> found[0] = condition.getAsBoolean());
            if (found[0]) return;
            SystemClock.sleep(35);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + label);
    }
}
