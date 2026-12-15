package com.everyonesoftware.yourtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvProfilePhotoTest {
    private static final String OWNER = "https://lh3.googleusercontent.com/fixture-owner";
    private static final String BRAND = "https://yt3.ggpht.com/fixture-brand";
    private final AtomicInteger unexpectedProviderRequests = new AtomicInteger();

    @Before public void blockProviderTraffic() {
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            unexpectedProviderRequests.incrementAndGet();
            throw new AssertionError("Unexpected provider request in avatar fixture");
        };
    }

    @After public void clearProviderFixture() {
        TvAccounts.transportForTest = null;
        assertEquals(0, unexpectedProviderRequests.get());
    }

    @Test public void accountPhotoBelongsToItsOwnIdentityAndRejectsForeignOrigins() throws Exception {
        var auth = new TvYouTubeAuth((uri, headers, body, limit) -> new TvYouTubeAuth.Reply(200,
                switch (uri.getPath()) {
                    case "/tv" -> "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>";
                    case "/s/tv/fixture/base.js" -> "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"";
                    case "/youtubei/v1/account/accounts_list" -> """
                            {"contents":[{"accountItemSectionRenderer":{"contents":[
                              {"accountItem":{"accountName":"Owner","accountPhoto":{"thumbnails":[
                                {"url":"https://lh3.googleusercontent.com.invalid/foreign"},
                                {"url":"//lh3.googleusercontent.com/fixture-owner"}]}}},
                              {"accountItem":{"accountName":"Brand","accountPhoto":{"thumbnails":[
                                {"url":"https://yt3.ggpht.com/fixture-brand"}]},
                                "serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[{"pageIdToken":{"pageId":"brand-route"}}]}}}},
                              {"accountItem":{"accountName":"Missing","accountPhoto":{"thumbnails":[
                                {"url":"https://lh3.googleusercontent.com:444/off-port"},
                                {"url":"https://lh3.googleusercontent.com/with-query?private=fixture"}]},
                                "decoy":{"accountPhoto":{"thumbnails":[{"url":"https://lh3.googleusercontent.com/decoy"}]}}}}
                            ]}}]}
                            """;
                    default -> throw new AssertionError("Unexpected provider request");
                }), System::currentTimeMillis, Thread::sleep);
        var identities = auth.identities(new YouTubeAuth.Session("fixture-access", "fixture-grant", Long.MAX_VALUE));
        assertEquals(OWNER, identities.get(0).photoUrl());
        assertEquals(BRAND, identities.get(1).photoUrl());
        assertNull(identities.get(2).photoUrl());
    }

    @Test public void headerShowsGoogleOwnerPhotoWhileBrandProfileIsSelected() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var accounts = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new YouTubeAuth() {
            @Override public Authorization begin(String deviceId) {
                return new Authorization("ABC-123", URI.create("https://www.youtube.com/activate"),
                        "fixture-device", Long.MAX_VALUE, 5);
            }
            @Override public Session complete(Authorization authorization) { return grant(); }
            @Override public Session refresh(String token) { throw new AssertionError("An approved photo needs no refresh"); }
            @Override public List<Identity> identities(Session session) {
                return List.of(new Identity("Fixture Brand", null, "brand-route", BRAND),
                        new Identity("Fixture Owner", null, null, OWNER));
            }
            @Override public HomePage homePage(Session session, Identity identity, String cursor) {
                throw new AssertionError("Unexpected Home request");
            }
            @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) {
                throw new AssertionError("Unexpected History request");
            }
            private Session grant() { return new Session("fixture-access", "fixture-grant", Long.MAX_VALUE); }
        });
        var image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.GREEN);
        var png = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, png));
        var requested = new AtomicBoolean();
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            requested.set(true);
            assertEquals(OWNER, request.url().toString());
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(png.toByteArray(), MediaType.get("image/png"))).build();
        }).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSignedOutSettings(scenario);
            seedAccount(accounts);
            scenario.recreate();
            var headerSeen = new AtomicBoolean();
            var rendered = new AtomicBoolean();
            long until = android.os.SystemClock.uptimeMillis() + 5000;
            while (!rendered.get() && android.os.SystemClock.uptimeMillis() < until) {
                scenario.onActivity(activity -> {
                    View avatar = described(activity.getWindow().getDecorView(), "Current YouTube profile: Fixture Brand");
                    if (avatar == null) return;
                    headerSeen.set(true);
                    var photo = (ImageView) ((ViewGroup) avatar.getParent()).getChildAt(2);
                    rendered.set(photo.getDrawable() instanceof android.graphics.drawable.BitmapDrawable bitmap
                            && bitmap.getBitmap().getPixel(0, 0) == Color.GREEN);
                });
                if (!rendered.get()) android.os.SystemClock.sleep(50);
            }
            assertTrue("Saved brand profile was restored", headerSeen.get());
            assertTrue("Visible header requested artwork without another user action", requested.get());
            assertTrue("Owner photo replaced the header placeholder", rendered.get());
            scenario.onActivity(activity -> {
                View avatar = described(activity.getWindow().getDecorView(), "Current YouTube profile: Fixture Brand");
                assertNotNull(avatar);
                assertTrue("Photo leaves the account action focusable", avatar.requestFocus());
                assertTrue(avatar.isFocused());
            });
        } finally {
            clean(accounts);
        }
    }

    @Test public void coldRestoreDoesNotDispatchProviderWorkForMissingArtwork() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        String slot = java.util.UUID.randomUUID().toString();
        String otherSlot = java.util.UUID.randomUUID().toString();
        var requests = new AtomicInteger();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            requests.incrementAndGet();
            throw new java.io.IOException();
        };
        var accounts = new TvAccounts(context);
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSignedOutSettings(scenario);
            TvAccounts.WORKER.submit(() -> {
                assertNull(accounts.load().active());
                var row = new org.json.JSONObject().put("slot", slot).put("account", "Cold owner")
                        .put("profile", "Cold owner").put("grant", "fixture-cold-grant")
                        .put("route", org.json.JSONObject.NULL).put("refreshing", false);
                var other = new org.json.JSONObject(row.toString()).put("slot", otherSlot)
                        .put("account", "Other cold owner").put("profile", "Other cold owner")
                        .put("grant", "fixture-other-grant");
                new TvAccountStore(root, alias).save(new org.json.JSONArray().put(row).put(other).toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return null;
            }).get(10, TimeUnit.SECONDS);
            scenario.recreate();
            awaitHeader(scenario, "Cold owner", false);
            TvAccounts.WORKER.submit(() -> {}).get(10, TimeUnit.SECONDS);
            assertEquals("Cold header restore must not contact the OAuth provider", 0, requests.get());
            openSwitcher(scenario, "Cold owner");
            clickText("Other cold owner\nYouTube profile: Other cold owner");
            awaitHeader(scenario, "Other cold owner", false);
            TvAccounts.WORKER.submit(() -> {}).get(10, TimeUnit.SECONDS);
            assertEquals("Switching to another uncached account must not contact the OAuth provider", 0, requests.get());
        } finally { clean(accounts); }
    }

    @Test public void homeLoadsMissingOwnerPictureUsingOnlyItsExistingSession() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        String slot = java.util.UUID.randomUUID().toString();
        var renewals = new AtomicInteger();
        var lookups = new AtomicInteger();
        TvAccounts.transportForTest = (TvAccounts.OwnerPhotoFixtureTransport) (uri, headers, body, limit) ->
                new TvYouTubeAuth.Reply(200, switch (uri.getPath()) {
                    case "/tv" -> "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>";
                    case "/s/tv/fixture/base.js" -> "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"";
                    case "/o/oauth2/token" -> {
                        renewals.incrementAndGet();
                        yield "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}";
                    }
                    case "/youtubei/v1/browse" -> """
                            {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                              "sectionListRenderer":{"contents":[]}}}}}}}
                            """;
                    case "/youtubei/v1/account/accounts_list" -> {
                        assertEquals(1, renewals.get());
                        assertEquals("Bearer fixture-access", headers.get("Authorization"));
                        lookups.incrementAndGet();
                        yield """
                                {"contents":[{"accountItemSectionRenderer":{"contents":[{"accountItem":{
                                  "accountName":"Cold owner","accountPhoto":{"thumbnails":[{"url":"%s"}]}
                                }}]}}]}
                                """.formatted(OWNER);
                    }
                    default -> throw new AssertionError("Unexpected provider request");
                });
        var accounts = new TvAccounts(context);
        var photos = useGreenArtwork();
        try {
            TvAccounts.WORKER.submit(() -> {
                assertNull(accounts.load().active());
                var row = new org.json.JSONObject().put("slot", slot).put("account", "Cold owner")
                        .put("profile", "Cold owner").put("grant", "fixture-cold-grant")
                        .put("route", org.json.JSONObject.NULL).put("refreshing", false);
                new TvAccountStore(root, alias).save(new org.json.JSONArray().put(row).toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                return null;
            }).get(10, TimeUnit.SECONDS);
            try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
                awaitHeader(scenario, "Cold owner", true);
                assertEquals(1, renewals.get());
                assertEquals(1, lookups.get());
                assertEquals(List.of(OWNER), photos);
                assertEquals(OWNER, TvAccounts.WORKER.submit(() -> accounts.load().activePhoto()).get(10, TimeUnit.SECONDS));
                var store = new TvAccountStore(new File(root, "artwork"), alias + ".artwork", slot + ".enc");
                var cached = new org.json.JSONObject(new String(store.load(), java.nio.charset.StandardCharsets.UTF_8));
                assertEquals(OWNER, cached.getString("source"));
            }
        } finally {
            TvAccounts.transportForTest = null;
            clean(accounts);
        }
    }

    @Test public void signOutRebindsTheRemainingAccountsArtwork() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var accounts = savedAccountsFixture(context);
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSignedOutSettings(scenario);
            TvAccounts.WORKER.submit(() -> {
                assertNull(accounts.load().active());
                accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0);
                accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0);
                return null;
            }).get(10, TimeUnit.SECONDS);
            var photos = useGreenArtwork();
            scenario.recreate();
            awaitHeader(scenario, "Photo Second", true);
            openSwitcher(scenario, "Photo Second");
            clickText("Sign out");
            clickText("Sign out on this TV");
            awaitHeader(scenario, "Photo First", true);
            assertEquals(List.of(BRAND, OWNER), photos);
            assertEquals("Photo First", TvAccounts.WORKER.submit(() -> accounts.load().active().profileLabel())
                    .get(10, TimeUnit.SECONDS));
        } finally { clean(accounts); }
    }

    @Test public void explicitProfileLookupRebindsArtworkWithoutChangingSelection() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var accounts = savedAccountsFixture(context);
        var requests = new java.util.ArrayList<String>();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            requests.add(uri.getPath());
            return new TvYouTubeAuth.Reply(200, switch (uri.getPath()) {
                case "/tv" -> "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>";
                case "/s/tv/fixture/base.js" -> "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"";
                case "/o/oauth2/token" -> "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}";
                case "/youtubei/v1/account/accounts_list" -> """
                        {"contents":[{"accountItemSectionRenderer":{"contents":[{"accountItem":{
                          "accountName":"Photo First","accountPhoto":{"thumbnails":[
                            {"url":"https://lh3.googleusercontent.com/fixture-replacement"}]}
                        }}]}}]}
                        """;
                default -> throw new AssertionError("Unexpected provider request");
            });
        };
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSignedOutSettings(scenario);
            var active = seedAccount(accounts);
            var photos = useGreenArtwork();
            scenario.recreate();
            awaitHeader(scenario, "Photo First", true);
            openSwitcher(scenario, "Photo First");
            clickText("Switch YouTube profile");
            awaitText("Choose a YouTube profile");
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            awaitText("Account connected.");
            long until = android.os.SystemClock.uptimeMillis() + 5000;
            while (photos.size() < 2 && android.os.SystemClock.uptimeMillis() < until) android.os.SystemClock.sleep(50);
            assertEquals(List.of(OWNER, "https://lh3.googleusercontent.com/fixture-replacement"), photos);
            awaitHeader(scenario, "Photo First", true);
            assertEquals(active, TvAccounts.WORKER.submit(() -> accounts.load().active()).get(10, TimeUnit.SECONDS));
            assertEquals(List.of("/tv", "/s/tv/fixture/base.js", "/o/oauth2/token",
                    "/youtubei/v1/account/accounts_list"), requests);
        } finally { clean(accounts); }
    }

    private static TvAccounts.Account seedAccount(TvAccounts accounts) throws Exception {
        return TvAccounts.WORKER.submit(() -> {
            assertNull("The fixture needs an empty TV install", accounts.load().active());
            return accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0).active();
        }).get(10, TimeUnit.SECONDS);
    }

    private static void openSignedOutSettings(ActivityScenario<LivingRoomActivity> scenario) {
        // Preserve Settings through recreation so a cold avatar restore is independent of Home browsing.
        scenario.onActivity(activity -> {
            View settings = described(activity.getWindow().getDecorView(), "Settings");
            assertNotNull(settings);
            assertTrue(settings.performClick());
        });
        awaitText("Connect YouTube");
    }

    private static TvAccounts savedAccountsFixture(android.content.Context context) {
        return new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new YouTubeAuth() {
            private int count;
            @Override public Authorization begin(String id) {
                return new Authorization("ABC-123", URI.create("https://www.youtube.com/activate"),
                        "fixture-device", Long.MAX_VALUE, 5);
            }
            @Override public Session complete(Authorization ignored) {
                return new Session("fixture-access", "fixture-grant-" + ++count, Long.MAX_VALUE);
            }
            @Override public List<Identity> identities(Session session) {
                return List.of(count == 1 ? new Identity("Photo First", null, null, OWNER)
                        : new Identity("Photo Second", null, null, BRAND));
            }
            @Override public Session refresh(String grant) { throw new AssertionError("Unexpected refresh"); }
            @Override public HomePage homePage(Session session, Identity identity, String cursor) { throw new AssertionError(); }
            @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) {
                throw new AssertionError();
            }
        });
    }

    private static List<String> useGreenArtwork() {
        var image = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.GREEN);
        var png = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, png));
        var photos = new java.util.concurrent.CopyOnWriteArrayList<String>();
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            photos.add(request.url().toString());
            assertNull(request.header("Authorization"));
            assertNull(request.header("Cookie"));
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(png.toByteArray(), MediaType.get("image/png"))).build();
        }).build();
        return photos;
    }

    private static void clean(TvAccounts accounts) throws Exception {
        VideoThumbnails.httpForTest = null;
        TvAccounts.WORKER.submit(() -> {
            for (var row : accounts.load().accounts()) accounts.signOut(row.id());
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    private static void awaitHeader(ActivityScenario<LivingRoomActivity> scenario, String name, boolean bitmap) {
        var ready = new AtomicBoolean();
        long until = android.os.SystemClock.uptimeMillis() + 5000;
        do {
            scenario.onActivity(activity -> {
                View avatar = described(activity.getWindow().getDecorView(), "Current YouTube profile: " + name);
                if (avatar == null) return;
                var image = (ImageView) ((ViewGroup) avatar.getParent()).getChildAt(2);
                ready.set((image.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) == bitmap);
            });
            if (ready.get()) return;
            android.os.SystemClock.sleep(50);
        } while (android.os.SystemClock.uptimeMillis() < until);
        assertTrue("Header has expected artwork state for " + name, ready.get());
    }

    private static void openSwitcher(ActivityScenario<LivingRoomActivity> scenario, String name) {
        scenario.onActivity(activity -> {
            View avatar = described(activity.getWindow().getDecorView(), "Current YouTube profile: " + name);
            assertNotNull(avatar);
            assertTrue(avatar.performClick());
        });
    }

    private static void awaitText(String label) { findText(label); }

    private static void clickText(String label) {
        assertTrue(findText(label).performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
    }

    private static android.view.accessibility.AccessibilityNodeInfo findText(String label) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long until = android.os.SystemClock.uptimeMillis() + 5000;
        do {
            var root = automation.getRootInActiveWindow();
            if (root != null) for (var node : root.findAccessibilityNodeInfosByText(label)) {
                if (label.contentEquals(node.getText() == null ? "" : node.getText())) return node;
            }
            android.os.SystemClock.sleep(50);
        } while (android.os.SystemClock.uptimeMillis() < until);
        throw new AssertionError("Missing visible action or label: " + label);
    }

    private static View described(View root, String suffix) {
        CharSequence description = root.getContentDescription();
        if (description != null && description.toString().endsWith(suffix)) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View found = described(group.getChildAt(i), suffix);
            if (found != null) return found;
        }
        return null;
    }
}
