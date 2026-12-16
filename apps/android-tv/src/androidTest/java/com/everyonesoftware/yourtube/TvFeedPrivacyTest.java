package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public final class TvFeedPrivacyTest {
    private static final String BRAND = "Brand history fixture";
    private static final String OWNER = "Personal history fixture";
    private static final String CHECKING = "Checking YouTube sign-in…";
    private static final String RETRY = "Retry sign-in check";
    private static final String RESTORE_FAILED = "Couldn’t check the saved YouTube sign-ins on this TV.";
    private static final String BRAND_ACCOUNT = "Switch accounts. Current YouTube profile: Fixture Brand";

    @Test public void failedForegroundRestoreHidesHistoryAndOffersRetry() throws Exception {
        try (var fixture = new Fixture(); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var host = fixture.restoreHistory(scenario);
            await(host, BRAND, false);
            View[] retained = new View[1];
            onMain(() -> retained[0] = surface(host, BRAND, false));
            scenario.moveToState(Lifecycle.State.CREATED);
            try (var blocked = new WorkerBlock()) {
                scenario.moveToState(Lifecycle.State.RESUMED);
                await(host, CHECKING, false);
                assertAbsent(host, BRAND, "Refresh History", BRAND_ACCOUNT);
                assertEquals(1, fixture.browseCount.get());
            }
            await(host, BRAND, false);
            onMain(() -> assertSame(retained[0], surface(host, BRAND, false)));
            assertEquals(1, fixture.browseCount.get());

            scenario.moveToState(Lifecycle.State.CREATED);
            byte[] saved = Files.readAllBytes(fixture.vault.toPath());
            Files.write(fixture.vault.toPath(), new byte[]{0});
            try {
                scenario.moveToState(Lifecycle.State.RESUMED);
                await(host, RESTORE_FAILED, false);
                assertAbsent(host, BRAND, "Refresh History", CHECKING, BRAND_ACCOUNT);
                assertEquals(1, fixture.browseCount.get());
            } finally {
                Files.write(fixture.vault.toPath(), saved);
            }
            try (var blocked = new WorkerBlock()) {
                clickRetryWithRemote(host);
                await(host, CHECKING, false);
                assertAbsent(host, BRAND, "Refresh History", BRAND_ACCOUNT);
                assertEquals(1, fixture.browseCount.get());
            }
            await(host, BRAND, false);
            // A failed vault read invalidates the selection epoch. Even the same saved profile
            // must now fetch fresh rows rather than expose cards from the invalidated epoch.
            onMain(() -> assertNotSame(retained[0], surface(host, BRAND, false)));
            assertEquals(2, fixture.browseCount.get());
        }
    }

    @Test public void delayedDialogCommitCannotEnableHistoryUntilForegroundRestore() throws Exception {
        try (var fixture = new Fixture(); var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            var host = fixture.restoreHistory(scenario);
            await(host, BRAND, false);
            View[] editor = new View[1];
            onMain(() -> editor[0] = surface(host, "Search loaded History", false));
            assertNotNull(editor[0]);
            click(host, BRAND_ACCOUNT, false);
            click(host, "Switch YouTube profile", true);
            await(host, "Fixture Owner · Personal profile", true);
            try (var commit = new WorkerBlock()) {
                click(host, "Fixture Owner · Personal profile", true);
                scenario.moveToState(Lifecycle.State.CREATED);
                assertAbsent(host, BRAND, OWNER, "Refresh History");
                try (var restore = new WorkerBlock(false)) {
                    commit.release.countDown();
                    restore.awaitEntered();
                    // The profile commit is durable and its dialog callback has drained. The next
                    // directory read is held until both the stopped and resumed views are checked.
                    onMain(() -> assertEquals("Stopped dialog commit exposed the History editor",
                            View.GONE, editor[0].getVisibility()));
                    assertAbsent(host, BRAND, OWNER, "Refresh History");
                    scenario.moveToState(Lifecycle.State.RESUMED);
                    await(host, CHECKING, false);
                    assertAbsent(host, BRAND, OWNER, "Refresh History", BRAND_ACCOUNT);
                    onMain(() -> assertNull(surface(host, "Choose a YouTube profile", true)));
                    assertEquals(1, fixture.browseCount.get());
                }
            }
            await(host, OWNER, false);
            assertAbsent(host, BRAND, CHECKING);
            assertEquals(2, fixture.browseCount.get());
        }
    }

    @Test public void reconnectIsNotPresentedAsTransientHistoryRefresh() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.rejectRefresh = true;
            try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
                var host = fixture.restoreHistory(scenario);
                await(host, BRAND_ACCOUNT, false);
                await(host, "YouTube could not renew this sign-in. Sign out of this account on this TV and connect it again.", false);
                await(host, "Manage YouTube accounts", false);
                assertAbsent(host, BRAND, "Couldn’t refresh History.", "Refresh History");
                click(host, "Manage YouTube accounts", false);
                await(host, "Switch YouTube profile", true);
                assertEquals(0, fixture.browseCount.get());
            }
        }
    }


    private static LivingRoomActivity host(ActivityScenario<LivingRoomActivity> scenario) {
        LivingRoomActivity[] result = new LivingRoomActivity[1];
        scenario.onActivity(activity -> result[0] = activity);
        return result[0];
    }

    private static final class WorkerBlock implements AutoCloseable {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch entered = new CountDownLatch(1);
        WorkerBlock() throws InterruptedException { this(true); }
        WorkerBlock(boolean wait) throws InterruptedException {
            TvAccounts.WORKER.submit(() -> {
                entered.countDown();
                assertTrue("Credential worker barrier timed out", release.await(15, TimeUnit.SECONDS));
                return null;
            });
            if (wait) awaitEntered();
        }
        void awaitEntered() throws InterruptedException {
            if (!entered.await(5, TimeUnit.SECONDS)) {
                release.countDown();
                fail("Credential worker did not reach the barrier");
            }
        }
        @Override public void close() { release.countDown(); }
    }

    private static final class Fixture implements AutoCloseable {
        final AtomicInteger browseCount = new AtomicInteger();
        final AtomicInteger unexpectedRequests = new AtomicInteger();
        final TvAccounts seed;
        TvAccounts.Account saved;
        final File vault;
        volatile boolean rejectRefresh;

        Fixture() {
            var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
            vault = new File(root, "accounts.enc");
            seed = new TvAccounts(root, context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
            TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
                case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
                case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
                case "/o/oauth2/token" -> rejectRefresh ? reply(400, "{\"error\":\"invalid_grant\"}")
                        : reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                case "/youtubei/v1/account/accounts_list" -> reply(200, """
                        {"contents":[{"accountItemSectionRenderer":{"contents":[
                          {"accountItem":{"accountName":"Fixture Brand","channelHandle":"@fixture",
                            "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[
                              {"pageIdToken":{"pageId":"fixture-brand-route"}}]}}}},
                          {"accountItem":{"accountName":"Fixture Owner"}}
                        ]}}]}
                        """);
                case "/youtubei/v1/browse" -> {
                    if (!body.contains("\"FEhistory\"")) {
                        unexpectedRequests.incrementAndGet();
                        throw new AssertionError("Only History may browse in this fixture");
                    }
                    String route = headers.get("X-Goog-PageId");
                    assertTrue(route == null || route.equals("fixture-brand-route"));
                    browseCount.incrementAndGet();
                    yield reply(200, """
                            {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                              "gridRenderer":{"items":[{"videoRenderer":{"videoId":"fixture0004","title":"%s"}}]}
                            }}}}}}
                            """.formatted(route == null ? OWNER : BRAND));
                }
                default -> {
                    unexpectedRequests.incrementAndGet();
                    throw new AssertionError("Unexpected provider request in privacy fixture");
                }
            };
            VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                    .body(ResponseBody.create(new byte[0], null)).build()).build();
        }

        LivingRoomActivity restoreHistory(ActivityScenario<LivingRoomActivity> scenario) throws Exception {
            // Restore directly into History so Home cannot consume the first refresh.
            var signedOut = host(scenario);
            click(signedOut, "History", false);
            await(signedOut, "Connect YouTube in Settings to see your watch history.", false);
            saved = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                    .get(10, TimeUnit.SECONDS).active();
            scenario.recreate();
            return host(scenario);
        }

        @Override public void close() throws Exception {
            try {
                if (saved != null) TvAccounts.WORKER.submit(() -> seed.signOut(saved.id())).get(10, TimeUnit.SECONDS);
            }
            finally {
                TvAccounts.transportForTest = null;
                VideoThumbnails.httpForTest = null;
            }
            assertEquals(0, unexpectedRequests.get());
        }
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }

    private static void click(LivingRoomActivity host, String label, boolean dialog) {
        await(host, label, dialog);
        onMain(() -> assertTrue("Could not activate " + label, surface(host, label, dialog).performClick()));
    }

    private static void clickRetryWithRemote(LivingRoomActivity host) {
        await(host, RETRY, false);
        onMain(() -> assertTrue(surface(host, "History", false).requestFocus()));
        var device = InstrumentationRegistry.getInstrumentation();
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
        onMain(() -> assertSame(surface(host, RETRY, false), host.getCurrentFocus()));
        device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static void await(LivingRoomActivity host, String label, boolean dialog) {
        long deadline = SystemClock.uptimeMillis() + 7000;
        boolean[] present = new boolean[1];
        do {
            onMain(() -> present[0] = surface(host, label, dialog) != null);
            if (present[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing visible TV control: " + label);
    }

    private static void assertAbsent(LivingRoomActivity host, String... labels) {
        onMain(() -> {
            for (var label : labels) assertNull("Unexpected visible TV control: " + label, surface(host, label, false));
        });
    }

    private static View surface(LivingRoomActivity host, String label, boolean dialog) {
        var main = host.getWindow().getDecorView();
        if (!dialog) return find(main, label);
        for (var window : WindowInspector.getGlobalWindowViews()) {
            if (window == main) continue;
            var match = find(window, label);
            if (match != null) return match;
        }
        return null;
    }

    private static View find(View root, String label) {
        if (!root.isShown()) return null;
        if (label.equals(root.getContentDescription()) || root instanceof TextView text && label.equals(text.getText())) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var result = find(group.getChildAt(i), label);
            if (result != null) return result;
        }
        return null;
    }

    private static void onMain(Runnable run) {
        AssertionError[] failure = new AssertionError[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try { run.run(); } catch (AssertionError error) { failure[0] = error; }
        });
        if (failure[0] != null) throw failure[0];
    }
}
