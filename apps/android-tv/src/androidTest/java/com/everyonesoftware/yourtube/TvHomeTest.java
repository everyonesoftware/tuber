package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.lifecycle.Lifecycle;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class TvHomeTest {
    @Before public void isolateWatchLookups() { VideoPublicationDates.httpForTest = noDateReplies(); }
    @After public void resetWatchLookups() { VideoPublicationDates.httpForTest = null; }

    static OkHttpClient noDateReplies() {
        return new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
    }

    @Test public void homeShowsSuppliedPublicationMetadataWithoutWatchRequests() throws Exception {
        publicationCards(false);
    }

    @Test public void visibleHomeCardAppliesPublicFallbackWithoutMovingDpadFocus() throws Exception {
        publicationCards(true);
    }

    private static void publicationCards(boolean fallback) throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(5, TimeUnit.SECONDS).active();
        var browse = new AtomicInteger();
        var watches = new AtomicInteger();
        var firstWatch = new AtomicReference<okhttp3.Call>();
        var watchEntered = new CountDownLatch(1);
        var releaseWatch = new CountDownLatch(1);
        String exact = java.time.LocalDate.now().minusWeeks(1).toString();
        String page = """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                  "sectionListRenderer":{"contents":[{"shelfRenderer":{"title":"Recommended",
                    "content":{"horizontalListRenderer":{"items":[
                      {"videoRenderer":{"videoId":"fixture0001","title":"Supplied recommendation",
                        "shortBylineText":"Channel","publishedTimeText":"2 days ago","publishDate":"%s"}},
                      {"videoRenderer":{"videoId":"fixture0002","title":"Date recommendation",
                        "shortBylineText":"Channel",%s}}
                    ]}}}}]}
                }}}}}}
                """.formatted(exact, fallback ? "\"publishDate\":\"not-a-date\"" : "\"publishDate\":\"" + exact + "\"");
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                assertTrue(body.contains("\"browseId\":\"default\""));
                browse.incrementAndGet();
                yield reply(200, page);
            }
            default -> throw new AssertionError("Unexpected Home provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        var validWatch = new AtomicBoolean();
        VideoPublicationDates.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            if (watches.incrementAndGet() == 1) {
                firstWatch.set(chain.call());
                validWatch.set(request.method().equals("GET")
                        && request.url().toString().equals("https://www.youtube.com/watch?v=fixture0002&hl=en")
                        && request.header("Authorization") == null && request.header("Cookie") == null
                        && request.header("Referer") == null && request.header("X-Goog-PageId") == null);
            }
            watchEntered.countDown();
            try {
                if (!releaseWatch.await(12, TimeUnit.SECONDS)) throw new IOException("Watch fixture timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            String html = "<head><link href='https://www.youtube.com/watch?v=fixture0002' rel='canonical'>"
                    + "<meta content='" + exact + "' itemprop='datePublished'></head>";
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(ResponseBody.create(html, MediaType.get("text/html"))).build();
        }).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Supplied recommendation, Channel, 2 days ago", false);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Refresh recommendations", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "Supplied recommendation, Channel, 2 days ago", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            var original = new AtomicReference<View>();
            if (fallback) {
                await(scenario, "Date recommendation, Channel", true);
                scenario.onActivity(activity -> original.set(activity.getCurrentFocus()));
                assertTrue("Visible missing-date card did not dispatch its watch lookup", watchEntered.await(4, TimeUnit.SECONDS));
                assertTrue("Watch lookup must use the exact credential-free GET", validWatch.get());
                releaseWatch.countDown();
            }
            await(scenario, "Date recommendation, Channel, 1 week ago", true);
            int beforeFocus = watches.get();
            scenario.onActivity(activity -> {
                var card = (TextView) activity.getCurrentFocus();
                if (fallback) assertSame(original.get(), card);
                assertTrue(card.getText().toString().contains("1 week ago"));
                assertNotNull(card.getTooltipText());
            });
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Supplied recommendation, Channel, 2 days ago", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Date recommendation, Channel, 1 week ago", true);
            assertEquals("Moving focus must not dispatch an extra watch lookup", beforeFocus, watches.get());
            assertEquals("Publication request count; first call cancelled: "
                    + (firstWatch.get() != null && firstWatch.get().isCanceled()), fallback ? 1 : 0, beforeFocus);
            assertEquals("Moving focus must not refresh Home", 1, browse.get());
        } finally {
            releaseWatch.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(5, TimeUnit.SECONDS);
        }
    }

    private static final String PAGE = """
            {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
              "sectionListRenderer":{"contents":[
                {"shelfRenderer":{"title":"Recommended","content":{"horizontalListRenderer":{"items":[
                  {"videoRenderer":{"videoId":"fixture0001","title":"A recommendation"}},
                  {"videoRenderer":{"videoId":"fixture0002","title":"A second recommendation"}}
                ]}}}},
                {"shelfRenderer":{"title":"Shorts","content":{"horizontalListRenderer":{"items":[
                  {"videoRenderer":{"videoId":"fixture0003","title":"A short"}}
                ]}}}}
              ]}
            }}}}}}
            """;

    @Test public void refreshReadsSelectedProfileAndRendersBrowsableShelves() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        var seed = new TvAccounts(root, alias, new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0)).get().active();
        AtomicInteger refresh = new AtomicInteger(), browse = new AtomicInteger();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> {
                assertTrue("Refresh must be marked before dispatch", stored(root, alias).optBoolean("refreshing"));
                assertEquals(1, refresh.incrementAndGet());
                yield reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            }
            case "/youtubei/v1/browse" -> {
                assertFalse("Replacement must be committed before browsing", stored(root, alias).optBoolean("refreshing"));
                assertEquals("fixture-rotated", stored(root, alias).optString("grant"));
                assertEquals("Bearer fixture-access", headers.get("Authorization"));
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    assertEquals("default", request.getString("browseId"));
                    assertEquals("fixture-brand-route", request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected Home request shape"); }
                yield browse.incrementAndGet() == 2 ? reply(503, "{}") : reply(200, PAGE);
            }
            default -> throw new AssertionError("Home must not enumerate profiles or access other endpoints");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        var player = new CountDownLatch(1);
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            assertEquals("fixture0001", id);
            player.countDown();
            throw new IOException("Synthetic unavailable media");
        };
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "A recommendation", false);
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                for (String removed : new String[]{"Browse", "From your subscriptions", "Open Search", "View subscriptions"}) {
                    assertFalse("Unexpected Home control: " + removed, has(decor, removed, false));
                }
                var heading = new android.graphics.Rect();
                var refreshButton = new android.graphics.Rect();
                assertTrue("Recommended heading is in the initial viewport", bounds(decor, "Recommended", heading));
                assertTrue("Refresh remains visible", bounds(decor, "Refresh recommendations", refreshButton));
                assertTrue("Refresh belongs beside the shelf heading, not above it",
                        refreshButton.left >= heading.right && refreshButton.top < heading.bottom && heading.top < refreshButton.bottom);
            });
            assertEquals(1, refresh.get());
            assertEquals(1, browse.get());
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Refresh recommendations", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "A recommendation", true);
            View[] origin = new View[1];
            scenario.onActivity(activity -> origin[0] = activity.getCurrentFocus());
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("Home card did not open the native player", player.await(5, TimeUnit.SECONDS));
            assertEquals("Playing must not refresh recommendations", 1, browse.get());
            awaitPlaybackWindow();
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            await(scenario, "A recommendation", true);
            scenario.onActivity(activity -> assertSame(origin[0], activity.getCurrentFocus()));
            TvAccounts.WORKER.submit(() -> {}).get(5, TimeUnit.SECONDS);
            device.waitForIdleSync();
            assertEquals("Returning from playback must not refresh Home", 1, browse.get());
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A second recommendation", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "A short", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Refresh recommendations", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh recommendations.", false);
            await(scenario, "A recommendation", false);
            assertEquals(1, refresh.get());
            assertEquals(2, browse.get());
            scenario.moveToState(Lifecycle.State.CREATED);
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get();
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, "Home", true);
            scenario.onActivity(activity -> assertFalse(has(activity.getWindow().getDecorView(), "A recommendation", false)));
        } finally {
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get();
        }
    }

    @Test public void heldHomeDoesNotBlockAccountSwitchOrRenderOnTheNewProfile() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        var fake = new TvAccountsTest.Fixture();
        var seed = new TvAccounts(root, alias, fake);
        TvAccounts.WORKER.submit(() -> {
            var first = seed.choose(seed.profiles(seed.approve(seed.begin())), 0).active();
            fake.second = true;
            seed.choose(seed.profiles(seed.approve(seed.begin())), 0);
            return seed.switchTo(first.id());
        }).get();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var answered = new java.util.concurrent.CountDownLatch(1);
        var cancelled = new java.util.concurrent.CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                if (headers.get("X-Goog-PageId") == null) {
                    yield reply(200, PAGE.replace("A recommendation", "New-profile recommendation")
                            .replace("A second recommendation", "New-profile second recommendation")
                            .replace("A short", "New-profile short"));
                }
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                entered.countDown();
                try {
                    assertTrue(release.await(20, java.util.concurrent.TimeUnit.SECONDS));
                } catch (InterruptedException retired) {
                    cancelled.countDown();
                    // Simulate a reply already in flight when cancellation reaches the transport.
                    assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS));
                }
                answered.countDown();
                yield reply(200, PAGE);
            }
            default -> throw new AssertionError("Unexpected provider request");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Refresh recommendations", false);
            assertTrue(entered.await(8, java.util.concurrent.TimeUnit.SECONDS));
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Switch accounts. Current YouTube profile: Fixture Brand", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitDialog("Fixture Owner\nYouTube profile: Fixture Brand · Active");
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitDialog("Fixture Second\nYouTube profile: Fixture Second");
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Switch accounts. Current YouTube profile: Fixture Second", true);
            assertTrue("Profile switch must cancel the retired Home read", cancelled.await(5, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            assertTrue(answered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            await(scenario, "New-profile recommendation", false);
            scenario.onActivity(activity -> assertFalse(has(activity.getWindow().getDecorView(), "A recommendation", false)));
        } finally {
            release.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> {
                for (var account : seed.load().accounts()) seed.signOut(account.id());
                return null;
            }).get();
        }
    }

    @Test public void homeOnlyLoadsOnCommittedHomeVisits() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        var seed = new TvAccounts(root, context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var requests = new AtomicInteger();
        var browse = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            requests.incrementAndGet();
            return switch (uri.getPath()) {
                case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
                case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
                case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                case "/youtubei/v1/browse" -> {
                    switch (browse.incrementAndGet()) {
                        case 1 -> {
                            entered.countDown();
                            try { assertTrue(release.await(12, TimeUnit.SECONDS)); }
                            catch (InterruptedException retired) {
                                cancelled.countDown();
                                assertTrue(release.await(5, TimeUnit.SECONDS));
                            }
                            yield reply(200, PAGE.replace("A recommendation", "Retired Home recommendation"));
                        }
                        case 2 -> { yield reply(200, PAGE); }
                        default -> throw new AssertionError("More than one automatic Home read per visit");
                    }
                }
                default -> throw new AssertionError("Unexpected provider request");
            };
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Home", true);
            settleAccounts();
            assertEquals("Signed-out Home must not contact the provider", 0, requests.get());
            openWithRemote(scenario, "Settings");
            await(scenario, "Connect YouTube", false);
            scenario.moveToState(Lifecycle.State.CREATED);
            TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0)).get(5, TimeUnit.SECONDS);
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, "Manage YouTube accounts", false);
            settleAccounts();
            assertEquals("A saved selection restored on Settings must not load Home", 0, requests.get());

            openWithRemote(scenario, "Home");
            assertTrue("Entering Home must start its first read", entered.await(5, TimeUnit.SECONDS));
            openWithRemote(scenario, "Settings");
            assertTrue("Leaving Home must retire the in-flight read", cancelled.await(5, TimeUnit.SECONDS));
            release.countDown();
            await(scenario, "Manage YouTube accounts", false);
            settleAccounts();
            assertEquals(1, browse.get());
            openWithRemote(scenario, "Home");
            await(scenario, "A recommendation", false);
            scenario.onActivity(activity -> assertFalse(has(activity.getWindow().getDecorView(), "Retired Home recommendation", false)));
            openWithRemote(scenario, "Home");
            await(scenario, "A recommendation", false);
            settleAccounts();
            assertEquals("Reselecting the active rail entry is not another visit", 2, browse.get());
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

    private static void settleAccounts() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        for (int i = 0; i < 2; i++) {
            device.waitForIdleSync();
            TvAccounts.WORKER.submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
        device.waitForIdleSync();
    }

    private static void openWithRemote(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertTrue("Could not focus " + label, focusAction(activity.getWindow().getDecorView(), label)));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static boolean focusAction(View root, String label) {
        if (!root.isShown()) return false;
        if (root.isClickable() && label.equals(root.getContentDescription()) && root.requestFocus()) return true;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (focusAction(group.getChildAt(i), label)) return true;
        }
        return false;
    }

    private static void awaitDialog(String label) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long end = SystemClock.elapsedRealtime() + 5_000;
        do {
            var root = automation.getRootInActiveWindow();
            if (root != null && root.findAccessibilityNodeInfosByText(label).stream().anyMatch(node -> node.isFocused())) return;
            SystemClock.sleep(75);
        } while (SystemClock.elapsedRealtime() < end);
        fail("Account picker did not focus the requested saved login while Home was still held");
    }

    private static JSONObject stored(File root, String alias) {
        byte[] raw = null;
        try {
            raw = new TvAccountStore(root, alias).load();
            return new JSONArray(new String(raw, StandardCharsets.UTF_8)).getJSONObject(0);
        } catch (Exception failure) { throw new AssertionError("Could not read encrypted fixture state"); }
        finally { if (raw != null) Arrays.fill(raw, (byte) 0); }
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }

    private static void awaitPlaybackWindow() {
        var device = InstrumentationRegistry.getInstrumentation();
        var ready = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            device.runOnMainSync(() -> ready.set(android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                    .anyMatch(root -> root.hasWindowFocus() && has(root, "Retry playback", false))));
            if (ready.get()) return;
            SystemClock.sleep(75);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Playback window never gained focus with the fixture recovery controls");
    }

    private static void await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        boolean[] found = {false};
        for (int i = 0; i < 80; i++) {
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                found[0] = (!focus || decor.hasWindowFocus()) && has(decor, label, focus);
            });
            if (found[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static boolean has(View root, String label, boolean focus) {
        if (!root.isShown()) return false;
        if ((!focus || root.isFocused()) && (label.equals(root.getContentDescription())
                || root instanceof TextView text && label.contentEquals(text.getText()))) return true;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (has(group.getChildAt(i), label, focus)) return true;
        }
        return false;
    }

    private static boolean bounds(View root, String label, android.graphics.Rect area) {
        if (!root.isShown()) return false;
        if (root instanceof TextView text && label.contentEquals(text.getText())) return root.getGlobalVisibleRect(area);
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (bounds(group.getChildAt(i), label, area)) return true;
        }
        return false;
    }
}
